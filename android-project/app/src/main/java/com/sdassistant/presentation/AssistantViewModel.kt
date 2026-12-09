package com.sdassistant.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.sdassistant.core.permissions.PermissionManager
import com.sdassistant.core.security.KeystoreManager
import com.sdassistant.data.memory.ConversationMemoryManager
import com.sdassistant.data.memory.GeneratedContentEntity
import com.sdassistant.data.memory.LongTermMemoryEntity
import com.sdassistant.data.settings.AssistantSettings
import com.sdassistant.data.settings.LanguageMode
import com.sdassistant.data.settings.SettingsRepository
import com.sdassistant.di.AppContainer
import com.sdassistant.domain.memory.SmartMemoryManager
import com.sdassistant.domain.privacy.PrivacyAccessController
import com.sdassistant.domain.privacy.PrivacyAccessState
import com.sdassistant.domain.session.LiveSessionManager
import com.sdassistant.domain.session.SessionState
import com.sdassistant.domain.speaker.EnrollmentDraftState
import com.sdassistant.domain.speaker.SpeakerVerificationManager
import com.sdassistant.domain.workspace.AIWorkspaceManager
import com.sdassistant.speaker.EnrolledVoiceProfile
import com.sdassistant.speaker.EnrollmentAudioRecorder
import com.sdassistant.speaker.SpeakerVerificationResult
import com.sdassistant.tools.PendingToolConfirmation
import com.sdassistant.tools.ToolExecutionEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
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
    val lastError: String? = null,
    val speakerVerification: SpeakerVerificationResult? = null,
    val privacyAccessState: PrivacyAccessState = PrivacyAccessState.VERIFICATION_UNAVAILABLE,
    val isVoiceProfileEnrolled: Boolean = false,
    val isEnrollmentMicRecording: Boolean = false
)

