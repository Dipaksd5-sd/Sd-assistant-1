package com.sdassistant.speaker

import kotlinx.serialization.Serializable

/**
 * Verified pretrained ONNX speaker-verification model specification.
 *
 * Model: Alibaba 3D-Speaker CAM++ trained on VoxCeleb (16 kHz), exported & distributed
 * by k2-fsa/sherpa-onnx under the Apache-2.0 license.
 */
object VerifiedSpeakerModelSpec {
    const val OWNER_DISPLAY_NAME = "Dipak"
    const val MODEL_ID = "3dspeaker_speech_campplus_sv_en_voxceleb_16k"
    const val MODEL_FILENAME = "3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx"
    const val ASSET_MODEL_PATH = "models/$MODEL_FILENAME"
    const val OFFICIAL_DOWNLOAD_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/$MODEL_FILENAME"
    const val LICENSE = "Apache-2.0 (Alibaba 3D-Speaker & k2-fsa/sherpa-onnx)"
    const val EXPECTED_SIZE_BYTES = 29_596_978L

    const val SAMPLE_RATE_HZ = 16_000
    const val FBANK_NUM_BINS = 80
    const val EMBEDDING_DIM = 512

    const val MIN_ENROLLMENT_SAMPLES = 5
    const val MAX_ENROLLMENT_SAMPLES = 10

    const val MIN_CONFIGURABLE_THRESHOLD = 0.45f
    const val MAX_CONFIGURABLE_THRESHOLD = 0.85f
    const val INITIAL_UNCALIBRATED_THRESHOLD = 0.62f

    const val ANTI_SPOOFING_WARNING =
        "Speaker verification matches voice characteristics locally and is NOT liveness detection. " +
            "Voice recordings or replay attacks may reduce security; use Android device authentication for high-risk actions."

    val ENROLLMENT_PROMPTS = listOf(
        "Hello SD Assistant, main Dipak bol raha hoon, aaj ka schedule check karo.",
        "SD, please verify my voice profile for private assistant commands.",
        "Hey SD, aaj ka mausam aur mere important reminders batao.",
        "SD Assistant, mere personal workspace aur long-term notes ko secure rakho.",
        "Good morning SD, open my project notes and keep everything synced locally.",
        "Boss Dipak speaking, confirm karne ke baad hi calls ya messages bhejna.",
        "SD, mere coding projects aur preferences ko hamesha yaad rakhna.",
        "Hey SD, set a quick reminder for tomorrow morning at seven thirty.",
        "SD Assistant, mera voice profile on-device encrypted rehna chahiye.",
        "Thank you SD, yeh mera final enrollment voice sample hai."
    )
}

enum class SpeakerVerificationStatus {
    VERIFIED_OWNER,
    UNKNOWN_SPEAKER,
    INSUFFICIENT_AUDIO,
    NOT_ENROLLED,
    MODEL_NOT_INSTALLED
}

enum class AudioQualityIssue {
    OK,
    EMPTY,
    TOO_SHORT,
    TOO_QUIET,
    TOO_NOISY,
    CLIPPED
}

data class AudioQualityReport(
    val isAcceptable: Boolean,
    val issue: AudioQualityIssue,
    val totalDurationMs: Int,
    val activeSpeechMs: Int,
    val speechRmsDb: Float,
    val noiseFloorDb: Float,
    val snrDb: Float,
    val clippedRatio: Float,
    val message: String
)

data class SpeakerVerificationResult(
    val status: SpeakerVerificationStatus,
    val ownerName: String = VerifiedSpeakerModelSpec.OWNER_DISPLAY_NAME,
    val similarityScore: Float? = null,
    val threshold: Float = VerifiedSpeakerModelSpec.INITIAL_UNCALIBRATED_THRESHOLD,
    val qualityReport: AudioQualityReport? = null,
    val message: String,
    val livenessDisclaimer: String = VerifiedSpeakerModelSpec.ANTI_SPOOFING_WARNING
)

data class CalibrationSummary(
    val sampleCount: Int,
    val intraOwnerMinScore: Float,
    val intraOwnerMeanScore: Float,
    val intraOwnerStdDev: Float,
    val recommendedThreshold: Float,
    val activeThreshold: Float
)

@Serializable
data class EnrolledVoiceProfile(
    val ownerName: String = VerifiedSpeakerModelSpec.OWNER_DISPLAY_NAME,
    val modelId: String = VerifiedSpeakerModelSpec.MODEL_ID,
    val embeddingDim: Int = VerifiedSpeakerModelSpec.EMBEDDING_DIM,
    val centroidEmbedding: List<Float>,
    val sampleEmbeddings: List<List<Float>>,
    val configuredThreshold: Float,
    val recommendedThreshold: Float,
    val intraOwnerMeanScore: Float,
    val intraOwnerMinScore: Float,
    val enrolledAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val saveRawSamplesOptIn: Boolean = false
)
