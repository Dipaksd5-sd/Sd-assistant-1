package com.sdassistant.di

import android.content.Context
import com.sdassistant.audio.AudioStreamManager
import com.sdassistant.core.permissions.PermissionManager
import com.sdassistant.core.security.KeystoreManager
import com.sdassistant.data.gemini.GeminiLiveRepository
import com.sdassistant.data.memory.ConversationMemoryManager
import com.sdassistant.data.memory.MemoryDatabase
import com.sdassistant.data.settings.SettingsRepository
import com.sdassistant.domain.session.LiveSessionManager
import com.sdassistant.tools.ToolExecutionEngine

/**
 * Lightweight, zero-reflection Dependency Injection container wiring all Clean Architecture modules.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val keystoreManager = KeystoreManager(appContext)
    val permissionManager = PermissionManager(appContext)
    val settingsRepository = SettingsRepository(appContext)
    val memoryDatabase = MemoryDatabase.getInstance(appContext)
    val conversationMemoryManager = ConversationMemoryManager(memoryDatabase.memoryDao())
    val audioStreamManager = AudioStreamManager()
    val geminiLiveRepository = GeminiLiveRepository()
    val toolExecutionEngine = ToolExecutionEngine(appContext, permissionManager)

    val liveSessionManager = LiveSessionManager(
        geminiLiveRepository = geminiLiveRepository,
        audioStreamManager = audioStreamManager,
        toolExecutionEngine = toolExecutionEngine,
        memoryManager = conversationMemoryManager,
        settingsRepository = settingsRepository,
        keystoreManager = keystoreManager,
        permissionManager = permissionManager
    )
}
