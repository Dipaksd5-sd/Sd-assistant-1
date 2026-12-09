package com.sdassistant

import com.sdassistant.domain.speaker.SpeakerVerificationManager
import com.sdassistant.speaker.AudioQualityAnalyzer
import com.sdassistant.speaker.AudioQualityIssue
import com.sdassistant.speaker.EmbeddingExtractionOutcome
import com.sdassistant.speaker.EnrolledVoiceProfile
import com.sdassistant.speaker.LogMelFbankExtractor
import com.sdassistant.speaker.SpeakerEmbeddingEngine
import com.sdassistant.speaker.SpeakerVectorMath
import com.sdassistant.speaker.SpeakerVerificationStatus
import com.sdassistant.speaker.VerifiedSpeakerModelSpec
import com.sdassistant.speaker.VoiceProfileStorage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/**
 * Comprehensive JVM unit tests for Dipak Voice Recognition & Speaker Verification:
 * - Owner enrollment (5-10 samples) & calibrated threshold calculation
 * - Owner verification match (VERIFIED_OWNER)
 * - Different speaker rejection (UNKNOWN_SPEAKER)
 * - Noisy environment, short audio, and quiet/silent audio rejection (INSUFFICIENT_AUDIO)
 * - Similar voice boundary & configurable threshold tuning
 * - Explicit replay/liveness limitation disclaimer & device fallback authentication unlock
 * - App restart persistence, profile deletion, and opt-in-only raw recording storage
 * - Honest MODEL_NOT_INSTALLED handling & 80-dim Log-Mel Fbank CMVN accuracy
 */
class SpeakerVerificationTest {

    private class FakeVoiceProfileStorage : VoiceProfileStorage {
        var storedProfile: EnrolledVoiceProfile? = null
        val savedRawSamples = mutableMapOf<Int, ShortArray>()

        override fun saveProfile(profile: EnrolledVoiceProfile) {
            storedProfile = profile
        }

        override fun loadProfile(): EnrolledVoiceProfile? = storedProfile

        override fun deleteProfile(): Boolean {
            clearOptionalRawSamples()
            storedProfile = null
            return true
        }

        override fun hasProfile(): Boolean = storedProfile != null

        override fun saveOptionalRawSample(sampleIndex: Int, pcm16: ShortArray) {
            savedRawSamples[sampleIndex] = pcm16.copyOf()
        }

        override fun clearOptionalRawSamples() {
            savedRawSamples.clear()
        }
    }

    /**
     * Deterministic test encoder mapping fundamental pitch / spectral profile to a 512-dim unit embedding
     * so tests verify Dipak vs impostor vs similar voice without needing Android JNI binaries on JVM.
     */
    private class DeterministicTestEmbeddingEngine(
        var modelInstalled: Boolean = true
    ) : SpeakerEmbeddingEngine {
        var nextVectorOverride: FloatArray? = null

        override fun isModelAvailable(): Boolean = modelInstalled

        override suspend fun extractEmbedding(pcm16: ShortArray): EmbeddingExtractionOutcome {
            if (!modelInstalled) {
                return EmbeddingExtractionOutcome.ModelMissing(
                    expectedAssetPath = VerifiedSpeakerModelSpec.ASSET_MODEL_PATH,
                    downloadUrl = VerifiedSpeakerModelSpec.OFFICIAL_DOWNLOAD_URL
                )
            }
            nextVectorOverride?.let { vec ->
                return EmbeddingExtractionOutcome.Success(SpeakerVectorMath.l2Normalize(vec))
            }
            val vec = FloatArray(VerifiedSpeakerModelSpec.EMBEDDING_DIM)
            // Encode simple zero-crossing / spectral energy signature
            var zeroCrossings = 0
            for (i in 1 until pcm16.size) {
                if ((pcm16[i - 1] >= 0 && pcm16[i] < 0) || (pcm16[i - 1] < 0 && pcm16[i] >= 0)) {
                    zeroCrossings++
                }
            }
            val pitchBin = (zeroCrossings / 40).coerceIn(0, 500)
            for (k in 0..8) {
                vec[(pitchBin + k) % vec.size] = 1f
            }
            return EmbeddingExtractionOutcome.Success(SpeakerVectorMath.l2Normalize(vec))
        }

        override fun close() = Unit
    }

