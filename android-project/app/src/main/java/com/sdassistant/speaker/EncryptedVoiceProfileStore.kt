package com.sdassistant.speaker

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Storage contract for Dipak's encrypted speaker profile (allows deterministic JVM unit testing).
 */
interface VoiceProfileStorage {
    fun saveProfile(profile: EnrolledVoiceProfile)
    fun loadProfile(): EnrolledVoiceProfile?
    fun deleteProfile(): Boolean
    fun hasProfile(): Boolean
    fun saveOptionalRawSample(sampleIndex: Int, pcm16: ShortArray)
    fun clearOptionalRawSamples()
}

/**
 * Android Keystore-backed AES-256-GCM encrypted store for Dipak's speaker embeddings.
 *
 * Security & privacy rules:
 * - Never writes embeddings to plaintext SharedPreferences, external storage, or logs.
 * - Raw voice recordings are NOT stored permanently by default (opt-in flag defaults to false).
 * - Deleting the owner profile wipes both encrypted embeddings and any optional raw samples.
 */
class EncryptedVoiceProfileStore(context: Context) : VoiceProfileStorage {

    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true }

    private val masterKey: MasterKey = MasterKey.Builder(appContext)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()

    private val securePrefs: SharedPreferences = EncryptedSharedPreferences.create(
        appContext,
        PREFS_NAME,
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    override fun saveProfile(profile: EnrolledVoiceProfile) {
        val payload = json.encodeToString(profile)
        securePrefs.edit().putString(KEY_OWNER_PROFILE, payload).commit()
        if (!profile.saveRawSamplesOptIn) {
            clearOptionalRawSamples()
        }
    }

    override fun loadProfile(): EnrolledVoiceProfile? {
        val payload = securePrefs.getString(KEY_OWNER_PROFILE, null) ?: return null
        return runCatching { json.decodeFromString<EnrolledVoiceProfile>(payload) }.getOrNull()
    }

    override fun deleteProfile(): Boolean {
        clearOptionalRawSamples()
        val removed = securePrefs.edit().remove(KEY_OWNER_PROFILE).commit()
        return removed && !hasProfile()
    }

    override fun hasProfile(): Boolean = securePrefs.contains(KEY_OWNER_PROFILE)

    override fun saveOptionalRawSample(sampleIndex: Int, pcm16: ShortArray) {
        val profile = loadProfile()
        if (profile != null && !profile.saveRawSamplesOptIn) return
        val dir = File(appContext.noBackupFilesDir, OPT_IN_SAMPLES_DIR).apply {
            if (!exists()) mkdirs()
        }
        val outFile = File(dir, "dipak_sample_${sampleIndex}.pcm")
        runCatching {
            val bytes = ByteArray(pcm16.size * 2)
            for (i in pcm16.indices) {
                val s = pcm16[i].toInt()
                bytes[i * 2] = (s and 0xFF).toByte()
                bytes[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
            }
            outFile.writeBytes(bytes)
        }
    }

    override fun clearOptionalRawSamples() {
        val dir = File(appContext.noBackupFilesDir, OPT_IN_SAMPLES_DIR)
        if (dir.exists()) {
            dir.listFiles()?.forEach { runCatching { it.delete() } }
            runCatching { dir.delete() }
        }
    }

    companion object {
        private const val PREFS_NAME = "sd_assistant_owner_voice_profile_enc"
        private const val KEY_OWNER_PROFILE = "dipak_voice_profile_v1"
        private const val OPT_IN_SAMPLES_DIR = "owner_voice_samples_optin"
    }
}
