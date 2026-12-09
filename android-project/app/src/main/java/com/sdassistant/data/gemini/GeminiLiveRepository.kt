package com.sdassistant.data.gemini

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

data class LiveToolCall(
    val id: String,
    val name: String,
    val args: JsonObject
)

sealed interface GeminiLiveEvent {
    data object SetupComplete : GeminiLiveEvent
    data class AudioChunk(val base64Pcm24k: String) : GeminiLiveEvent
    data class InputTranscript(val text: String) : GeminiLiveEvent
    data class OutputTranscript(val text: String) : GeminiLiveEvent
    data object Interrupted : GeminiLiveEvent
    data object TurnComplete : GeminiLiveEvent
    data class ToolCallRequested(val calls: List<LiveToolCall>) : GeminiLiveEvent
    data class Error(val message: String, val shouldFallbackModel: Boolean = false) : GeminiLiveEvent
    data class Closed(val code: Int, val reason: String) : GeminiLiveEvent
}

/**
 * Official Gemini Live API (v1beta BidiGenerateContent) WebSocket repository.
 * Streams bidirectional PCM16 audio, transcription events, interruption signals,
 * and Gemini Function Calling declarations/responses.
 */
class GeminiLiveRepository {

    private val json = Json { ignoreUnknownKeys = true }
    private val httpClient = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var webSocket: WebSocket? = null

