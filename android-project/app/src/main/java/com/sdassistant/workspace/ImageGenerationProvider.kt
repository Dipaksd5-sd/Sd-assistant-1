package com.sdassistant.workspace

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class ImageGenerationResponse(
    val configured: Boolean,
    val providerName: String,
    val refinedPrompt: String,
    val message: String,
    val imageBytes: ByteArray? = null,
    val mimeType: String = "image/png"
)

/**
 * Modular ImageGenerationProvider interface kept strictly separate from Gemini Live audio.
 * Never fabricates or mocks an image when unconfigured.
 */
interface ImageGenerationProvider {
    val providerName: String
    fun isConfigured(): Boolean
    suspend fun generateImage(naturalRequest: String): ImageGenerationResponse
}

/**
 * Safe default when no external image-generation provider or model is enabled.
 */
class UnconfiguredImageGenerationProvider : ImageGenerationProvider {
    override val providerName: String = "Unconfigured"

    override fun isConfigured(): Boolean = false

    override suspend fun generateImage(naturalRequest: String): ImageGenerationResponse {
        val refined = naturalRequest.trim()
        return ImageGenerationResponse(
            configured = false,
            providerName = providerName,
            refinedPrompt = refined,
            message = "No image-generation provider is configured yet. Configure an ImageGenerationProvider and API key in Settings to generate real images."
        )
    }
}

/**
 * Modular Gemini REST image provider activated ONLY when the user configures
 * both an API key and enables image generation in settings.
 */
class GeminiRestImageGenerationProvider(
    private val apiKeyProvider: () -> String?,
    private val enabledProvider: () -> Boolean,
    private val modelNameProvider: () -> String = { "gemini-3.1-flash-lite-image" }
) : ImageGenerationProvider {

    override val providerName: String = "GeminiImageProvider"

    private val json = Json { ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    override fun isConfigured(): Boolean =
        enabledProvider() && !apiKeyProvider().isNullOrBlank()

    override suspend fun generateImage(naturalRequest: String): ImageGenerationResponse =
        withContext(Dispatchers.IO) {
            val refined = naturalRequest.trim()
            if (!isConfigured()) {
                return@withContext UnconfiguredImageGenerationProvider().generateImage(refined)
            }

            val apiKey = apiKeyProvider()!!.trim()
            val model = modelNameProvider()
            val url =
                "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"

            val payload = buildJsonObject {
                putJsonArray("contents") {
                    add(buildJsonObject {
                        putJsonArray("parts") {
                            add(buildJsonObject { put("text", refined) })
                        }
                    })
                }
            }

            val request = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            try {
                client.newCall(request).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        return@withContext ImageGenerationResponse(
                            configured = true,
                            providerName = providerName,
                            refinedPrompt = refined,
                            message = "Image API returned HTTP ${resp.code}: ${bodyStr.take(180)}"
                        )
                    }
                    val root = json.parseToJsonElement(bodyStr).jsonObject
                    val parts = root["candidates"]?.jsonArray
                        ?.firstOrNull()?.jsonObject
                        ?.get("content")?.jsonObject
                        ?.get("parts")?.jsonArray
                        ?: buildJsonArray {}

                    for (part in parts) {
                        val obj = part.jsonObject
                        if (obj["thought"]?.jsonPrimitive?.content == "true") continue
                        val inlineData = obj["inlineData"]?.jsonObject ?: continue
                        val b64 = inlineData["data"]?.jsonPrimitive?.content ?: continue
                        val mime = inlineData["mimeType"]?.jsonPrimitive?.content ?: "image/png"
                        val bytes = Base64.decode(b64, Base64.DEFAULT)
                        return@withContext ImageGenerationResponse(
                            configured = true,
                            providerName = providerName,
                            refinedPrompt = refined,
                            message = "Image generated successfully.",
                            imageBytes = bytes,
                            mimeType = mime
                        )
                    }
                    ImageGenerationResponse(
                        configured = true,
                        providerName = providerName,
                        refinedPrompt = refined,
                        message = "Image API responded without an image binary."
                    )
                }
            } catch (e: Exception) {
                ImageGenerationResponse(
                    configured = true,
                    providerName = providerName,
                    refinedPrompt = refined,
                    message = "Image generation failed: ${e.message ?: "network error"}"
                )
            }
        }
}
