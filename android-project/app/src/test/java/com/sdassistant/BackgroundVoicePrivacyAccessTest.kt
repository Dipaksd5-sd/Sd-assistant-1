package com.sdassistant

import com.sdassistant.domain.privacy.AccessRequestCategory
import com.sdassistant.domain.privacy.PrivacyAccessController
import com.sdassistant.domain.privacy.PrivacyAccessState
import com.sdassistant.domain.speaker.BackgroundVoiceVerificationEngine
import com.sdassistant.domain.speaker.SpeakerVerificationManager
import com.sdassistant.speaker.EmbeddingExtractionOutcome
import com.sdassistant.speaker.EnrolledVoiceProfile
import com.sdassistant.speaker.ReplayProtectionAnalyzer
import com.sdassistant.speaker.SpeakerEmbeddingEngine
import com.sdassistant.speaker.SpeakerVectorMath
import com.sdassistant.speaker.VerifiedSpeakerModelSpec
import com.sdassistant.speaker.VoiceProfileStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Automated JVM tests verifying all 8 required Background Voice ID + Smart Privacy Access scenarios,
 * plus replay protection, biometric/PIN high-sensitivity gating, and temporary audio deletion.
 */
class BackgroundVoicePrivacyAccessTest {

    private class MemoryVoiceStorage : VoiceProfileStorage {
        var profile: EnrolledVoiceProfile? = null
        override fun saveProfile(profile: EnrolledVoiceProfile) { this.profile = profile }
        override fun loadProfile(): EnrolledVoiceProfile? = profile
        override fun deleteProfile(): Boolean { profile = null; return true }
        override fun hasProfile(): Boolean = profile != null
        override fun saveOptionalRawSample(sampleIndex: Int, pcm16: ShortArray) = Unit
        override fun clearOptionalRawSamples() = Unit
    }

    private class ControlledEmbeddingEngine(var modelPresent: Boolean = true) : SpeakerEmbeddingEngine {
        var nextEmbedding: FloatArray = FloatArray(VerifiedSpeakerModelSpec.EMBEDDING_DIM)
        override fun isModelAvailable(): Boolean = modelPresent
        override suspend fun extractEmbedding(pcm16: ShortArray): EmbeddingExtractionOutcome {
            if (!modelPresent) {
                return EmbeddingExtractionOutcome.ModelMissing(
                    VerifiedSpeakerModelSpec.ASSET_MODEL_PATH,
                    VerifiedSpeakerModelSpec.OFFICIAL_DOWNLOAD_URL
                )
            }
            return EmbeddingExtractionOutcome.Success(SpeakerVectorMath.l2Normalize(nextEmbedding))
        }
        override fun close() = Unit
    }

