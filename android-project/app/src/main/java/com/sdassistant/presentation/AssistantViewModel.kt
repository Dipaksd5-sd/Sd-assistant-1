package com.sdassistant.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.sdassistant.core.permissions.PermissionManager
import com.sdassistant.core.security.KeystoreManager
import com.sdassistant.data.memory.ConversationMemoryManager
import com.sdassistant.data.settings.AssistantSettings
import com.sdassistant.data.settings.LanguageMode
import com.sdassistant.data.settings.SettingsRepository
import com.sdassistant.di.AppContainer
import com.sdassistant.domain.session.LiveSessionManager
import com.sdassistant.domain.session.SessionState
import com.sdassistant.tools.PendingToolConfirmation
import com.sdassistant.tools.ToolExecutionEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class AssistantUiState(
    val sessionState: SessionState = SessionState.IDLE,
    val isMuted: Boolean = false,
    val elapsedSeconds: Int = 0,
    val liveCaption: String = "Tap call to speak with SD Assistant",
    val orbAmplitude: Float = 0f,
    val pendingConfirmation: PendingToolConfirmation? = null,
    val settings: AssistantSettings = AssistantSettings(),
    val lastError: String? = null
)

class AssistantViewModel(
    private val liveSessionManager: LiveSessionManager,
    private val toolExecutionEngine: ToolExecutionEngine,
    private val memoryManager: ConversationMemoryManager,
    private val settingsRepository: SettingsRepository,
    private val keystoreManager: KeystoreManager,
    val permissionManager: PermissionManager
) : ViewModel() {

    private val elapsedSeconds = MutableStateFlow(0)
    private var timerJob: Job? = null

    val uiState: StateFlow<AssistantUiState> = combine(
        liveSessionManager.sessionState,
        liveSessionManager.isMuted,
        elapsedSeconds,
        liveSessionManager.liveCaption,
        combine(
            liveSessionManager.inputAmplitude,
            liveSessionManager.outputAmplitude,
            toolExecutionEngine.pendingConfirmation,
            settingsRepository.settings,
            liveSessionManager.lastError
        ) { inAmp, outAmp, confirm, settings, err ->
            ExtraState(maxOf(inAmp, outAmp), confirm, settings, err)
        }
    ) { state, muted, secs, caption, extra ->
        AssistantUiState(
            sessionState = state,
            isMuted = muted,
            elapsedSeconds = secs,
            liveCaption = caption,
            orbAmplitude = extra.amp,
            pendingConfirmation = extra.confirm,
            settings = extra.settings,
            lastError = extra.err
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AssistantUiState()
    )

    init {
        viewModelScope.launch {
            liveSessionManager.sessionState.collect { state ->
                if (state == SessionState.ACTIVE) {
                    startTimer()
                } else if (state == SessionState.IDLE || state == SessionState.ERROR) {
                    stopTimer()
                }
            }
        }
    }

    fun toggleCallSession() {
        val current = liveSessionManager.sessionState.value
        if (current == SessionState.ACTIVE || current == SessionState.CONNECTING || current == SessionState.RECONNECTING) {
            liveSessionManager.stopSession()
        } else {
            liveSessionManager.startSession()
        }
    }

    fun toggleMute() {
        liveSessionManager.toggleMute()
    }

    fun confirmSensitiveTool(approved: Boolean) {
        toolExecutionEngine.resolveConfirmation(approved)
    }

    fun setVoiceName(voiceName: String?) = settingsRepository.updateVoiceName(voiceName)
    fun setLanguageMode(mode: LanguageMode) = settingsRepository.updateLanguageMode(mode)
    fun setWakeWordEnabled(enabled: Boolean) = settingsRepository.setWakeWordEnabled(enabled)
    fun saveApiKey(key: String) = keystoreManager.saveApiKey(key)

    fun clearConversationMemory() {
        viewModelScope.launch { memoryManager.clearAllMemory() }
    }

    private fun startTimer() {
        if (timerJob?.isActive == true) return
        elapsedSeconds.value = 0
        timerJob = viewModelScope.launch {
            while (isActive) {
                delay(1_000)
                elapsedSeconds.value += 1
            }
        }
    }

    private fun stopTimer() {
        timerJob?.cancel()
        timerJob = null
        elapsedSeconds.value = 0
    }

    private data class ExtraState(
        val amp: Float,
        val confirm: PendingToolConfirmation?,
        val settings: AssistantSettings,
        val err: String?
    )

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return AssistantViewModel(
                liveSessionManager = container.liveSessionManager,
                toolExecutionEngine = container.toolExecutionEngine,
                memoryManager = container.conversationMemoryManager,
                settingsRepository = container.settingsRepository,
                keystoreManager = container.keystoreManager,
                permissionManager = container.permissionManager
            ) as T
        }
    }
}
