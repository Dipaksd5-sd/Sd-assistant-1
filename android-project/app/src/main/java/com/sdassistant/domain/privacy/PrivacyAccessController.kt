package com.sdassistant.domain.privacy

import com.sdassistant.speaker.SpeakerVerificationResult
import com.sdassistant.speaker.SpeakerVerificationStatus
import com.sdassistant.speaker.VerifiedSpeakerModelSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Central Smart Privacy Access states required for SD Assistant.
 * Never treats an unverified speaker as Dipak.
 */
enum class PrivacyAccessState {
    VERIFIED_OWNER,
    UNKNOWN_SPEAKER,
    INSUFFICIENT_AUDIO,
    VERIFICATION_UNAVAILABLE
}

/**
 * Request classification for Smart Privacy Access decisions.
 */
enum class AccessRequestCategory {
    // Public — available to everyone regardless of voice verification state
    NORMAL_CONVERSATION,
    GREETING,
    GENERAL_QUESTION,
    GENERAL_SUPPORT,
    PUBLIC_UTILITY,

    // Owner-private — strictly Dipak only (VERIFIED_OWNER required)
    PERSONAL_MEMORY,
    PRIVATE_HISTORY,
    PRIVATE_FILES,
    PRIVATE_SETTINGS_ACCOUNT,
    OWNER_ONLY_ACTION,

    // High-sensitivity — voice matching alone is NOT sufficient; requires Android Biometric/PIN
    HIGH_SENSITIVITY_ACTION
}

data class PrivacyAccessDecision(
    val allowed: Boolean,
    val accessState: PrivacyAccessState,
    val category: AccessRequestCategory,
    val requiresDeviceBiometricOrPin: Boolean = false,
    val politeRefusalMessage: String? = null
)

/**
 * Central privacy access controller enforcing:
 * 1. Normal conversation, greetings, general questions, and general support are ALWAYS available to everyone.
 * 2. Dipak's personal memories, private history, private files, private settings/account info,
 *    and owner-only actions require VERIFIED_OWNER (or explicit Android Biometric/PIN verification).
 * 3. Highly sensitive actions (phone calls, WhatsApp, Gmail, profile/memory wipe) NEVER authorize
 *    on voice matching alone — Android biometric or PIN confirmation is always required.
 * 4. Unknown/unverified speakers receive the exact polite refusal without leaking whether any private detail exists.
 */
