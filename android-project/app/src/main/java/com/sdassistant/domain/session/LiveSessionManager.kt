package com.sdassistant.domain.session

import com.sdassistant.audio.AudioStreamManager
import com.sdassistant.core.permissions.PermissionManager
import com.sdassistant.core.security.KeystoreManager
import com.sdassistant.data.gemini.GeminiLiveEvent
import com.sdassistant.data.gemini.GeminiLiveRepository
import com.sdassistant.data.memory.ConversationMemoryManager
import com.sdassistant.data.settings.SettingsRepository
import com.sdassistant.domain.memory.SmartMemoryManager
import com.sdassistant.domain.privacy.AccessRequestCategory
import com.sdassistant.domain.privacy.PrivacyAccessController
import com.sdassistant.domain.privacy.PrivacyAccessState
import com.sdassistant.domain.speaker.BackgroundVoiceVerificationEngine
import com.sdassistant.domain.speaker.SpeakerVerificationManager
import com.sdassistant.domain.workspace.AIWorkspaceManager
import com.sdassistant.speaker.SpeakerVerificationResult
import com.sdassistant.tools.ToolExecutionEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonPrimitive

enum class SessionState {
    IDLE,
    CONNECTING,
    ACTIVE,
    RECONNECTING,
    ERROR
}

/**
 * Coordinates the full real-time voice-to-voice lifecycle:
 * AudioStreamManager <-> GeminiLiveRepository <-> BackgroundVoiceVerificationEngine <->
 * PrivacyAccessController <-> ToolExecutionEngine <-> SmartMemoryManager <-> AIWorkspaceManager.
 *
 * Smart Privacy Access behavior:
 * - Anyone can converse normally (greetings, general knowledge, general help).
 * - Background Voice ID runs automatically on incoming voice audio without requiring a manual screen.
 * - Private memories, private history, and private files are fetched dynamically via
 *   `getOwnerPrivateContext` ONLY when `PrivacyAccessController` confirms VERIFIED_OWNER.
 * - Highly sensitive actions require Android biometric/PIN confirmation (not voice matching alone).
 */