class AssistantViewModel(
    private val liveSessionManager: LiveSessionManager,
    private val toolExecutionEngine: ToolExecutionEngine,
    private val memoryManager: ConversationMemoryManager,
    private val smartMemoryManager: SmartMemoryManager,
    private val aiWorkspaceManager: AIWorkspaceManager,
    val speakerVerificationManager: SpeakerVerificationManager,
    val privacyAccessController: PrivacyAccessController,
    val enrollmentAudioRecorder: EnrollmentAudioRecorder,
    private val settingsRepository: SettingsRepository,
    private val keystoreManager: KeystoreManager,
    val permissionManager: PermissionManager
) : ViewModel() {

    private val elapsedSeconds = MutableStateFlow(0)
    private var timerJob: Job? = null

    val longTermMemories: Flow<List<LongTermMemoryEntity>> =
        smartMemoryManager.observeLongTermMemories()
    val workspaceItems: Flow<List<GeneratedContentEntity>> =
        aiWorkspaceManager.allItems
    val activeWorkspaceItem: StateFlow<GeneratedContentEntity?> =
        aiWorkspaceManager.activeItem

    // Dipak Voice Recognition & Speaker Verification flows
    val ownerVoiceProfile: StateFlow<EnrolledVoiceProfile?> =
        speakerVerificationManager.profile
    val enrollmentDraft: StateFlow<EnrollmentDraftState> =
        speakerVerificationManager.enrollmentDraft
    val speakerVerification: StateFlow<SpeakerVerificationResult> =
        speakerVerificationManager.lastVerification
    val isEnrollmentMicRecording: StateFlow<Boolean> =
        enrollmentAudioRecorder.isRecording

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
            lastError = extra.err,
            speakerVerification = speakerVerificationManager.lastVerification.value,
            privacyAccessState = privacyAccessController.accessState.value,
            isVoiceProfileEnrolled = speakerVerificationManager.isOwnerEnrolled(),
            isEnrollmentMicRecording = enrollmentAudioRecorder.isRecording.value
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
    fun setImageGenerationEnabled(enabled: Boolean) = settingsRepository.setImageGenerationEnabled(enabled)
    fun saveApiKey(key: String) = keystoreManager.saveApiKey(key)

    // --- Dipak Voice Registration Management Actions ---
    fun startOwnerVoiceEnrollment(saveRawSamplesOptIn: Boolean = false) {
        speakerVerificationManager.startEnrollment(saveRawSamplesOptIn)
    }

    fun recordEnrollmentVoiceSample(onComplete: (String) -> Unit = {}) {
        if (!permissionManager.hasMicrophonePermission()) {
            onComplete("Microphone permission is required to record voice samples.")
            return
        }
        viewModelScope.launch {
            val pcm = enrollmentAudioRecorder.recordSample()
            if (pcm == null) {
                onComplete("Recording cancelled or microphone busy.")
                return@launch
            }
            val result = speakerVerificationManager.addEnrollmentSample(pcm)
            onComplete(result.message)
        }
    }

    fun finalizeOwnerVoiceEnrollment(onComplete: (Boolean, String) -> Unit = { _, _ -> }) {
        val res = speakerVerificationManager.finalizeEnrollment()
        res.fold(
            onSuccess = { cal ->
                onComplete(
                    true,
                    "Enrolled Dipak with ${cal.sampleCount} samples (threshold ${"%.2f".format(cal.activeThreshold)})."
                )
            },
            onFailure = { err ->
                onComplete(false, err.message ?: "Unable to finalize enrollment.")
            }
        )
    }

    fun addAdditionalOwnerVoiceSample(onComplete: (String) -> Unit = {}) {
        if (!permissionManager.hasMicrophonePermission()) {
            onComplete("Microphone permission is required.")
            return
        }
        viewModelScope.launch {
            val pcm = enrollmentAudioRecorder.recordSample()
            if (pcm == null) {
                onComplete("Recording cancelled or microphone busy.")
                return@launch
            }
            val res = speakerVerificationManager.addSampleToExistingProfile(pcm)
            onComplete(res.message)
        }
    }

    fun testRegisteredOwnerVoice(onComplete: (SpeakerVerificationResult) -> Unit = {}) {
        if (!permissionManager.hasMicrophonePermission()) return
        viewModelScope.launch {
            val pcm = enrollmentAudioRecorder.recordSample() ?: return@launch
            val res = speakerVerificationManager.testRegisteredVoice(pcm)
            onComplete(res)
        }
    }

    fun reEnrollOwnerVoice(saveRawSamplesOptIn: Boolean = false) {
        speakerVerificationManager.reEnrollOwner(saveRawSamplesOptIn)
    }

    fun deleteOwnerVoiceProfile(): Boolean {
        privacyAccessController.revokeDeviceBiometricOrPinConfirmation()
        privacyAccessController.markVerificationUnavailable()
        return speakerVerificationManager.deleteOwnerProfile()
    }

    fun setSpeakerVerificationThreshold(threshold: Float) {
        speakerVerificationManager.setConfiguredThreshold(threshold)
    }

    fun onDeviceFallbackAuthenticated() {
        speakerVerificationManager.grantTemporaryDeviceFallbackUnlock()
        privacyAccessController.recordDeviceBiometricOrPinConfirmation()
    }

    fun rememberFact(key: String, category: String, fact: String) {
        viewModelScope.launch { smartMemoryManager.rememberFact(key, category, fact, true) }
    }

    fun updateMemory(key: String, newFact: String) {
        viewModelScope.launch { smartMemoryManager.updateMemory(key, newFact) }
    }

    fun forgetMemoryById(id: Long) {
        viewModelScope.launch { smartMemoryManager.deleteMemoryById(id) }
    }

    fun clearConversationMemory() {
        viewModelScope.launch {
            memoryManager.clearAllMemory()
            smartMemoryManager.clearAllLongTermMemory()
        }
    }

    fun saveWorkspaceOutput(title: String, content: String, fileType: String) {
        viewModelScope.launch {
            aiWorkspaceManager.createAndSaveContent(title, content, fileType)
        }
    }

    fun editWorkspaceOutput(id: String, newTitle: String, newContent: String) {
        viewModelScope.launch {
            aiWorkspaceManager.updateItemContent(id, newTitle, newContent)
        }
    }

    fun deleteWorkspaceOutput(id: String) {
        viewModelScope.launch { aiWorkspaceManager.deleteItem(id) }
    }

    fun shareWorkspaceOutput(query: String = "") {
        viewModelScope.launch { aiWorkspaceManager.shareItem(query) }
    }

    override fun onCleared() {
        super.onCleared()
        enrollmentAudioRecorder.cancelRecording()
        speakerVerificationManager.releaseResources()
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
                smartMemoryManager = container.smartMemoryManager,
                aiWorkspaceManager = container.aiWorkspaceManager,
                speakerVerificationManager = container.speakerVerificationManager,
                privacyAccessController = container.privacyAccessController,
                enrollmentAudioRecorder = container.enrollmentAudioRecorder,
                settingsRepository = container.settingsRepository,
                keystoreManager = container.keystoreManager,
                permissionManager = container.permissionManager
            ) as T
        }
    }
}