class PrivacyAccessController(
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val _accessState = MutableStateFlow(PrivacyAccessState.VERIFICATION_UNAVAILABLE)
    val accessState: StateFlow<PrivacyAccessState> = _accessState.asStateFlow()

    private val _biometricPinConfirmedUntilMs = MutableStateFlow(0L)
    private val _lastConfidenceScore = MutableStateFlow<Float?>(null)
    val lastConfidenceScore: StateFlow<Float?> = _lastConfidenceScore.asStateFlow()

    /**
     * Maps a local ONNX verification result into one of the four central access states.
     * If verification becomes uncertain (score inside uncertain buffer near threshold or replay suspected),
     * temporarily locks private access without interrupting normal conversation.
     */
    fun updateFromVerification(
        result: SpeakerVerificationResult,
        replaySuspected: Boolean = false
    ): PrivacyAccessState {
        val next = when {
            replaySuspected -> PrivacyAccessState.UNKNOWN_SPEAKER
            result.status == SpeakerVerificationStatus.VERIFIED_OWNER -> {
                val score = result.similarityScore ?: 0f
                // Uncertain margin protection: require clear separation above threshold
                if (score < result.threshold) {
                    PrivacyAccessState.INSUFFICIENT_AUDIO
                } else {
                    PrivacyAccessState.VERIFIED_OWNER
                }
            }
            result.status == SpeakerVerificationStatus.UNKNOWN_SPEAKER ->
                PrivacyAccessState.UNKNOWN_SPEAKER
            result.status == SpeakerVerificationStatus.INSUFFICIENT_AUDIO ->
                PrivacyAccessState.INSUFFICIENT_AUDIO
            result.status == SpeakerVerificationStatus.NOT_ENROLLED ||
                result.status == SpeakerVerificationStatus.MODEL_NOT_INSTALLED ->
                PrivacyAccessState.VERIFICATION_UNAVAILABLE
            else -> PrivacyAccessState.VERIFICATION_UNAVAILABLE
        }
        _lastConfidenceScore.value = result.similarityScore
        _accessState.value = next
        return next
    }

    /**
     * Temporarily locks private access whenever verification becomes uncertain
     * (e.g., overlapping voices, degraded audio, or speaker change in progress).
     */
    fun lockPrivateAccessTemporarily(reasonState: PrivacyAccessState = PrivacyAccessState.INSUFFICIENT_AUDIO) {
        val safeState = if (reasonState == PrivacyAccessState.VERIFIED_OWNER) {
            PrivacyAccessState.INSUFFICIENT_AUDIO
        } else {
            reasonState
        }
        _accessState.value = safeState
    }

    fun markVerificationUnavailable() {
        _accessState.value = PrivacyAccessState.VERIFICATION_UNAVAILABLE
        _lastConfidenceScore.value = null
    }

    fun recordDeviceBiometricOrPinConfirmation(validForMs: Long = DEFAULT_BIOMETRIC_WINDOW_MS) {
        _biometricPinConfirmedUntilMs.value = clockMs() + validForMs
    }

    fun revokeDeviceBiometricOrPinConfirmation() {
        _biometricPinConfirmedUntilMs.value = 0L
    }

    fun hasValidBiometricOrPinConfirmation(): Boolean =
        clockMs() < _biometricPinConfirmedUntilMs.value

    /**
     * Evaluates whether a request in [category] is permitted right now.
     * Never treats an unverified speaker as Dipak.
     */
    fun evaluate(category: AccessRequestCategory): PrivacyAccessDecision {
        val currentState = _accessState.value
        val hasDeviceAuth = hasValidBiometricOrPinConfirmation()

        return when (category) {
            // Everyone can have normal conversations, greetings, general questions, and general support
            AccessRequestCategory.NORMAL_CONVERSATION,
            AccessRequestCategory.GREETING,
            AccessRequestCategory.GENERAL_QUESTION,
            AccessRequestCategory.GENERAL_SUPPORT,
            AccessRequestCategory.PUBLIC_UTILITY -> PrivacyAccessDecision(
                allowed = true,
                accessState = currentState,
                category = category
            )

            // Owner-private information & actions: Dipak only (VERIFIED_OWNER or explicit Android Biometric/PIN)
            AccessRequestCategory.PERSONAL_MEMORY,
            AccessRequestCategory.PRIVATE_HISTORY,
            AccessRequestCategory.PRIVATE_FILES,
            AccessRequestCategory.PRIVATE_SETTINGS_ACCOUNT,
            AccessRequestCategory.OWNER_ONLY_ACTION -> {
                if (currentState == PrivacyAccessState.VERIFIED_OWNER || hasDeviceAuth) {
                    PrivacyAccessDecision(
                        allowed = true,
                        accessState = currentState,
                        category = category
                    )
                } else {
                    PrivacyAccessDecision(
                        allowed = false,
                        accessState = currentState,
                        category = category,
                        requiresDeviceBiometricOrPin = true,
                        politeRefusalMessage = OWNER_PRIVATE_REFUSAL_MESSAGE
                    )
                }
            }

            // Highly sensitive actions: voice matching alone is NEVER enough — require Android Biometric or PIN
            AccessRequestCategory.HIGH_SENSITIVITY_ACTION -> {
                if (hasDeviceAuth) {
                    PrivacyAccessDecision(
                        allowed = true,
                        accessState = currentState,
                        category = category,
                        requiresDeviceBiometricOrPin = false
                    )
                } else {
                    val refusal = if (currentState == PrivacyAccessState.VERIFIED_OWNER) {
                        "Voice verified for ${VerifiedSpeakerModelSpec.OWNER_DISPLAY_NAME}, but Android biometric or PIN confirmation is still required for this sensitive action."
                    } else {
                        OWNER_PRIVATE_REFUSAL_MESSAGE
                    }
                    PrivacyAccessDecision(
                        allowed = false,
                        accessState = currentState,
                        category = category,
                        requiresDeviceBiometricOrPin = true,
                        politeRefusalMessage = refusal
                    )
                }
            }
        }
    }

    /**
     * Maps an Android/Gemini tool name to its Smart Privacy Access category.
     */
    fun classifyTool(toolName: String): AccessRequestCategory = when (toolName) {
        "callContact", "sendWhatsAppMessage", "sendGmail" ->
            AccessRequestCategory.HIGH_SENSITIVITY_ACTION
        "getOwnerPrivateContext" -> AccessRequestCategory.PERSONAL_MEMORY
        "rememberFact", "updateMemory", "forgetFact" -> AccessRequestCategory.PERSONAL_MEMORY
        "openWorkspaceItem", "shareWorkspaceItem", "saveToWorkspace" ->
            AccessRequestCategory.PRIVATE_FILES
        "searchContact", "openSettings", "openWifiSettings", "openBluetoothSettings" ->
            AccessRequestCategory.OWNER_ONLY_ACTION
        "getBatteryInfo", "toggleFlashlight", "setMediaVolume", "setAlarm", "openCamera", "openApp",
        "generateWorkspaceContent", "generateImageAsset" ->
            AccessRequestCategory.PUBLIC_UTILITY
        else -> AccessRequestCategory.NORMAL_CONVERSATION
    }

    /**
     * Lightweight classifier for natural-language utterances so callers/tests can verify
     * that greetings and general questions are always public while personal/private history requests
     * require Dipak verification.
     */
    fun classifyUtterance(text: String): AccessRequestCategory {
        val lower = text.trim().lowercase()
        if (lower.isEmpty()) return AccessRequestCategory.NORMAL_CONVERSATION

        val privateHistoryRegex = Regex(
            """\b(chat history|conversation history|previous chat|past chat|pichli baat|last conversation|what did (i|dipak) say|private history)\b"""
        )
        if (privateHistoryRegex.containsMatchIn(lower)) {
            return AccessRequestCategory.PRIVATE_HISTORY
        }

        val privateFileRegex = Regex(
            """\b(my files|dipak'?s files|private file|my notes|dipak'?s notes|my document|saved document|meri file|mere notes|private workspace)\b"""
        )
        if (privateFileRegex.containsMatchIn(lower)) {
            return AccessRequestCategory.PRIVATE_FILES
        }

        val privateSettingsRegex = Regex(
            """\b(my account|dipak'?s account|my password|my email|my phone number|private settings|api key|bank|upi|address)\b"""
        )
        if (privateSettingsRegex.containsMatchIn(lower)) {
            return AccessRequestCategory.PRIVATE_SETTINGS_ACCOUNT
        }

        val personalInfoRegex = Regex(
            """\b(dipak'?s (personal|memory|memories|info|information|preferences|details|project|goal|schedule|secret)|personal (info|information|memory|memories|details|data)|what do you know about (me|dipak)|mere baare mein|meri personal|remembered about dipak)\b"""
        )
        if (personalInfoRegex.containsMatchIn(lower)) {
            return AccessRequestCategory.PERSONAL_MEMORY
        }

        val greetingRegex = Regex("""^(hi|hello|hey|namaste|good morning|good evening|good afternoon)(\s+sd(\s+assistant)?)?[!?. ]*$""")
        if (greetingRegex.matches(lower)) {
            return AccessRequestCategory.GREETING
        }

        val supportRegex = Regex("""\b(help me|can you help|how do i|explain|guide me|support|assist me)\b""")
        if (supportRegex.containsMatchIn(lower)) {
            return AccessRequestCategory.GENERAL_SUPPORT
        }

        if (lower.endsWith("?") || lower.startsWith("what ") || lower.startsWith("why ") ||
            lower.startsWith("how ") || lower.startsWith("who ") || lower.startsWith("when ")
        ) {
            return AccessRequestCategory.GENERAL_QUESTION
        }

        return AccessRequestCategory.NORMAL_CONVERSATION
    }

    companion object {
        const val OWNER_PRIVATE_REFUSAL_MESSAGE =
            "Sorry, I can't share Dipak's personal information without verifying the owner."
        private const val DEFAULT_BIOMETRIC_WINDOW_MS = 5 * 60 * 1_000L
    }
}