    private fun generateCleanSpeechPcm16(
        durationMs: Int = 2_200,
        freqHz: Double = 180.0,
        amplitude: Double = 0.25
    ): ShortArray {
        val sampleRate = VerifiedSpeakerModelSpec.SAMPLE_RATE_HZ
        val count = (sampleRate * durationMs) / 1000
        return ShortArray(count) { i ->
            // Leave brief 250ms quiet lead-in so noise-floor estimator sees clean quiet floor
            val env = if (i < sampleRate / 4) 0.005 else amplitude
            val s = env * (0.7 * sin(2.0 * PI * freqHz * i / sampleRate) +
                0.3 * sin(2.0 * PI * (freqHz * 2.0) * i / sampleRate))
            (s * 32767.0).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    private fun makeUnitEmbedding(seedIndex: Int, noiseScale: Float = 0.03f, seed: Int = 42): FloatArray {
        val rng = Random(seed)
        val arr = FloatArray(VerifiedSpeakerModelSpec.EMBEDDING_DIM) { idx ->
            val base = if (idx in seedIndex until (seedIndex + 40)) 1.0f else 0.0f
            base + (rng.nextFloat() - 0.5f) * noiseScale
        }
        return SpeakerVectorMath.l2Normalize(arr)
    }

    @Test
    fun qualityAnalyzerRejectsShortSilentNoisyAndAcceptsCleanSpeech() {
        val analyzer = AudioQualityAnalyzer()

        // 1. Short audio (< 1.5s)
        val shortAudio = generateCleanSpeechPcm16(durationMs = 700)
        val shortReport = analyzer.analyze(shortAudio)
        assertFalse(shortReport.isAcceptable)
        assertEquals(AudioQualityIssue.TOO_SHORT, shortReport.issue)

        // 2. Quiet / silent speech
        val silentAudio = ShortArray(32_000) { 20 }
        val quietReport = analyzer.analyze(silentAudio)
        assertFalse(quietReport.isAcceptable)
        assertEquals(AudioQualityIssue.TOO_QUIET, quietReport.issue)

        // 3. Heavy broadband background noise (low SNR)
        val rng = Random(101)
        val noisyAudio = ShortArray(35_200) { ((rng.nextDouble() * 2.0 - 1.0) * 14_000).toInt().toShort() }
        val noisyReport = analyzer.analyze(noisyAudio)
        assertFalse(noisyReport.isAcceptable)
        assertEquals(AudioQualityIssue.TOO_NOISY, noisyReport.issue)

        // 4. Clean speech accepted
        val cleanAudio = generateCleanSpeechPcm16(durationMs = 2_200)
        val cleanReport = analyzer.analyze(cleanAudio)
        assertTrue("Clean speech must pass quality check: ${cleanReport.message}", cleanReport.isAcceptable)
        assertEquals(AudioQualityIssue.OK, cleanReport.issue)
    }

    @Test
    fun ownerEnrollmentVerificationImpostorRejectionAndPersistenceAcrossRestart() = runTest {
        val storage = FakeVoiceProfileStorage()
        val engine = DeterministicTestEmbeddingEngine()
        var fakeClock = 1_000_000L
        val manager = SpeakerVerificationManager(
            embeddingEngine = engine,
            profileStorage = storage,
            clockMs = { fakeClock }
        )

        val cleanSpeech = generateCleanSpeechPcm16()
        manager.startEnrollment(saveRawSamplesOptIn = false)

        // Enroll 5 samples for Dipak
        for (s in 1..5) {
            engine.nextVectorOverride = makeUnitEmbedding(seedIndex = 10, noiseScale = 0.04f, seed = s)
            val step = manager.addEnrollmentSample(cleanSpeech)
            assertTrue("Sample $s should be accepted", step.accepted)
            assertEquals(s, step.collectedCount)
        }

        val calibration = manager.finalizeEnrollment().getOrThrow()
        assertEquals(5, calibration.sampleCount)
        assertTrue(calibration.recommendedThreshold in 0.45f..0.85f)
        // Privacy check: raw audio must NOT be stored when opt-in is false
        assertTrue(storage.savedRawSamples.isEmpty())

        // Simulate app restart by constructing a new SpeakerVerificationManager over the same storage
        val restartedManager = SpeakerVerificationManager(
            embeddingEngine = engine,
            profileStorage = storage,
            clockMs = { fakeClock }
        )
        assertTrue(restartedManager.isOwnerEnrolled())
        assertEquals("Dipak", restartedManager.profile.value?.ownerName)

        // 1. Dipak recognized -> VERIFIED_OWNER
        engine.nextVectorOverride = makeUnitEmbedding(seedIndex = 10, noiseScale = 0.05f, seed = 99)
        val ownerRes = restartedManager.verifySpeaker(cleanSpeech)
        assertEquals(SpeakerVerificationStatus.VERIFIED_OWNER, ownerRes.status)
        assertEquals("Dipak", ownerRes.ownerName)
        assertTrue(restartedManager.isOwnerAuthorizedForPrivilegedAction())
        // Must always carry explicit replay / non-liveness limitation notice
        assertTrue(ownerRes.livenessDisclaimer.contains("NOT liveness detection"))

        // 2. Different speaker -> UNKNOWN_SPEAKER & privileged actions blocked
        engine.nextVectorOverride = makeUnitEmbedding(seedIndex = 240, noiseScale = 0.04f, seed = 7)
        val impostorRes = restartedManager.verifySpeaker(cleanSpeech)
        assertEquals(SpeakerVerificationStatus.UNKNOWN_SPEAKER, impostorRes.status)
        assertFalse(restartedManager.isOwnerAuthorizedForPrivilegedAction())

        // 3. Fallback Android device authentication temporarily authorizes privileged actions
        restartedManager.grantTemporaryDeviceFallbackUnlock(durationMs = 60_000L)
        assertTrue(restartedManager.isOwnerAuthorizedForPrivilegedAction())
        fakeClock += 61_000L
        assertFalse("Fallback unlock must expire", restartedManager.isOwnerAuthorizedForPrivilegedAction())

        // 4. Similar voice near threshold responds to configurable threshold
        val similarVec = FloatArray(VerifiedSpeakerModelSpec.EMBEDDING_DIM) { idx ->
            when {
                idx in 10 until 34 -> 1.0f // partial overlap with Dipak (10..50)
                idx in 100 until 116 -> 1.0f
                else -> 0f
            }
        }
        engine.nextVectorOverride = SpeakerVectorMath.l2Normalize(similarVec)
        restartedManager.setConfiguredThreshold(0.80f)
        val strictRes = restartedManager.verifySpeaker(cleanSpeech)
        assertEquals(SpeakerVerificationStatus.UNKNOWN_SPEAKER, strictRes.status)

        // 5. Delete profile wipes everything cleanly
        assertTrue(restartedManager.deleteOwnerProfile())
        assertNull(restartedManager.profile.value)
        assertFalse(storage.hasProfile())
    }

    @Test
    fun missingOnnxModelReportsHonestModelNotInstalledStatus() = runTest {
        val storage = FakeVoiceProfileStorage()
        val engine = DeterministicTestEmbeddingEngine(modelInstalled = true)
        val manager = SpeakerVerificationManager(engine, storage)
        val cleanSpeech = generateCleanSpeechPcm16()

        manager.startEnrollment()
        for (s in 1..5) {
            engine.nextVectorOverride = makeUnitEmbedding(seedIndex = 10, seed = s)
            manager.addEnrollmentSample(cleanSpeech)
        }
        manager.finalizeEnrollment().getOrThrow()

        // Simulate missing ONNX file on device
        engine.modelInstalled = false
        val res = manager.verifySpeaker(cleanSpeech)
        assertEquals(SpeakerVerificationStatus.MODEL_NOT_INSTALLED, res.status)
        assertFalse(manager.isOwnerAuthorizedForPrivilegedAction())
    }

    @Test
    fun logMelFbankExtractorProduces80DimCmvnNormalizedFeatures() {
        val extractor = LogMelFbankExtractor()
        val pcm = generateCleanSpeechPcm16(durationMs = 1_600)
        val features = extractor.extract(pcm)

        assertEquals(80, features.numBins)
        assertTrue("Expected >100 frames for 1.6s audio", features.numFrames > 100)
        assertEquals(features.numFrames * 80, features.flatData.size)

        // Verify CMVN per-bin mean is approximately zero
        for (bin in 0 until 80) {
            var sum = 0.0
            for (f in 0 until features.numFrames) {
                sum += features.flatData[f * 80 + bin]
            }
            val mean = sum / features.numFrames
            assertTrue("Bin $bin mean should be near 0 after CMVN, was $mean", abs(mean) < 1e-3)
        }
    }
}
