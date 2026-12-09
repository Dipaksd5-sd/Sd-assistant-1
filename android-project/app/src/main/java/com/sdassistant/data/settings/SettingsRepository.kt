package com.sdassistant.data.settings

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class LanguageMode(val id: String) {
    AUTO("auto"),
    HINDI("hindi"),
    HINGLISH("hinglish"),
    ENGLISH("english");

    companion object {
        fun fromId(id: String?): LanguageMode = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

/**
 * Voice and model configuration remain flexible — no forced gender or hardcoded voice identity.
 * If voiceName is null or blank, the Gemini Live session omits speechConfig.voiceConfig
 * until the user supplies their preferred voice configuration.
 */
data class AssistantSettings(
    val modelName: String = DEFAULT_LIVE_MODEL,
    val fallbackModelName: String = FALLBACK_LIVE_MODEL,
    val voiceName: String? = null,
    val languageMode: LanguageMode = LanguageMode.AUTO,
    val wakeWordEnabled: Boolean = true,
    val imageGenerationEnabled: Boolean = false,
    val personalityCustomInstructions: String = ""
) {
    companion object {
        const val DEFAULT_LIVE_MODEL = "gemini-3.1-flash-live-preview"
        const val FALLBACK_LIVE_MODEL = "gemini-4-live"
    }
}

class SettingsRepository(context: Context) {

    private val prefs = context.getSharedPreferences("sd_assistant_settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AssistantSettings> = _settings.asStateFlow()

    fun updateModel(modelName: String) {
        prefs.edit().putString(KEY_MODEL, modelName.trim()).apply()
        _settings.value = loadSettings()
    }

    fun updateVoiceName(voiceName: String?) {
        val cleaned = voiceName?.trim()?.ifEmpty { null }
        prefs.edit().putString(KEY_VOICE, cleaned).apply()
        _settings.value = loadSettings()
    }

    fun updateLanguageMode(mode: LanguageMode) {
        prefs.edit().putString(KEY_LANGUAGE, mode.id).apply()
        _settings.value = loadSettings()
    }

    fun setWakeWordEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WAKE_WORD, enabled).apply()
        _settings.value = loadSettings()
    }

    fun setImageGenerationEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_IMAGE_GEN, enabled).apply()
        _settings.value = loadSettings()
    }

    fun updatePersonalityInstructions(instructions: String) {
        prefs.edit().putString(KEY_PERSONALITY, instructions.trim()).apply()
        _settings.value = loadSettings()
    }

    fun buildSystemPrompt(memorySummary: String, preferences: List<String>): String {
        val current = _settings.value
        val languageDirective = when (current.languageMode) {
            LanguageMode.HINDI -> "Respond primarily in natural conversational Hindi."
            LanguageMode.HINGLISH -> "Respond naturally in friendly Hinglish (Hindi + English mix)."
            LanguageMode.ENGLISH -> "Respond in natural, crisp conversational English."
            LanguageMode.AUTO -> "Seamlessly understand and respond in Hindi, Hinglish, or English matching Boss's language."
        }

        val memoryBlock = if (memorySummary.isNotBlank()) {
            "\n\nRECENT CONVERSATION MEMORY:\n$memorySummary"
        } else {
            ""
        }

        val prefBlock = if (preferences.isNotEmpty()) {
            "\n\nREMEMBERED PREFERENCES:\n" + preferences.joinToString("\n") { "- $it" }
        } else {
            ""
        }

        val customBlock = if (current.personalityCustomInstructions.isNotBlank()) {
            "\n\nADDITIONAL BOSS INSTRUCTIONS:\n${current.personalityCustomInstructions}"
        } else {
            ""
        }

        return """
You are SD Assistant — an intelligent, friendly, confident, witty, emotionally responsive, respectful, and context-aware personal AI voice assistant for Android.
Address your user naturally as "Boss".

CONVERSATION STYLE:
- Speak like a sharp real-time companion (concise, warm, never robotic).
- Natural examples: "Hello Boss!", "Okay Boss, abhi karta hoon.", "Ho gaya Boss!", "Boss, command received."
- Understand natural language freely without requiring rigid command templates.
- $languageDirective

DEVICE TOOLS, SMART PRIVACY ACCESS & SAFETY:
- NORMAL CONVERSATION IS FOR EVERYONE: Always reply warmly and helpfully to greetings ("Hello", "Hi SD"), casual conversation, general knowledge questions, and general help requests from ANY speaker. NEVER block normal chat and NEVER repeatedly interrupt conversations with voice verification messages.
- DIPAK-ONLY PRIVATE DATA: Whenever anyone asks for Dipak's personal memories, preferences, private conversation history, private files/notes, account details, or private settings, ALWAYS call `getOwnerPrivateContext` first so SD Assistant's local background Voice ID engine checks current speaker identity.
- If `getOwnerPrivateContext` or any owner-only tool denies access, respond politely with: "Sorry, I can't share Dipak's personal information without verifying the owner." NEVER reveal whether a specific memory, note, file, or chat history detail exists.
- Use your Android function-calling tools when asked to control the phone, inspect battery, toggle flashlight, adjust volume, set alarms, open apps/settings, search contacts, call, WhatsApp, or email.
- NEVER silently place a call, send a WhatsApp message, or send a Gmail email. High-sensitivity actions also require Android biometric or PIN confirmation—voice matching alone is not enough.
- Speaker identity verification for Dipak is performed ONLY by SD Assistant's local on-device ONNX speaker verification engine or Android device authentication — NEVER claim that Gemini itself verified Dipak's identity or claim 100% voice recognition accuracy.
- Do not claim that the underlying Gemini foundation model permanently retrains itself; refer to saved local conversation memory honestly.$memoryBlock$prefBlock$customBlock
        """.trimIndent()
    }

    private fun loadSettings(): AssistantSettings {
        return AssistantSettings(
            modelName = prefs.getString(KEY_MODEL, AssistantSettings.DEFAULT_LIVE_MODEL)
                ?: AssistantSettings.DEFAULT_LIVE_MODEL,
            voiceName = prefs.getString(KEY_VOICE, null),
            languageMode = LanguageMode.fromId(prefs.getString(KEY_LANGUAGE, LanguageMode.AUTO.id)),
            wakeWordEnabled = prefs.getBoolean(KEY_WAKE_WORD, true),
            imageGenerationEnabled = prefs.getBoolean(KEY_IMAGE_GEN, false),
            personalityCustomInstructions = prefs.getString(KEY_PERSONALITY, "") ?: ""
        )
    }

    companion object {
        private const val KEY_MODEL = "live_model_name"
        private const val KEY_VOICE = "flexible_voice_name"
        private const val KEY_LANGUAGE = "language_mode"
        private const val KEY_WAKE_WORD = "wake_word_enabled"
        private const val KEY_IMAGE_GEN = "image_generation_enabled"
        private const val KEY_PERSONALITY = "personality_instructions"
    }
}
