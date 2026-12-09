package com.sdassistant.domain.speaker

import com.sdassistant.speaker.AudioQualityAnalyzer
import com.sdassistant.speaker.AudioQualityReport
import com.sdassistant.speaker.CalibrationSummary
import com.sdassistant.speaker.EmbeddingExtractionOutcome
import com.sdassistant.speaker.EnrolledVoiceProfile
import com.sdassistant.speaker.SpeakerEmbeddingEngine
import com.sdassistant.speaker.SpeakerVectorMath
import com.sdassistant.speaker.SpeakerVerificationResult
import com.sdassistant.speaker.SpeakerVerificationStatus
import com.sdassistant.speaker.VerifiedSpeakerModelSpec
import com.sdassistant.speaker.VoiceProfileStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.sqrt

data class EnrollmentDraftState(
    val isInProgress: Boolean = false,
    val ownerName: String = VerifiedSpeakerModelSpec.OWNER_DISPLAY_NAME,
    val collectedSamples: Int = 0,
    val minRequiredSamples: Int = VerifiedSpeakerModelSpec.MIN_ENROLLMENT_SAMPLES,
    val maxSamples: Int = VerifiedSpeakerModelSpec.MAX_ENROLLMENT_SAMPLES,
    val nextPrompt: String = VerifiedSpeakerModelSpec.ENROLLMENT_PROMPTS.first(),
    val lastQualityReport: AudioQualityReport? = null,
    val saveRawSamplesOptIn: Boolean = false,
    val statusMessage: String = "Ready to enroll ${VerifiedSpeakerModelSpec.OWNER_DISPLAY_NAME}'s voice (5–10 short samples)."
)

data class SpeakerEnrollmentStepResult(
    val accepted: Boolean,
    val collectedCount: Int,
    val canFinalize: Boolean,
    val qualityReport: AudioQualityReport?,
    val message: String
)

/**
 * Clean Architecture domain coordinator for Dipak's on-device speaker enrollment,
 * verification, threshold calibration, and privileged-access gating.
 *
 * Strict privacy & security invariants:
 * - Processes voice 100% locally via [SpeakerEmbeddingEngine] (ONNX Runtime Mobile).
 * - Never uploads raw recordings or embeddings to Gemini or any cloud server.
 * - Never logs raw audio samples or speaker embeddings.
 * - Does NOT claim liveness detection; provides explicit anti-spoofing disclaimer
 *   and supports Android device authentication fallback for privileged actions.
 */
