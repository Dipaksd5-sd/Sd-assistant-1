package com.sdassistant.di

import android.content.Context
import com.sdassistant.audio.AudioStreamManager
import com.sdassistant.core.permissions.PermissionManager
import com.sdassistant.core.security.KeystoreManager
import com.sdassistant.data.gemini.GeminiLiveRepository
import com.sdassistant.data.memory.ConversationHistoryManager
import com.sdassistant.data.memory.ConversationMemoryManager
import com.sdassistant.data.memory.MemoryDatabase
import com.sdassistant.data.memory.MemoryRepository
import com.sdassistant.data.settings.SettingsRepository
import com.sdassistant.data.workspace.GeneratedContentRepository
import com.sdassistant.domain.memory.SmartMemoryManager
import com.sdassistant.domain.privacy.PrivacyAccessController
import com.sdassistant.domain.session.LiveSessionManager
import com.sdassistant.domain.speaker.BackgroundVoiceVerificationEngine
import com.sdassistant.domain.speaker.SpeakerVerificationManager
import com.sdassistant.domain.workspace.AIWorkspaceManager
import com.sdassistant.speaker.AudioQualityAnalyzer
import com.sdassistant.speaker.DeviceFallbackAuthenticator
import com.sdassistant.speaker.EncryptedVoiceProfileStore
import com.sdassistant.speaker.EnrollmentAudioRecorder
import com.sdassistant.speaker.OnnxSpeakerEncoder
import com.sdassistant.speaker.ReplayProtectionAnalyzer
import com.sdassistant.tools.ToolExecutionEngine
import com.sdassistant.workspace.FileGenerationEngine
import com.sdassistant.workspace.FileSharingManager
import com.sdassistant.workspace.GeminiRestImageGenerationProvider

/**
 * Clean Architecture DI container preserving all existing components
 * and wiring SmartMemoryManager, AIWorkspaceManager, FileGenerationEngine,
 * ImageGenerationProvider, FileSharingManager, Dipak's on-device ONNX SpeakerVerificationManager,
 * BackgroundVoiceVerificationEngine, and central PrivacyAccessController.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val keystoreManager = KeystoreManager(appContext)
    val permissionManager = PermissionManager(appContext)
    val settingsRepository = SettingsRepository(appContext)
    val memoryDatabase = MemoryDatabase.getInstance(appContext)

    // Existing memory manager preserved + 3-tier Smart Memory architecture
    val conversationMemoryManager = ConversationMemoryManager(memoryDatabase.memoryDao())
    val conversationHistoryManager = ConversationHistoryManager(memoryDatabase.memoryDao())
    val memoryRepository = MemoryRepository(memoryDatabase.smartMemoryDao())
    val smartMemoryManager = SmartMemoryManager(memoryRepository, conversationHistoryManager)

    // AI Workspace, File Creation, Modular Image Provider, and Native Sharing
    val generatedContentRepository = GeneratedContentRepository(memoryDatabase.generatedContentDao())
    val fileGenerationEngine = FileGenerationEngine(appContext)
    val fileSharingManager = FileSharingManager(appContext)
    val imageGenerationProvider = GeminiRestImageGenerationProvider(
        apiKeyProvider = { keystoreManager.getApiKey() },
        enabledProvider = { settingsRepository.settings.value.imageGenerationEnabled }
    )
    val aiWorkspaceManager = AIWorkspaceManager(
        repository = generatedContentRepository,
        fileEngine = fileGenerationEngine,
        sharingManager = fileSharingManager,
        imageProvider = imageGenerationProvider
    )

    // Dipak On-Device Background Voice ID & Smart Privacy Access Controller
    val speakerEmbeddingEngine = OnnxSpeakerEncoder(appContext)
    val voiceProfileStore = EncryptedVoiceProfileStore(appContext)
    val enrollmentAudioRecorder = EnrollmentAudioRecorder()
    val deviceFallbackAuthenticator = DeviceFallbackAuthenticator()
    val replayProtectionAnalyzer = ReplayProtectionAnalyzer()
    val speakerVerificationManager = SpeakerVerificationManager(
        embeddingEngine = speakerEmbeddingEngine,
        profileStorage = voiceProfileStore,
        qualityAnalyzer = AudioQualityAnalyzer()
    )
    val privacyAccessController = PrivacyAccessController()
    val backgroundVoiceVerificationEngine = BackgroundVoiceVerificationEngine(
        speakerVerificationManager = speakerVerificationManager,
        privacyAccessController = privacyAccessController,
        replayProtectionAnalyzer = replayProtectionAnalyzer
    )

    val audioStreamManager = AudioStreamManager()
    val geminiLiveRepository = GeminiLiveRepository()
    val toolExecutionEngine = ToolExecutionEngine(appContext, permissionManager)

    val liveSessionManager = LiveSessionManager(
        geminiLiveRepository = geminiLiveRepository,
        audioStreamManager = audioStreamManager,
        toolExecutionEngine = toolExecutionEngine,
        memoryManager = conversationMemoryManager,
        smartMemoryManager = smartMemoryManager,
        aiWorkspaceManager = aiWorkspaceManager,
        speakerVerificationManager = speakerVerificationManager,
        privacyAccessController = privacyAccessController,
        backgroundVoiceVerificationEngine = backgroundVoiceVerificationEngine,
        settingsRepository = settingsRepository,
        keystoreManager = keystoreManager,
        permissionManager = permissionManager
    )
}
