package com.sdassistant.speaker

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer

sealed class EmbeddingExtractionOutcome {
    data class Success(val embedding: FloatArray) : EmbeddingExtractionOutcome()
    data class ModelMissing(val expectedAssetPath: String, val downloadUrl: String) : EmbeddingExtractionOutcome()
    data class Failure(val reason: String) : EmbeddingExtractionOutcome()
}

/**
 * Abstraction for speaker embedding extraction so domain verification logic
 * can be unit-tested cleanly on JVM while production runs ONNX Runtime Mobile.
 */
interface SpeakerEmbeddingEngine : Closeable {
    fun isModelAvailable(): Boolean
    suspend fun extractEmbedding(pcm16: ShortArray): EmbeddingExtractionOutcome
}

/**
 * Production on-device speaker embedding encoder powered by ONNX Runtime Mobile.
 *
 * Uses the verified Apache-2.0 Alibaba 3D-Speaker CAM++ VoxCeleb 16 kHz model
 * (`3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx`, ~29.6 MB, input `[1, T, 80]`, output `[1, 512]`).
 *
 * Security & performance guarantees:
 * - Processes 100% locally on device — zero network calls.
 * - NEVER logs raw PCM audio or embedding vectors.
 * - Lazy-initializes OrtSession with 2 intra-op threads to stay lightweight on 6GB RAM Android phones.
 * - Honestly reports ModelMissing if the .onnx binary has not been placed into assets/models/ or filesDir/models/.
 */
class OnnxSpeakerEncoder(
    private val context: Context,
    private val fbankExtractor: LogMelFbankExtractor = LogMelFbankExtractor()
) : SpeakerEmbeddingEngine {

    private val sessionMutex = Mutex()
    @Volatile
    private var ortEnv: OrtEnvironment? = null
    @Volatile
    private var ortSession: OrtSession? = null

    private fun resolveModelFile(): File? {
        val localDir = File(context.filesDir, "models")
        val localFile = File(localDir, VerifiedSpeakerModelSpec.MODEL_FILENAME)
        if (localFile.exists() && localFile.length() > MIN_VALID_MODEL_BYTES) {
            return localFile
        }

        // Check if bundled in APK assets/models/ and copy once to app-private filesDir
        val assetPresent = runCatching {
            context.assets.open(VerifiedSpeakerModelSpec.ASSET_MODEL_PATH).use { true }
        }.getOrDefault(false)

        if (!assetPresent) return null

        return runCatching {
            if (!localDir.exists()) localDir.mkdirs()
            val tempFile = File(localDir, "${VerifiedSpeakerModelSpec.MODEL_FILENAME}.tmp")
            context.assets.open(VerifiedSpeakerModelSpec.ASSET_MODEL_PATH).use { input ->
                tempFile.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            if (tempFile.length() > MIN_VALID_MODEL_BYTES) {
                tempFile.renameTo(localFile)
                localFile
            } else {
                tempFile.delete()
                null
            }
        }.getOrNull()
    }

    override fun isModelAvailable(): Boolean = resolveModelFile() != null

    override suspend fun extractEmbedding(pcm16: ShortArray): EmbeddingExtractionOutcome =
        withContext(Dispatchers.Default) {
            val features = fbankExtractor.extract(pcm16)
            if (features.numFrames < MIN_FBANK_FRAMES) {
                return@withContext EmbeddingExtractionOutcome.Failure(
                    "Audio too short for speaker embedding extraction (${features.numFrames} frames)."
                )
            }

            sessionMutex.withLock {
                val session = getOrCreateSession()
                    ?: return@withContext EmbeddingExtractionOutcome.ModelMissing(
                        expectedAssetPath = "app/src/main/assets/${VerifiedSpeakerModelSpec.ASSET_MODEL_PATH}",
                        downloadUrl = VerifiedSpeakerModelSpec.OFFICIAL_DOWNLOAD_URL
                    )
                val env = ortEnv
                    ?: return@withContext EmbeddingExtractionOutcome.Failure("ONNX Runtime environment unavailable.")

                val inputName = session.inputNames.firstOrNull()
                    ?: return@withContext EmbeddingExtractionOutcome.Failure("ONNX model exposes no input tensor.")

                val shape = longArrayOf(1L, features.numFrames.toLong(), features.numBins.toLong())
                val floatBuffer = FloatBuffer.wrap(features.flatData)

                runCatching {
                    OnnxTensor.createTensor(env, floatBuffer, shape).use { inputTensor ->
                        session.run(mapOf(inputName to inputTensor)).use { result ->
                            val rawOutput = result[0].value
                            val vector = flattenEmbeddingOutput(rawOutput)
                                ?: return@runCatching EmbeddingExtractionOutcome.Failure(
                                    "Unexpected ONNX output tensor shape."
                                )
                            EmbeddingExtractionOutcome.Success(SpeakerVectorMath.l2Normalize(vector))
                        }
                    }
                }.getOrElse { err ->
                    EmbeddingExtractionOutcome.Failure(
                        "ONNX inference error: ${err.javaClass.simpleName}"
                    )
                }
            }
        }

    private fun getOrCreateSession(): OrtSession? {
        ortSession?.let { return it }
        val modelFile = resolveModelFile() ?: return null
        return runCatching {
            val env = ortEnv ?: OrtEnvironment.getEnvironment().also { ortEnv = it }
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            env.createSession(modelFile.absolutePath, opts).also { ortSession = it }
        }.getOrNull()
    }

    private fun flattenEmbeddingOutput(value: Any?): FloatArray? {
        return when (value) {
            is FloatArray -> value
            is Array<*> -> {
                val first = value.firstOrNull()
                when (first) {
                    is FloatArray -> first
                    is Array<*> -> (first.firstOrNull() as? FloatArray)
                    else -> null
                }
            }
            else -> null
        }
    }

    override fun close() {
        runCatching { ortSession?.close() }
        ortSession = null
    }

    companion object {
        private const val MIN_VALID_MODEL_BYTES = 1_000_000L // ~1 MB sanity check
        private const val MIN_FBANK_FRAMES = 50 // >= 500ms of feature frames
    }
}