class SpeakerVerificationManager(
    private val embeddingEngine: SpeakerEmbeddingEngine,
    private val profileStorage: VoiceProfileStorage,
    private val qualityAnalyzer: AudioQualityAnalyzer = AudioQualityAnalyzer(),
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val _profile = MutableStateFlow(profileStorage.loadProfile())
    val profile: StateFlow<EnrolledVoiceProfile?> = _profile.asStateFlow()

    private val _enrollmentDraft = MutableStateFlow(EnrollmentDraftState())
    val enrollmentDraft: StateFlow<EnrollmentDraftState> = _enrollmentDraft.asStateFlow()

    private val _lastVerification = MutableStateFlow(buildInitialVerificationState())
    val lastVerification: StateFlow<SpeakerVerificationResult> = _lastVerification.asStateFlow()

    private val _deviceFallbackUnlockUntilMs = MutableStateFlow(0L)

    // In-memory staging embeddings during active enrollment; cleared on finalize/cancel
    private val stagedEmbeddings = mutableListOf<FloatArray>()
    private val stagedRawSamplesOptIn = mutableListOf<ShortArray>()
    @Volatile
    private var lastExtractedEmbedding: FloatArray? = null

    fun lastExtractedEmbeddingForReplayCheck(): FloatArray? = lastExtractedEmbedding?.copyOf()

    fun isModelAvailable(): Boolean = embeddingEngine.isModelAvailable()

    fun isOwnerEnrolled(): Boolean = _profile.value != null

    fun hasActiveDeviceFallbackUnlock(): Boolean =
        clockMs() < _deviceFallbackUnlockUntilMs.value

    fun grantTemporaryDeviceFallbackUnlock(durationMs: Long = DEFAULT_FALLBACK_UNLOCK_MS) {
        _deviceFallbackUnlockUntilMs.value = clockMs() + durationMs
    }

    fun revokeDeviceFallbackUnlock() {
        _deviceFallbackUnlockUntilMs.value = 0L
    }

    /**
     * Authorizes owner-level commands and private memory access:
     * - If no owner voice profile is enrolled yet, preserves existing SD Assistant functionality.
     * - Once Dipak is enrolled, requires either VERIFIED_OWNER from the local ONNX engine
     *   OR an active Android BiometricPrompt/Device Credential unlock.
     */
    fun isOwnerAuthorizedForPrivilegedAction(): Boolean {
        if (_profile.value == null) return true
        if (hasActiveDeviceFallbackUnlock()) return true
        return _lastVerification.value.status == SpeakerVerificationStatus.VERIFIED_OWNER
    }

    fun startEnrollment(saveRawSamplesOptIn: Boolean = false) {
        stagedEmbeddings.clear()
        stagedRawSamplesOptIn.clear()
        _enrollmentDraft.value = EnrollmentDraftState(
            isInProgress = true,
            collectedSamples = 0,
            nextPrompt = VerifiedSpeakerModelSpec.ENROLLMENT_PROMPTS.first(),
            saveRawSamplesOptIn = saveRawSamplesOptIn,
            statusMessage = "Speak sample 1 of ${VerifiedSpeakerModelSpec.MIN_ENROLLMENT_SAMPLES}–${VerifiedSpeakerModelSpec.MAX_ENROLLMENT_SAMPLES} naturally."
        )
    }

    fun cancelEnrollment() {
        stagedEmbeddings.clear()
        stagedRawSamplesOptIn.clear()
        _enrollmentDraft.value = EnrollmentDraftState(
            isInProgress = false,
            statusMessage = "Enrollment cancelled."
        )
    }

    fun setSaveRawSamplesOptIn(enabled: Boolean) {
        _enrollmentDraft.value = _enrollmentDraft.value.copy(saveRawSamplesOptIn = enabled)
        val existing = _profile.value
        if (existing != null) {
            val updated = existing.copy(
                saveRawSamplesOptIn = enabled,
                updatedAtEpochMs = clockMs()
            )
            profileStorage.saveProfile(updated)
            if (!enabled) profileStorage.clearOptionalRawSamples()
            _profile.value = updated
        }
    }

    suspend fun addEnrollmentSample(pcm16: ShortArray): SpeakerEnrollmentStepResult {
        if (!_enrollmentDraft.value.isInProgress) {
            startEnrollment(_enrollmentDraft.value.saveRawSamplesOptIn)
        }
        if (stagedEmbeddings.size >= VerifiedSpeakerModelSpec.MAX_ENROLLMENT_SAMPLES) {
            return SpeakerEnrollmentStepResult(
                accepted = false,
                collectedCount = stagedEmbeddings.size,
                canFinalize = true,
                qualityReport = null,
                message = "Maximum ${VerifiedSpeakerModelSpec.MAX_ENROLLMENT_SAMPLES} samples reached. Tap Save Profile to finish."
            )
        }

        val quality = qualityAnalyzer.analyze(pcm16)
        if (!quality.isAcceptable) {
            _enrollmentDraft.value = _enrollmentDraft.value.copy(
                lastQualityReport = quality,
                statusMessage = quality.message
            )
            return SpeakerEnrollmentStepResult(
                accepted = false,
                collectedCount = stagedEmbeddings.size,
                canFinalize = stagedEmbeddings.size >= VerifiedSpeakerModelSpec.MIN_ENROLLMENT_SAMPLES,
                qualityReport = quality,
                message = quality.message
            )
        }

        val outcome = embeddingEngine.extractEmbedding(pcm16)
        return when (outcome) {
            is EmbeddingExtractionOutcome.ModelMissing -> {
                val msg = "Speaker verification ONNX model not installed at ${outcome.expectedAssetPath}."
                _enrollmentDraft.value = _enrollmentDraft.value.copy(statusMessage = msg)
                SpeakerEnrollmentStepResult(
                    accepted = false,
                    collectedCount = stagedEmbeddings.size,
                    canFinalize = false,
                    qualityReport = quality,
                    message = msg
                )
            }
            is EmbeddingExtractionOutcome.Failure -> {
                _enrollmentDraft.value = _enrollmentDraft.value.copy(statusMessage = outcome.reason)
                SpeakerEnrollmentStepResult(
                    accepted = false,
                    collectedCount = stagedEmbeddings.size,
                    canFinalize = stagedEmbeddings.size >= VerifiedSpeakerModelSpec.MIN_ENROLLMENT_SAMPLES,
                    qualityReport = quality,
                    message = outcome.reason
                )
            }
            is EmbeddingExtractionOutcome.Success -> {
                // Consistency guard: reject samples that strongly diverge from already-recorded owner samples
                if (stagedEmbeddings.size >= 2) {
                    val tempCentroid = SpeakerVectorMath.computeCentroid(stagedEmbeddings)
                    val consistency = SpeakerVectorMath.cosineSimilarity(outcome.embedding, tempCentroid)
                    if (consistency < MIN_ENROLLMENT_CONSISTENCY) {
                        val msg = "Sample did not match earlier voice samples (consistency ${"%.2f".format(consistency)}). Please have only ${VerifiedSpeakerModelSpec.OWNER_DISPLAY_NAME} speak in a steady voice."
                        _enrollmentDraft.value = _enrollmentDraft.value.copy(
                            lastQualityReport = quality,
                            statusMessage = msg
                        )
                        return SpeakerEnrollmentStepResult(
                            accepted = false,
                            collectedCount = stagedEmbeddings.size,
                            canFinalize = stagedEmbeddings.size >= VerifiedSpeakerModelSpec.MIN_ENROLLMENT_SAMPLES,
                            qualityReport = quality,
                            message = msg
                        )
                    }
                }

                stagedEmbeddings.add(outcome.embedding)
                if (_enrollmentDraft.value.saveRawSamplesOptIn) {
                    stagedRawSamplesOptIn.add(pcm16.copyOf())
                }

                val count = stagedEmbeddings.size
                val nextPrompt = VerifiedSpeakerModelSpec.ENROLLMENT_PROMPTS[
                    count % VerifiedSpeakerModelSpec.ENROLLMENT_PROMPTS.size
                ]
                val canFinish = count >= VerifiedSpeakerModelSpec.MIN_ENROLLMENT_SAMPLES
                val msg = if (canFinish) {
                    "Sample $count accepted. You can save ${VerifiedSpeakerModelSpec.OWNER_DISPLAY_NAME}'s profile now or add up to ${VerifiedSpeakerModelSpec.MAX_ENROLLMENT_SAMPLES} samples."
                } else {
                    "Sample $count of ${VerifiedSpeakerModelSpec.MIN_ENROLLMENT_SAMPLES} accepted."
                }

                _enrollmentDraft.value = _enrollmentDraft.value.copy(
                    collectedSamples = count,
                    nextPrompt = nextPrompt,
                    lastQualityReport = quality,
                    statusMessage = msg
                )

                SpeakerEnrollmentStepResult(
                    accepted = true,
                    collectedCount = count,
                    canFinalize = canFinish,
                    qualityReport = quality,
                    message = msg
                )
            }
        }
    }

    fun finalizeEnrollment(): Result<CalibrationSummary> {
        if (stagedEmbeddings.size < VerifiedSpeakerModelSpec.MIN_ENROLLMENT_SAMPLES) {
            return Result.failure(
                IllegalStateException(
                    "Need at least ${VerifiedSpeakerModelSpec.MIN_ENROLLMENT_SAMPLES} quality samples (have ${stagedEmbeddings.size})."
                )
            )
        }

        val optInRaw = _enrollmentDraft.value.saveRawSamplesOptIn
        val calibration = buildProfileAndPersist(
            embeddings = stagedEmbeddings.toList(),
            customThresholdOverride = null,
            saveRawOptIn = optInRaw,
            existingEnrolledAt = null
        )

        if (optInRaw) {
            stagedRawSamplesOptIn.forEachIndexed { idx, pcm ->
                profileStorage.saveOptionalRawSample(idx + 1, pcm)
            }
        } else {
            profileStorage.clearOptionalRawSamples()
        }

        stagedEmbeddings.clear()
        stagedRawSamplesOptIn.clear()
        _enrollmentDraft.value = EnrollmentDraftState(
            isInProgress = false,
            collectedSamples = calibration.sampleCount,
            saveRawSamplesOptIn = optInRaw,
            statusMessage = "${VerifiedSpeakerModelSpec.OWNER_DISPLAY_NAME}'s voice profile enrolled (${calibration.sampleCount} samples, calibrated threshold ${"%.2f".format(calibration.recommendedThreshold)})."
        )
        _lastVerification.value = SpeakerVerificationResult(
            status = SpeakerVerificationStatus.VERIFIED_OWNER,
            ownerName = VerifiedSpeakerModelSpec.OWNER_DISPLAY_NAME,
            similarityScore = calibration.intraOwnerMeanScore,
            threshold = calibration.activeThreshold,
            message = "Owner ${VerifiedSpeakerModelSpec.OWNER_DISPLAY_NAME} enrolled and calibrated locally."
        )
        return Result.success(calibration)
    }

    /**
     * Appends a new verified quality voice sample to Dipak's existing enrolled profile
     * (useful for adapting to different environments/microphones) and recalibrates centroid/threshold.
     */
    suspend fun addSampleToExistingProfile(pcm16: ShortArray): SpeakerEnrollmentStepResult {
        val current = _profile.value
            ?: return SpeakerEnrollmentStepResult(
                accepted = false,
                collectedCount = 0,
                canFinalize = false,
                qualityReport = null,
                message = "No owner profile enrolled yet. Start initial enrollment first."
            )

        val quality = qualityAnalyzer.analyze(pcm16)
        if (!quality.isAcceptable) {
            return SpeakerEnrollmentStepResult(
                accepted = false,
                collectedCount = current.sampleEmbeddings.size,
                canFinalize = true,
                qualityReport = quality,
                message = quality.message
            )
        }

        return when (val outcome = embeddingEngine.extractEmbedding(pcm16)) {
            is EmbeddingExtractionOutcome.ModelMissing -> SpeakerEnrollmentStepResult(
                accepted = false,
                collectedCount = current.sampleEmbeddings.size,
                canFinalize = true,
                qualityReport = quality,
                message = "ONNX model missing at ${outcome.expectedAssetPath}."
            )
            is EmbeddingExtractionOutcome.Failure -> SpeakerEnrollmentStepResult(
                accepted = false,
                collectedCount = current.sampleEmbeddings.size,
                canFinalize = true,
                qualityReport = quality,
                message = outcome.reason
            )
            is EmbeddingExtractionOutcome.Success -> {
                val existingCentroid = current.centroidEmbedding.toFloatArray()
                val sim = SpeakerVectorMath.cosineSimilarity(outcome.embedding, existingCentroid)
                if (sim < current.configuredThreshold * 0.85f) {
                    return SpeakerEnrollmentStepResult(
                        accepted = false,
                        collectedCount = current.sampleEmbeddings.size,
                        canFinalize = true,
                        qualityReport = quality,
                        message = "New sample did not closely match ${current.ownerName}'s profile (score ${"%.2f".format(sim)}). Rejected for security."
                    )
                }

                val merged = current.sampleEmbeddings.map { it.toFloatArray() }
                    .takeLast(VerifiedSpeakerModelSpec.MAX_ENROLLMENT_SAMPLES - 1) + outcome.embedding

                val cal = buildProfileAndPersist(
                    embeddings = merged,
                    customThresholdOverride = current.configuredThreshold,
                    saveRawOptIn = current.saveRawSamplesOptIn,
                    existingEnrolledAt = current.enrolledAtEpochMs
                )
                if (current.saveRawSamplesOptIn) {
                    profileStorage.saveOptionalRawSample(cal.sampleCount, pcm16)
                }
                SpeakerEnrollmentStepResult(
                    accepted = true,
                    collectedCount = cal.sampleCount,
                    canFinalize = true,
                    qualityReport = quality,
                    message = "Added new sample for ${current.ownerName} (${cal.sampleCount} total samples)."
                )
            }
        }
    }

    fun reEnrollOwner(saveRawSamplesOptIn: Boolean = false) {
        deleteOwnerProfile()
        startEnrollment(saveRawSamplesOptIn)
    }

    fun deleteOwnerProfile(): Boolean {
        stagedEmbeddings.clear()
        stagedRawSamplesOptIn.clear()
        revokeDeviceFallbackUnlock()
        val deleted = profileStorage.deleteProfile()
        _profile.value = null
        _enrollmentDraft.value = EnrollmentDraftState(
            isInProgress = false,
            statusMessage = "Owner voice profile deleted from device Keystore."
        )
        _lastVerification.value = buildInitialVerificationState()
        return deleted
    }

    fun setConfiguredThreshold(newThreshold: Float) {
        val clamped = newThreshold.coerceIn(
            VerifiedSpeakerModelSpec.MIN_CONFIGURABLE_THRESHOLD,
            VerifiedSpeakerModelSpec.MAX_CONFIGURABLE_THRESHOLD
        )
        val current = _profile.value ?: return
        val updated = current.copy(
            configuredThreshold = clamped,
            updatedAtEpochMs = clockMs()
        )
        profileStorage.saveProfile(updated)
        _profile.value = updated
    }

    fun resetThresholdToCalibratedRecommended() {
        val current = _profile.value ?: return
        setConfiguredThreshold(current.recommendedThreshold)
    }

    /**
     * Runtime speaker verification pipeline:
     * 1. Check enrollment & ONNX model availability.
     * 2. Validate audio quality (reject short, silent, noisy, or clipped audio -> INSUFFICIENT_AUDIO).
     * 3. Run 80-dim log-mel fbank + ONNX CAM++ embedding extraction locally.
     * 4. Compute cosine similarity against Dipak's enrolled centroid + top sample consistency.
     * 5. Compare against Dipak's configurable calibrated threshold -> VERIFIED_OWNER or UNKNOWN_SPEAKER.
     */
    suspend fun verifySpeaker(pcm16: ShortArray): SpeakerVerificationResult {
        val currentProfile = _profile.value
        if (currentProfile == null) {
            val res = SpeakerVerificationResult(
                status = SpeakerVerificationStatus.NOT_ENROLLED,
                message = "Owner voice profile for ${VerifiedSpeakerModelSpec.OWNER_DISPLAY_NAME} is not enrolled yet."
            )
            _lastVerification.value = res
            return res
        }

        val quality = qualityAnalyzer.analyze(pcm16)
        if (!quality.isAcceptable) {
            val res = SpeakerVerificationResult(
                status = SpeakerVerificationStatus.INSUFFICIENT_AUDIO,
                ownerName = currentProfile.ownerName,
                threshold = currentProfile.configuredThreshold,
                qualityReport = quality,
                message = quality.message
            )
            _lastVerification.value = res
            return res
        }

        val outcome = embeddingEngine.extractEmbedding(pcm16)
        val result = when (outcome) {
            is EmbeddingExtractionOutcome.ModelMissing -> SpeakerVerificationResult(
                status = SpeakerVerificationStatus.MODEL_NOT_INSTALLED,
                ownerName = currentProfile.ownerName,
                threshold = currentProfile.configuredThreshold,
                qualityReport = quality,
                message = "ONNX model missing at ${outcome.expectedAssetPath}. Download from verified release URL."
            )
            is EmbeddingExtractionOutcome.Failure -> SpeakerVerificationResult(
                status = SpeakerVerificationStatus.INSUFFICIENT_AUDIO,
                ownerName = currentProfile.ownerName,
                threshold = currentProfile.configuredThreshold,
                qualityReport = quality,
                message = outcome.reason
            )
            is EmbeddingExtractionOutcome.Success -> {
                lastExtractedEmbedding = outcome.embedding.copyOf()
                val centroid = currentProfile.centroidEmbedding.toFloatArray()
                val centroidSim = SpeakerVectorMath.cosineSimilarity(outcome.embedding, centroid)
                // Blend centroid similarity (80%) with max enrolled sample similarity (20%)
                val bestSampleSim = currentProfile.sampleEmbeddings
                    .maxOfOrNull { SpeakerVectorMath.cosineSimilarity(outcome.embedding, it.toFloatArray()) }
                    ?: centroidSim
                val combinedScore = (0.80f * centroidSim + 0.20f * bestSampleSim).coerceIn(-1f, 1f)
                val threshold = currentProfile.configuredThreshold

                if (combinedScore >= threshold) {
                    SpeakerVerificationResult(
                        status = SpeakerVerificationStatus.VERIFIED_OWNER,
                        ownerName = currentProfile.ownerName,
                        similarityScore = combinedScore,
                        threshold = threshold,
                        qualityReport = quality,
                        message = "Verified ${currentProfile.ownerName} locally (score ${"%.2f".format(combinedScore)} >= ${"%.2f".format(threshold)})."
                    )
                } else {
                    SpeakerVerificationResult(
                        status = SpeakerVerificationStatus.UNKNOWN_SPEAKER,
                        ownerName = currentProfile.ownerName,
                        similarityScore = combinedScore,
                        threshold = threshold,
                        qualityReport = quality,
                        message = "Unknown speaker (score ${"%.2f".format(combinedScore)} < ${"%.2f".format(threshold)}). Private data & owner commands restricted."
                    )
                }
            }
        }

        _lastVerification.value = result
        return result
    }

    /**
     * Explicit calibration/test hook used by the Voice Registration Management panel.
     */
    suspend fun testRegisteredVoice(pcm16: ShortArray): SpeakerVerificationResult =
        verifySpeaker(pcm16)

    fun resetSessionVerification() {
        lastExtractedEmbedding = null
        _lastVerification.value = buildInitialVerificationState()
    }

    fun releaseResources() {
        embeddingEngine.close()
    }

    private fun buildProfileAndPersist(
        embeddings: List<FloatArray>,
        customThresholdOverride: Float?,
        saveRawOptIn: Boolean,
        existingEnrolledAt: Long?
    ): CalibrationSummary {
        val normalized = embeddings.map { SpeakerVectorMath.l2Normalize(it) }
        val centroid = SpeakerVectorMath.computeCentroid(normalized)

        // Compute leave-one-out / centroid intra-owner similarity statistics for threshold calibration
        val scores = normalized.map { emb ->
            SpeakerVectorMath.cosineSimilarity(emb, centroid)
        }
        val mean = scores.average().toFloat()
        val minScore = scores.minOrNull() ?: mean
        val variance = scores.map { (it - mean) * (it - mean) }.average()
        val stdDev = sqrt(variance).toFloat()

        // Calibrated threshold: sits safely below Dipak's intra-speaker cluster while keeping impostors out
        val recommended = (minScore - maxOf(0.08f, stdDev * 1.75f)).coerceIn(
            VerifiedSpeakerModelSpec.MIN_CONFIGURABLE_THRESHOLD,
            VerifiedSpeakerModelSpec.MAX_CONFIGURABLE_THRESHOLD
        )
        val activeThreshold = (customThresholdOverride ?: recommended).coerceIn(
            VerifiedSpeakerModelSpec.MIN_CONFIGURABLE_THRESHOLD,
            VerifiedSpeakerModelSpec.MAX_CONFIGURABLE_THRESHOLD
        )

        val now = clockMs()
        val profile = EnrolledVoiceProfile(
            ownerName = VerifiedSpeakerModelSpec.OWNER_DISPLAY_NAME,
            modelId = VerifiedSpeakerModelSpec.MODEL_ID,
            embeddingDim = centroid.size,
            centroidEmbedding = centroid.toList(),
            sampleEmbeddings = normalized.map { it.toList() },
            configuredThreshold = activeThreshold,
            recommendedThreshold = recommended,
            intraOwnerMeanScore = mean,
            intraOwnerMinScore = minScore,
            enrolledAtEpochMs = existingEnrolledAt ?: now,
            updatedAtEpochMs = now,
            saveRawSamplesOptIn = saveRawOptIn
        )
        profileStorage.saveProfile(profile)
        _profile.value = profile

        return CalibrationSummary(
            sampleCount = normalized.size,
            intraOwnerMinScore = minScore,
            intraOwnerMeanScore = mean,
            intraOwnerStdDev = stdDev,
            recommendedThreshold = recommended,
            activeThreshold = activeThreshold
        )
    }

    private fun buildInitialVerificationState(): SpeakerVerificationResult {
        val prof = profileStorage.loadProfile()
        return if (prof == null) {
            SpeakerVerificationResult(
                status = SpeakerVerificationStatus.NOT_ENROLLED,
                message = "Owner voice profile for ${VerifiedSpeakerModelSpec.OWNER_DISPLAY_NAME} not enrolled."
            )
        } else {
            SpeakerVerificationResult(
                status = SpeakerVerificationStatus.INSUFFICIENT_AUDIO,
                ownerName = prof.ownerName,
                threshold = prof.configuredThreshold,
                message = "Awaiting voice sample to verify ${prof.ownerName}."
            )
        }
    }

    companion object {
        private const val MIN_ENROLLMENT_CONSISTENCY = 0.45f
        private const val DEFAULT_FALLBACK_UNLOCK_MS = 5 * 60 * 1_000L // 5 minutes
    }
}