    private val _events = MutableSharedFlow<GeminiLiveEvent>(
        replay = 0,
        extraBufferCapacity = 128,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val events: SharedFlow<GeminiLiveEvent> = _events.asSharedFlow()

    fun connect(
        apiKey: String,
        modelName: String,
        systemInstruction: String,
        voiceName: String?
    ) {
        disconnect()

        val wsUrl =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey"

        val request = Request.Builder().url(wsUrl).build()
        webSocket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                val setupPayload = buildSetupPayload(modelName, systemInstruction, voiceName)
                ws.send(setupPayload.toString())
            }

            override fun onMessage(ws: WebSocket, text: String) {
                parseServerMessage(text)
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                ws.close(code, reason)
                val fallback = code == 1008 || reason.contains("not found", ignoreCase = true)
                if (fallback) {
                    _events.tryEmit(
                        GeminiLiveEvent.Error(
                            "Model '$modelName' unavailable on Live endpoint ($reason).",
                            shouldFallbackModel = true
                        )
                    )
                }
                _events.tryEmit(GeminiLiveEvent.Closed(code, reason))
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                val httpCode = response?.code
                val fallback = httpCode == 404
                _events.tryEmit(
                    GeminiLiveEvent.Error(
                        t.message ?: "Live WebSocket connection error (HTTP $httpCode)",
                        shouldFallbackModel = fallback
                    )
                )
            }
        })
    }

    fun sendPcm16Audio(base64Pcm16k: String) {
        val payload = buildJsonObject {
            putJsonObject("realtimeInput") {
                putJsonObject("audio") {
                    put("mimeType", "audio/pcm;rate=16000")
                    put("data", base64Pcm16k)
                }
            }
        }
        webSocket?.send(payload.toString())
    }

    fun sendTextTurn(text: String) {
        val payload = buildJsonObject {
            putJsonObject("realtimeInput") {
                put("text", text)
            }
        }
        webSocket?.send(payload.toString())
    }

    fun sendToolResponse(
        callId: String,
        name: String,
        success: Boolean,
        message: String,
        data: Map<String, String>
    ) {
        val payload = buildJsonObject {
            putJsonObject("toolResponse") {
                putJsonArray("functionResponses") {
                    add(buildJsonObject {
                        put("id", callId)
                        put("name", name)
                        putJsonObject("response") {
                            put("success", success)
                            put("message", message)
                            data.forEach { (k, v) -> put(k, v) }
                        }
                    })
                }
            }
        }
        webSocket?.send(payload.toString())
    }

    fun disconnect() {
        webSocket?.close(1000, "Client disconnected")
        webSocket = null
    }

    private fun parseServerMessage(rawText: String) {
        val root = runCatching { json.parseToJsonElement(rawText).jsonObject }.getOrNull() ?: return

        if (root.containsKey("setupComplete")) {
            _events.tryEmit(GeminiLiveEvent.SetupComplete)
        }

        val serverContent = root["serverContent"]?.jsonObject
        if (serverContent != null) {
            if (serverContent["interrupted"]?.jsonPrimitive?.content == "true") {
                _events.tryEmit(GeminiLiveEvent.Interrupted)
            }
            if (serverContent["turnComplete"]?.jsonPrimitive?.content == "true") {
                _events.tryEmit(GeminiLiveEvent.TurnComplete)
            }
            serverContent["inputTranscription"]?.jsonObject?.get("text")?.jsonPrimitive?.content
                ?.takeIf { it.isNotBlank() }
                ?.let { _events.tryEmit(GeminiLiveEvent.InputTranscript(it)) }

            serverContent["outputTranscription"]?.jsonObject?.get("text")?.jsonPrimitive?.content
                ?.takeIf { it.isNotBlank() }
                ?.let { _events.tryEmit(GeminiLiveEvent.OutputTranscript(it)) }

            val parts = serverContent["modelTurn"]?.jsonObject?.get("parts")?.jsonArray
            parts?.forEach { partElem ->
                val inlineData = partElem.jsonObject["inlineData"]?.jsonObject
                val data = inlineData?.get("data")?.jsonPrimitive?.content
                if (!data.isNullOrBlank()) {
                    _events.tryEmit(GeminiLiveEvent.AudioChunk(data))
                }
            }
        }

        val toolCall = root["toolCall"]?.jsonObject
        val functionCalls = toolCall?.get("functionCalls")?.jsonArray
        if (!functionCalls.isNullOrEmpty()) {
            val parsedCalls = functionCalls.mapNotNull { elem ->
                val obj = elem.jsonObject
                val id = obj["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val name = obj["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val args = obj["args"]?.jsonObject ?: JsonObject(emptyMap())
                LiveToolCall(id, name, args)
            }
            if (parsedCalls.isNotEmpty()) {
                _events.tryEmit(GeminiLiveEvent.ToolCallRequested(parsedCalls))
            }
        }
    }

    private fun buildSetupPayload(
        modelName: String,
        systemInstruction: String,
        voiceName: String?
    ): JsonObject {
        val fullModel = if (modelName.startsWith("models/")) modelName else "models/$modelName"
        return buildJsonObject {
            putJsonObject("setup") {
                put("model", fullModel)
                putJsonObject("generationConfig") {
                    putJsonArray("responseModalities") { add(JsonPrimitive("AUDIO")) }
                    if (!voiceName.isNullOrBlank()) {
                        putJsonObject("speechConfig") {
                            putJsonObject("voiceConfig") {
                                putJsonObject("prebuiltVoiceConfig") {
                                    put("voiceName", voiceName)
                                }
                            }
                        }
                    }
                }
                putJsonObject("inputAudioTranscription") {}
                putJsonObject("outputAudioTranscription") {}
                putJsonObject("systemInstruction") {
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", systemInstruction) })
                    }
                }
                putJsonArray("tools") {
                    add(buildJsonObject {
                        put("functionDeclarations", buildToolDeclarations())
                    })
                }
            }
        }
    }

    private fun buildToolDeclarations(): JsonArray = buildJsonArray {
        fun decl(
            name: String,
            desc: String,
            props: Map<String, Pair<String, String>> = emptyMap(),
            required: List<String> = emptyList()
        ) = buildJsonObject {
            put("name", name)
            put("description", desc)
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    props.forEach { (k, pair) ->
                        putJsonObject(k) {
                            put("type", pair.first)
                            put("description", pair.second)
                        }
                    }
                }
                if (required.isNotEmpty()) {
                    putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
                }
            }
        }

        add(decl("openApp", "Opens an installed Android app by package name.", mapOf("packageName" to ("STRING" to "Android package name")), listOf("packageName")))
        add(decl("getBatteryInfo", "Returns current battery percentage and charging status."))
        add(decl("toggleFlashlight", "Turns device flashlight on or off.", mapOf("enabled" to ("BOOLEAN" to "True for ON, false for OFF")), listOf("enabled")))
        add(decl("openCamera", "Opens the Android camera app."))
        add(decl("openSettings", "Opens Android system settings."))
        add(decl("openWifiSettings", "Opens Android Wi-Fi settings."))
        add(decl("openBluetoothSettings", "Opens Android Bluetooth settings."))
        add(decl("setMediaVolume", "Sets media volume from 0 to 100.", mapOf("level" to ("INTEGER" to "0 to 100")), listOf("level")))
        add(decl("searchContact", "Searches device contacts by name.", mapOf("contactName" to ("STRING" to "Contact name")), listOf("contactName")))
        add(decl("callContact", "Calls a contact by name after Boss confirmation.", mapOf("contactName" to ("STRING" to "Contact name")), listOf("contactName")))
        add(decl("sendWhatsAppMessage", "Prepares a WhatsApp message after Boss confirmation.", mapOf("contactName" to ("STRING" to "Contact name"), "message" to ("STRING" to "Message text")), listOf("contactName", "message")))
        add(decl("sendGmail", "Prepares a Gmail email after Boss confirmation.", mapOf("recipientEmail" to ("STRING" to "Recipient email"), "subject" to ("STRING" to "Email subject"), "body" to ("STRING" to "Email body")), listOf("recipientEmail", "subject", "body")))
        add(decl("setAlarm", "Sets an alarm for hour (0-23) and minute (0-59).", mapOf("hour" to ("INTEGER" to "Hour 0-23"), "minute" to ("INTEGER" to "Minute 0-59")), listOf("hour", "minute")))
        // Smart Long-Term Memory & Dynamic Dipak-Only Private Context tools
        add(decl("getOwnerPrivateContext", "Fetches Dipak's owner-private memories, preferences, private conversation history, or private workspace files dynamically ONLY when background Voice ID confirms VERIFIED_OWNER. Call this whenever someone asks about Dipak's personal info, memories, chat history, notes, or private files.", mapOf("scope" to ("STRING" to "memory|history|files|all"), "query" to ("STRING" to "Optional topic or keyword")), listOf("scope")))
        add(decl("rememberFact", "Saves a durable long-term user fact. Never save temporary battery/time/status.", mapOf("key" to ("STRING" to "Topic key"), "category" to ("STRING" to "Category"), "fact" to ("STRING" to "Durable fact")), listOf("key", "category", "fact")))
        add(decl("updateMemory", "Updates an outdated long-term memory.", mapOf("key" to ("STRING" to "Memory key or keyword"), "newFact" to ("STRING" to "Updated durable fact")), listOf("key", "newFact")))
        add(decl("forgetFact", "Deletes a stored long-term memory matching query.", mapOf("query" to ("STRING" to "Keyword or key to forget")), listOf("query")))
        // AI Workspace, File Creation, Sharing & Modular Image tools
        add(decl("generateWorkspaceContent", "Creates selectable prompt/script/code and writes a real file in AI Workspace.", mapOf("title" to ("STRING" to "Item title"), "content" to ("STRING" to "Full generated text or source code"), "fileType" to ("STRING" to "prompt|script|html|css|js|python|kotlin|txt|markdown|pdf|json"), "description" to ("STRING" to "Short description")), listOf("title", "content", "fileType")))
        add(decl("saveToWorkspace", "Saves prompt or text as a real file in AI Workspace.", mapOf("title" to ("STRING" to "Title"), "content" to ("STRING" to "Content"), "fileType" to ("STRING" to "File format")), listOf("title", "content")))
        add(decl("openWorkspaceItem", "Opens latest or matching generated file in AI Workspace.", mapOf("query" to ("STRING" to "Optional filename or keyword"))))
        add(decl("shareWorkspaceItem", "Shares latest or matching AI Workspace file via Android Sharesheet.", mapOf("query" to ("STRING" to "Optional filename or keyword"))))
        add(decl("generateImageAsset", "Runs modular ImageGenerationProvider; reports honestly if unconfigured.", mapOf("promptRequest" to ("STRING" to "Image description")), listOf("promptRequest")))
    }
}
