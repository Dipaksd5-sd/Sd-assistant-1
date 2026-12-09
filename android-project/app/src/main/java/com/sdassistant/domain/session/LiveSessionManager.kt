package com.sdassistant.domain.session

import com.sdassistant.audio.AudioStreamManager
import com.sdassistant.core.permissions.PermissionManager
import com.sdassistant.core.security.KeystoreManager
import com.sdassistant.data.gemini.GeminiLiveEvent
import com.sdassistant.data.gemini.GeminiLiveRepository
import com.sdassistant.data.memory.ConversationMemoryManager
import com.sdassistant.data.settings.SettingsRepository
import com.sdassistant.tools.ToolExecutionEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class SessionState {
    IDLE,
    CONNECTING,
    ACTIVE,
    RECONNECTING,
    ERROR
}

/**
 * Coordinates the full real-time voice-to-voice lifecycle:
 * AudioStreamManager <-> GeminiLiveRepository <-> ToolExecutionEngine <-> ConversationMemoryManager.
 * Handles automatic exponential-backoff reconnection, model fallback, and clean teardown.
 */
class LiveSessionManager(
    private val geminiLiveRepository: GeminiLiveRepository,
    private val audioStreamManager: AudioStreamManager,
    private val toolExecutionEngine: ToolExecutionEngine,
    private val memoryManager: ConversationMemoryManager,
    private val settingsRepository: SettingsRepository,
    private val keystoreManager: KeystoreManager,
    private val permissionManager: PermissionManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _sessionState = MutableStateFlow(SessionState.IDLE)
    val sessionState: StateFlow<SessionState> = _sessionState.asStateFlow()

    private val _liveCaption = MutableStateFlow("Tap call to speak with SD Assistant")
    val liveCaption: StateFlow<String> = _liveCaption.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    val isMuted: StateFlow<Boolean> = audioStreamManager.isMuted
    val inputAmplitude: StateFlow<Float> = audioStreamManager.inputAmplitude
    val outputAmplitude: StateFlow<Float> = audioStreamManager.outputAmplitude

    private var eventCollectorJob: Job? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempts = 0
    private var userRequestedStop = false
    private var activeModelOverride: String? = null
    private val outputBuffer = StringBuilder()
    private val inputBuffer = StringBuilder()

    fun startSession() {
        if (!permissionManager.hasMicrophonePermission()) {
            _lastError.value = "RECORD_AUDIO permission is required."
            _sessionState.value = SessionState.ERROR
            return
        }
        val apiKey = keystoreManager.getApiKey()
        if (apiKey.isNullOrBlank()) {
            _lastError.value = "Gemini API key not set in Keystore. Configure it before starting."
            _sessionState.value = SessionState.ERROR
            return
        }

        userRequestedStop = false
        reconnectAttempts = 0
        activeModelOverride = null
        memoryManager.startNewSessionId()
        _lastError.value = null
        _sessionState.value = SessionState.CONNECTING
        _liveCaption.value = "Connecting to SD Assistant…"

        startEventCollector()
        connectInternal(apiKey)
    }

    fun stopSession() {
        userRequestedStop = true
        reconnectJob?.cancel()
        reconnectJob = null
        audioStreamManager.stop()
        geminiLiveRepository.disconnect()
        _sessionState.value = SessionState.IDLE
        _liveCaption.value = "Session ended"

        scope.launch {
            flushTranscriptsToMemory()
            memoryManager.buildRollingSummaryFromHistory()
        }
    }

    fun toggleMute(): Boolean = audioStreamManager.toggleMute()

    fun interruptAssistant() {
        audioStreamManager.interruptPlayback()
    }

    private fun connectInternal(apiKey: String) {
        scope.launch {
            val restored = memoryManager.restoreContextForSession()
            val settings = settingsRepository.settings.value
            val systemPrompt = settingsRepository.buildSystemPrompt(
                memorySummary = restored.summary,
                preferences = restored.preferences
            )
            val modelToUse = activeModelOverride ?: settings.modelName
            geminiLiveRepository.connect(
                apiKey = apiKey,
                modelName = modelToUse,
                systemInstruction = systemPrompt,
                voiceName = settings.voiceName
            )
        }
    }

    private fun startEventCollector() {
        if (eventCollectorJob?.isActive == true) return
        eventCollectorJob = scope.launch {
            geminiLiveRepository.events.collect { event ->
                when (event) {
                    is GeminiLiveEvent.SetupComplete -> {
                        reconnectAttempts = 0
                        val audioStarted = audioStreamManager.start(
                            onPcm16ChunkEncoded = { b64 ->
                                geminiLiveRepository.sendPcm16Audio(b64)
                            },
                            onUserSpeechInterrupted = {
                                _liveCaption.value = "Listening, Boss…"
                            }
                        )
                        if (audioStarted) {
                            _sessionState.value = SessionState.ACTIVE
                            _liveCaption.value = "Hello Boss! Listening…"
                        } else {
                            _lastError.value = audioStreamManager.lastError.value
                            _sessionState.value = SessionState.ERROR
                            geminiLiveRepository.disconnect()
                        }
                    }

                    is GeminiLiveEvent.AudioChunk -> {
                        audioStreamManager.enqueuePlaybackBase64(event.base64Pcm24k)
                    }

                    is GeminiLiveEvent.InputTranscript -> {
                        inputBuffer.append(event.text)
                    }

                    is GeminiLiveEvent.OutputTranscript -> {
                        outputBuffer.append(event.text)
                        _liveCaption.value = outputBuffer.toString().trim()
                    }

                    is GeminiLiveEvent.Interrupted -> {
                        audioStreamManager.interruptPlayback()
                        flushTranscriptsToMemory()
                    }

                    is GeminiLiveEvent.TurnComplete -> {
                        flushTranscriptsToMemory()
                    }

                    is GeminiLiveEvent.ToolCallRequested -> {
                        for (call in event.calls) {
                            launch {
                                val result = toolExecutionEngine.execute(
                                    callId = call.id,
                                    toolName = call.name,
                                    args = call.args
                                )
                                geminiLiveRepository.sendToolResponse(
                                    callId = call.id,
                                    name = call.name,
                                    success = result.success,
                                    message = result.message,
                                    data = result.data
                                )
                                memoryManager.saveTurn(
                                    role = "tool",
                                    content = "${call.name}: ${result.message}"
                                )
                            }
                        }
                    }

                    is GeminiLiveEvent.Error -> {
                        val fallback = settingsRepository.settings.value.fallbackModelName
                        if (event.shouldFallbackModel && activeModelOverride == null) {
                            activeModelOverride = fallback
                            _liveCaption.value = "Switching to $fallback…"
                            scheduleReconnect()
                        } else {
                            _lastError.value = event.message
                            scheduleReconnect()
                        }
                    }

                    is GeminiLiveEvent.Closed -> {
                        if (!userRequestedStop) {
                            scheduleReconnect()
                        }
                    }
                }
            }
        }
    }

    private fun scheduleReconnect() {
        if (userRequestedStop) return
        if (reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) {
            audioStreamManager.stop()
            _sessionState.value = SessionState.ERROR
            return
        }
        reconnectAttempts++
        _sessionState.value = SessionState.RECONNECTING
        val backoffMs = (1_000L shl (reconnectAttempts - 1)).coerceAtMost(8_000L)
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(backoffMs)
            val key = keystoreManager.getApiKey() ?: return@launch
            connectInternal(key)
        }
    }

    private suspend fun flushTranscriptsToMemory() {
        val userText = inputBuffer.toString().trim()
        val assistantText = outputBuffer.toString().trim()
        inputBuffer.clear()
        outputBuffer.clear()
        if (userText.isNotEmpty()) memoryManager.saveTurn("user", userText)
        if (assistantText.isNotEmpty()) memoryManager.saveTurn("assistant", assistantText)
    }

    companion object {
        private const val MAX_RECONNECT_ATTEMPTS = 4
    }
}
