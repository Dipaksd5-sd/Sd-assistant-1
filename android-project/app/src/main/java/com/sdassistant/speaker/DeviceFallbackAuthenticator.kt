package com.sdassistant.speaker

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Android device authentication fallback (Biometric strong + device PIN/pattern/password).
 *
 * Used whenever Dipak's voice cannot be verified (e.g. noisy environment, UNKNOWN_SPEAKER)
 * or when high-risk actions require stronger authentication than voice matching alone.
 */
class DeviceFallbackAuthenticator {

    fun canAuthenticate(activity: FragmentActivity): Boolean {
        val manager = BiometricManager.from(activity)
        val result = manager.canAuthenticate(ALLOWED_AUTHENTICATORS)
        return result == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun authenticateOwner(
        activity: FragmentActivity,
        title: String = "Verify Owner (${VerifiedSpeakerModelSpec.OWNER_DISPLAY_NAME})",
        subtitle: String = "Confirm your device lock to authorize privileged SD Assistant actions.",
        onResult: (authenticated: Boolean, message: String) -> Unit
    ) {
        if (!canAuthenticate(activity)) {
            onResult(false, "Device lock screen / biometric authentication is not configured on this phone.")
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                onResult(true, "Owner ${VerifiedSpeakerModelSpec.OWNER_DISPLAY_NAME} verified via Android device authentication.")
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                onResult(false, "Device authentication cancelled or failed: $errString")
            }

            override fun onAuthenticationFailed() {
                // System prompt remains open for retry
            }
        }

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(ALLOWED_AUTHENTICATORS)
            .build()

        BiometricPrompt(activity, executor, callback).authenticate(promptInfo)
    }

    companion object {
        private const val ALLOWED_AUTHENTICATORS =
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
    }
}