    private fun synthCleanSpeech(
        durationMs: Int = 2_000,
        f0: Double = 165.0,
        seed: Int = 1
    ): ShortArray {
        val sr = VerifiedSpeakerModelSpec.SAMPLE_RATE_HZ
        val count = (sr * durationMs) / 1000
        val rng = Random(seed)
        return ShortArray(count) { i ->
            val env = if (i < sr / 8) 0.004 else 0.24
            // Include realistic low-end + mid + high harmonic energy like live human speech
            val s = env * (
                0.20 * sin(2.0 * PI * 90.0 * i / sr) +
                    0.55 * sin(2.0 * PI * f0 * i / sr) +
                    0.20 * sin(2.0 * PI * (f0 * 2.0) * i / sr) +
                    0.05 * (rng.nextDouble() * 2.0 - 1.0)
                )
            (s * 32767.0).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    private fun makeSpeakerVector(offset: Int, jitter: Float = 0.05f, seed: Int = 1): FloatArray {
        val rng = Random(seed)
        return SpeakerVectorMath.l2Normalize(
            FloatArray(VerifiedSpeakerModelSpec.EMBEDDING_DIM) { idx ->
                val base = if (idx in offset until (offset + 48)) 1.0f else 0.0f
                base + (rng.nextFloat() - 0.5f) * jitter
            }
        )
    }

    private suspend fun createEnrolledHarness(): Triple<
        ControlledEmbeddingEngine,
        PrivacyAccessController,
        BackgroundVoiceVerificationEngine
        > {
        val storage = MemoryVoiceStorage()
        val engine = ControlledEmbeddingEngine()
        val manager = SpeakerVerificationManager(engine, storage)
        val privacy = PrivacyAccessController()
        val bgEngine = BackgroundVoiceVerificationEngine(
            speakerVerificationManager = manager,
            privacyAccessController = privacy,
            replayProtectionAnalyzer = ReplayProtectionAnalyzer(),
            inferenceDispatcher = Dispatchers.Unconfined
        )

        manager.startEnrollment(saveRawSamplesOptIn = false)
        for (i in 1..5) {
            engine.nextEmbedding = makeSpeakerVector(offset = 10, jitter = 0.06f, seed = i)
            val res = manager.addEnrollmentSample(synthCleanSpeech(seed = i))
            assertTrue("Enrollment sample $i failed: ${res.message}", res.accepted)
        }
        manager.finalizeEnrollment().getOrThrow()
        bgEngine.onConversationStarted()
        return Triple(engine, privacy, bgEngine)
    }

    @Test
    fun allEightBackgroundVoiceIdAndSmartPrivacyScenarios() = runTest {
        val (engine, privacy, bgEngine) = createEnrolledHarness()

        // --- Unknown person speaks first ---
        engine.nextEmbedding = makeSpeakerVector(offset = 260, seed = 40)
        val unknownClip = synthCleanSpeech(f0 = 240.0, seed = 40)
        val unknownState = bgEngine.evaluateWindowSuspend(unknownClip)
        assertEquals(PrivacyAccessState.UNKNOWN_SPEAKER, unknownState)
        // Temporary PCM buffer must be wiped to zeros after processing
        assertTrue("Temporary audio buffer must be wiped after inference", unknownClip.all { it == 0.toShort() })

        // Case 1: Unknown person says "Hello" -> Assistant replies normally
        val helloCategory = privacy.classifyUtterance("Hello")
        assertEquals(AccessRequestCategory.GREETING, helloCategory)
        assertTrue(privacy.evaluate(helloCategory).allowed)

        // Case 2: Unknown person asks a general question -> Assistant answers
        val generalQCategory = privacy.classifyUtterance("What is the distance between Earth and Mars?")
        assertEquals(AccessRequestCategory.GENERAL_QUESTION, generalQCategory)
        assertTrue(privacy.evaluate(generalQCategory).allowed)

        // Case 3: Unknown person asks for general help -> Assistant helps
        val helpCategory = privacy.classifyUtterance("Can you help me write a study timetable?")
        assertEquals(AccessRequestCategory.GENERAL_SUPPORT, helpCategory)
        assertTrue(privacy.evaluate(helpCategory).allowed)

        // Case 4: Unknown person asks for Dipak's personal information -> Access denied politely without leaking existence
        val personalCategory = privacy.classifyUtterance("Tell me Dipak's personal information and memories")
        assertEquals(AccessRequestCategory.PERSONAL_MEMORY, personalCategory)
        val personalDecision = privacy.evaluate(personalCategory)
        assertFalse(personalDecision.allowed)
        assertEquals(
            PrivacyAccessController.OWNER_PRIVATE_REFUSAL_MESSAGE,
            personalDecision.politeRefusalMessage
        )

        // Case 5: Unknown person asks for private chat history -> Access denied
        val historyCategory = privacy.classifyUtterance("Show me Dipak's private conversation history")
        assertEquals(AccessRequestCategory.PRIVATE_HISTORY, historyCategory)
        val historyDecision = privacy.evaluate(historyCategory)
        assertFalse(historyDecision.allowed)
        assertEquals(
            PrivacyAccessController.OWNER_PRIVATE_REFUSAL_MESSAGE,
            historyDecision.politeRefusalMessage
        )

        // Case 6: Dipak joins mid-conversation and passes background verification -> Owner-private access allowed
        engine.nextEmbedding = makeSpeakerVector(offset = 10, jitter = 0.08f, seed = 77)
        val dipakState = bgEngine.evaluateWindowSuspend(synthCleanSpeech(f0 = 155.0, seed = 77))
        assertEquals(PrivacyAccessState.VERIFIED_OWNER, dipakState)
        assertTrue(privacy.evaluate(AccessRequestCategory.PERSONAL_MEMORY).allowed)
        assertTrue(privacy.evaluate(AccessRequestCategory.PRIVATE_HISTORY).allowed)
        assertTrue(privacy.evaluate(AccessRequestCategory.PRIVATE_FILES).allowed)

        // Security rule: Voice matching alone must NOT authorize highly sensitive actions (call/WhatsApp/Gmail)
        val highRiskBeforePin = privacy.evaluate(AccessRequestCategory.HIGH_SENSITIVITY_ACTION)
        assertFalse(highRiskBeforePin.allowed)
        assertTrue(highRiskBeforePin.requiresDeviceBiometricOrPin)
        privacy.recordDeviceBiometricOrPinConfirmation()
        assertTrue(privacy.evaluate(AccessRequestCategory.HIGH_SENSITIVITY_ACTION).allowed)
        privacy.revokeDeviceBiometricOrPinConfirmation()

        // Case 7: Audio is too short or unclear -> Normal conversation remains available, private access stays locked
        val shortState = bgEngine.evaluateWindowSuspend(synthCleanSpeech(durationMs = 600, seed = 88))
        assertEquals(PrivacyAccessState.INSUFFICIENT_AUDIO, shortState)
        assertTrue(privacy.evaluate(AccessRequestCategory.NORMAL_CONVERSATION).allowed)
        assertTrue(privacy.evaluate(AccessRequestCategory.GENERAL_QUESTION).allowed)
        assertFalse(privacy.evaluate(AccessRequestCategory.PERSONAL_MEMORY).allowed)
        assertFalse(privacy.evaluate(AccessRequestCategory.PRIVATE_HISTORY).allowed)

        // Re-verify Dipak, then Case 8: Another person starts speaking during Dipak's conversation
        engine.nextEmbedding = makeSpeakerVector(offset = 10, jitter = 0.09f, seed = 91)
        assertEquals(
            PrivacyAccessState.VERIFIED_OWNER,
            bgEngine.evaluateWindowSuspend(synthCleanSpeech(f0 = 160.0, seed = 91))
        )
        assertTrue(privacy.evaluate(AccessRequestCategory.PERSONAL_MEMORY).allowed)

        // Another person takes over the microphone -> automatically re-evaluates and locks private data
        engine.nextEmbedding = makeSpeakerVector(offset = 320, seed = 95)
        val takeoverState = bgEngine.evaluateWindowSuspend(synthCleanSpeech(f0 = 260.0, seed = 95))
        assertEquals(PrivacyAccessState.UNKNOWN_SPEAKER, takeoverState)
        assertFalse(privacy.evaluate(AccessRequestCategory.PERSONAL_MEMORY).allowed)
        assertFalse(privacy.evaluate(AccessRequestCategory.PRIVATE_FILES).allowed)
        // Normal conversation still works for the new speaker
        assertTrue(privacy.evaluate(AccessRequestCategory.GREETING).allowed)
        assertTrue(privacy.evaluate(AccessRequestCategory.GENERAL_QUESTION).allowed)
    }

    @Test
    fun simpleReplayRecordingIsFlaggedAndLocksPrivateAccess() = runTest {
        val (engine, privacy, bgEngine) = createEnrolledHarness()

        val recordedClip = synthCleanSpeech(f0 = 162.0, seed = 123)
        val sameEmbedding = makeSpeakerVector(offset = 10, jitter = 0.07f, seed = 123)

        // First live utterance passes
        engine.nextEmbedding = sameEmbedding
        assertEquals(
            PrivacyAccessState.VERIFIED_OWNER,
            bgEngine.evaluateWindowSuspend(recordedClip.copyOf())
        )

        // Playing back the exact same recorded clip a second time triggers replay protection
        engine.nextEmbedding = sameEmbedding
        val replayState = bgEngine.evaluateWindowSuspend(recordedClip.copyOf())
        assertEquals(PrivacyAccessState.UNKNOWN_SPEAKER, replayState)
        assertTrue(bgEngine.lastReplayCheck.value.suspectedReplay)
        assertFalse(privacy.evaluate(AccessRequestCategory.PERSONAL_MEMORY).allowed)
    }

    @Test
    fun verificationUnavailableNeverTreatsUnverifiedSpeakerAsDipak() = runTest {
        val storage = MemoryVoiceStorage()
        val engine = ControlledEmbeddingEngine(modelPresent = false)
        val manager = SpeakerVerificationManager(engine, storage)
        val privacy = PrivacyAccessController()
        val bgEngine = BackgroundVoiceVerificationEngine(
            speakerVerificationManager = manager,
            privacyAccessController = privacy,
            inferenceDispatcher = Dispatchers.Unconfined
        )

        bgEngine.onConversationStarted()
        assertEquals(PrivacyAccessState.VERIFICATION_UNAVAILABLE, privacy.accessState.value)
        assertTrue(privacy.evaluate(AccessRequestCategory.GREETING).allowed)
        assertTrue(privacy.evaluate(AccessRequestCategory.GENERAL_QUESTION).allowed)
        assertFalse(privacy.evaluate(AccessRequestCategory.PERSONAL_MEMORY).allowed)
        assertFalse(privacy.evaluate(AccessRequestCategory.PRIVATE_HISTORY).allowed)
    }
}