class LiveSessionManager(
    private val geminiLiveRepository: GeminiLiveRepository,
    private val audioStreamManager: AudioStreamManager,
    private val toolExecutionEngine: ToolExecutionEngine,
    private val memoryManager: ConversationMemoryManager,
    private val smartMemoryManager: SmartMemoryManager,
    private val aiWorkspaceManager: AIWorkspaceManager,
    private val speakerVerificationManager: SpeakerVerificationManager,
    private val privacyAccessController: PrivacyAccessController,
    private val backgroundVoiceVerificationEngine: BackgroundVoiceVerificationEngine,
    private val settingsRepository: SettingsRepository,
    private val keystoreManager: KeystoreManager,
    private val permissionManager: PermissionManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _sessionState = MutableStateFlow(SessionState.IDLE)
    val sessionState: StateFlow<SessionState> = _sessionState.asStateFlow()

    private val _liveCaption = MutableStateFlow("Tap call to speak with SD Assistant")
    val liveCaption: StateFlow<String> = _liveCaption.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    val isMuted: StateFlow<Boolean> = audioStreamManager.isMuted
    val inputAmplitude: StateFlow<Float> = audioStreamManager.inputAmplitude
    val outputAmplitude: StateFlow<Float> = audioStreamManager.outputAmplitude
    val speakerVerification: StateFlow<SpeakerVerificationResult> =
        speakerVerificationManager.lastVerification
    val privacyAccessState: StateFlow<PrivacyAccessState> =
        privacyAccessController.accessState

    private var eventCollectorJob: Job? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempts = 0
    private var userRequestedStop = false
    private var activeModelOverride: String? = null
    private val outputBuffer = StringBuilder()
    private val inputBuffer = StringBuilder()

    fun startSession() {
        if (!permissionManager.hasMicrophonePermission()) {
            _lastError.value = "RECORD_AUDIO permission is required."
            _sessionState.value = SessionState.ERROR
            return
        }
        val apiKey = keystoreManager.getApiKey()
        if (apiKey.isNullOrBlank()) {
            _lastError.value = "Gemini API key not set in Keystore. Configure it before starting."
            _sessionState.value = SessionState.ERROR
            return
        }

        userRequestedStop = false
        reconnectAttempts = 0
        activeModelOverride = null
        backgroundVoiceVerificationEngine.onConversationStarted()
        memoryManager.startNewSessionId()
        _lastError.value = null
        _sessionState.value = SessionState.CONNECTING
        _liveCaption.value = "Connecting to SD Assistant…"

        startEventCollector()
        connectInternal(apiKey)
    }

    fun stopSession() {
        userRequestedStop = true
        reconnectJob?.cancel()
        reconnectJob = null
        audioStreamManager.stop()
        geminiLiveRepository.disconnect()
        backgroundVoiceVerificationEngine.onConversationStopped()
        _sessionState.value = SessionState.IDLE
        _liveCaption.value = "Session ended"

        scope.launch {
            flushTranscriptsToMemory()
            if (isOwnerPrivateWriteAllowed()) {
                memoryManager.buildRollingSummaryFromHistory()
            }
        }
    }

    fun toggleMute(): Boolean = audioStreamManager.toggleMute()

    fun interruptAssistant() {
        audioStreamManager.interruptPlayback()
    }

    private fun isOwnerPrivateWriteAllowed(): Boolean {
        if (!speakerVerificationManager.isOwnerEnrolled()) return true
        return privacyAccessController.evaluate(AccessRequestCategory.PERSONAL_MEMORY).allowed
    }

    private fun connectInternal(apiKey: String) {
        scope.launch {
            // Smart Privacy Access: When Dipak's Voice ID is enrolled, NEVER pre-load private memories
            // into the static session prompt — fetch them dynamically via `getOwnerPrivateContext`
            // so mid-conversation speaker changes immediately protect Dipak's private data.
            val preLoadPrivateMemory = !speakerVerificationManager.isOwnerEnrolled()
            val combinedSummary = if (preLoadPrivateMemory) {
                val restored = memoryManager.restoreContextForSession()
                val smartBlock = smartMemoryManager.buildPromptMemoryBlock()
                listOf(smartBlock, restored.summary)
                    .filter { it.isNotBlank() }
                    .joinToString("\n\n")
            } else {
                ""
            }
            val preferences = if (preLoadPrivateMemory) {
                memoryManager.restoreContextForSession().preferences
            } else {
                emptyList()
            }
            val settings = settingsRepository.settings.value
            val systemPrompt = settingsRepository.buildSystemPrompt(
                memorySummary = combinedSummary,
                preferences = preferences
            )
            val modelToUse = activeModelOverride ?: settings.modelName
            geminiLiveRepository.connect(
                apiKey = apiKey,
                modelName = modelToUse,
                systemInstruction = systemPrompt,
                voiceName = settings.voiceName
            )
        }
    }

    private fun startEventCollector() {
        if (eventCollectorJob?.isActive == true) return
        eventCollectorJob = scope.launch {
            geminiLiveRepository.events.collect { event ->
                when (event) {
                    is GeminiLiveEvent.SetupComplete -> {
                        reconnectAttempts = 0
                        val audioStarted = audioStreamManager.start(
                            onPcm16ChunkEncoded = { b64 ->
                                geminiLiveRepository.sendPcm16Audio(b64)
                            },
                            onUserSpeechInterrupted = {
                                _liveCaption.value = "Listening…"
                            },
                            onLocalPcm16Shorts = { shorts ->
                                // Runs silently in the background without blocking Gemini Live streaming
                                backgroundVoiceVerificationEngine.onAudioChunk(shorts)
                            }
                        )
                        if (audioStarted) {
                            _sessionState.value = SessionState.ACTIVE
                            _liveCaption.value = "Hello! Listening…"
                        } else {
                            _lastError.value = audioStreamManager.lastError.value
                            _sessionState.value = SessionState.ERROR
                            geminiLiveRepository.disconnect()
                        }
                    }

                    is GeminiLiveEvent.AudioChunk -> {
                        audioStreamManager.enqueuePlaybackBase64(event.base64Pcm24k)
                    }

                    is GeminiLiveEvent.InputTranscript -> {
                        inputBuffer.append(event.text)
                    }

                    is GeminiLiveEvent.OutputTranscript -> {
                        outputBuffer.append(event.text)
                        _liveCaption.value = outputBuffer.toString().trim()
                    }

                    is GeminiLiveEvent.Interrupted -> {
                        audioStreamManager.interruptPlayback()
                        flushTranscriptsToMemory()
                    }

                    is GeminiLiveEvent.TurnComplete -> {
                        flushTranscriptsToMemory()
                    }

                    is GeminiLiveEvent.ToolCallRequested -> {
                        for (call in event.calls) {
                            launch {
                                val (success, message, data) = dispatchToolCall(
                                    call.id,
                                    call.name,
                                    call.args
                                )
                                geminiLiveRepository.sendToolResponse(
                                    callId = call.id,
                                    name = call.name,
                                    success = success,
                                    message = message,
                                    data = data
                                )
                                // Battery & transient readings go ONLY to auto-expiring Temporary Context
                                if (call.name == "getBatteryInfo") {
                                    smartMemoryManager.recordTemporaryReading("battery_status", message)
                                } else if (isOwnerPrivateWriteAllowed()) {
                                    memoryManager.saveTurn(
                                        role = "tool",
                                        content = "${call.name}: $message"
                                    )
                                }
                            }
                        }
                    }

                    is GeminiLiveEvent.Error -> {
                        val fallback = settingsRepository.settings.value.fallbackModelName
                        if (event.shouldFallbackModel && activeModelOverride == null) {
                            activeModelOverride = fallback
                            _liveCaption.value = "Switching to $fallback…"
                            scheduleReconnect()
                        } else {
                            _lastError.value = event.message
                            scheduleReconnect()
                        }
                    }

                    is GeminiLiveEvent.Closed -> {
                        if (!userRequestedStop) {
                            scheduleReconnect()
                        }
                    }
                }
            }
        }
    }

    private suspend fun dispatchToolCall(
        callId: String,
        toolName: String,
        args: kotlinx.serialization.json.JsonObject
    ): Triple<Boolean, String, Map<String, String>> {
        fun str(k: String) = args[k]?.jsonPrimitive?.content.orEmpty()

        // Central Smart Privacy Access check whenever Dipak's Voice ID is enrolled
        if (speakerVerificationManager.isOwnerEnrolled()) {
            val category = if (toolName == "getOwnerPrivateContext") {
                when (str("scope").lowercase()) {
                    "history" -> AccessRequestCategory.PRIVATE_HISTORY
                    "files" -> AccessRequestCategory.PRIVATE_FILES
                    else -> AccessRequestCategory.PERSONAL_MEMORY
                }
            } else {
                privacyAccessController.classifyTool(toolName)
            }

            val decision = privacyAccessController.evaluate(category)
            if (!decision.allowed) {
                // Zero existence leakage: never disclose whether any private data exists
                return Triple(
                    false,
                    decision.politeRefusalMessage ?: PrivacyAccessController.OWNER_PRIVATE_REFUSAL_MESSAGE,
                    mapOf(
                        "accessState" to decision.accessState.name,
                        "requiresDeviceAuth" to decision.requiresDeviceBiometricOrPin.toString()
                    )
                )
            }
        }

        return when (toolName) {
            "getOwnerPrivateContext" -> {
                val scopeArg = str("scope").lowercase().ifBlank { "all" }
                val parts = mutableListOf<String>()

                if (scopeArg == "memory" || scopeArg == "all") {
                    val smartBlock = smartMemoryManager.buildPromptMemoryBlock()
                    if (smartBlock.isNotBlank()) parts.add(smartBlock)
                }
                if (scopeArg == "history" || scopeArg == "all") {
                    val restored = memoryManager.restoreContextForSession()
                    if (restored.summary.isNotBlank()) {
                        parts.add("PRIVATE CONVERSATION SUMMARY:\n${restored.summary}")
                    }
                }
                if (scopeArg == "files" || scopeArg == "all") {
                    val files = aiWorkspaceManager.allItems.first().take(8)
                    if (files.isNotEmpty()) {
                        val listing = files.joinToString("\n") { "- ${it.title} (${it.fileType})" }
                        parts.add("DIPAK PRIVATE WORKSPACE FILES:\n$listing")
                    }
                }

                val payload = parts.joinToString("\n\n").ifBlank {
                    "Owner verified (Dipak). No saved items matched that private category yet."
                }
                Triple(true, payload, mapOf("accessState" to privacyAccessController.accessState.value.name))
            }
            "rememberFact" -> {
                val res = smartMemoryManager.rememberFact(str("key"), str("category"), str("fact"), true)
                Triple(res.success, res.message, emptyMap())
            }
            "updateMemory" -> {
                val res = smartMemoryManager.updateMemory(str("key"), str("newFact"))
                Triple(res.success, res.message, emptyMap())
            }
            "forgetFact" -> {
                val res = smartMemoryManager.forgetFact(str("query"))
                Triple(res.success, res.message, emptyMap())
            }
            "generateWorkspaceContent", "saveToWorkspace" -> {
                val res = aiWorkspaceManager.createAndSaveContent(
                    title = str("title"),
                    content = str("content"),
                    fileTypeRaw = str("fileType").ifBlank { "txt" },
                    description = str("description")
                )
                Triple(res.success, res.message, mapOf("filePath" to (res.item?.filePath.orEmpty())))
            }
            "openWorkspaceItem" -> {
                val res = aiWorkspaceManager.openItem(str("query"))
                Triple(res.success, res.message, mapOf("title" to (res.item?.title.orEmpty())))
            }
            "shareWorkspaceItem" -> {
                val res = aiWorkspaceManager.shareItem(str("query"))
                Triple(res.success, res.message, emptyMap())
            }
            "generateImageAsset" -> {
                val res = aiWorkspaceManager.requestImageGeneration(str("promptRequest"))
                Triple(res.success, res.message, emptyMap())
            }
            else -> {
                val r = toolExecutionEngine.execute(callId, toolName, args)
                Triple(r.success, r.message, r.data)
            }
        }
    }

    private fun scheduleReconnect() {
        if (userRequestedStop) return
        if (reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) {
            audioStreamManager.stop()
            _sessionState.value = SessionState.ERROR
            return
        }
        reconnectAttempts++
        _sessionState.value = SessionState.RECONNECTING
        val backoffMs = (1_000L shl (reconnectAttempts - 1)).coerceAtMost(8_000L)
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(backoffMs)
            val key = keystoreManager.getApiKey() ?: return@launch
            connectInternal(key)
        }
    }

    private suspend fun flushTranscriptsToMemory() {
        val userText = inputBuffer.toString().trim()
        val assistantText = outputBuffer.toString().trim()
        inputBuffer.clear()
        outputBuffer.clear()
        val ownerAuthorized = isOwnerPrivateWriteAllowed()
        if (userText.isNotEmpty() && ownerAuthorized) {
            memoryManager.saveTurn("user", userText)
            smartMemoryManager.inspectTurnAndExtractDurableFacts(userText)
        }
        if (assistantText.isNotEmpty() && ownerAuthorized) {
            memoryManager.saveTurn("assistant", assistantText)
        }
    }

    companion object {
        private const val MAX_RECONNECT_ATTEMPTS = 4
    }
}
