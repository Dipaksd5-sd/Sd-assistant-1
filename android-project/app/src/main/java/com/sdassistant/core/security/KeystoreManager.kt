package com.sdassistant.core.security

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.sdassistant.BuildConfig

/**
 * Android Keystore-backed encrypted credential store.
 * Keeps the Gemini API key encrypted at rest using AES256-GCM / AES256-SIV.
 */
class KeystoreManager(context: Context) {

    private val masterKey: MasterKey = MasterKey.Builder(context)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()

    private val securePrefs: SharedPreferences = EncryptedSharedPreferences.create(
        context,
        PREFS_NAME,
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun saveApiKey(apiKey: String) {
        securePrefs.edit().putString(KEY_GEMINI_API, apiKey.trim()).apply()
    }

    fun getApiKey(): String? {
        val stored = securePrefs.getString(KEY_GEMINI_API, null)?.trim()
        if (!stored.isNullOrEmpty()) return stored
        val devKey = BuildConfig.DEV_GEMINI_API_KEY.trim()
        return devKey.ifEmpty { null }
    }

    fun clearApiKey() {
        securePrefs.edit().remove(KEY_GEMINI_API).apply()
    }

    fun hasApiKey(): Boolean = !getApiKey().isNullOrBlank()

    companion object {
        private const val PREFS_NAME = "sd_assistant_keystore_prefs"
        private const val KEY_GEMINI_API = "gemini_api_key_encrypted"
    }
}
