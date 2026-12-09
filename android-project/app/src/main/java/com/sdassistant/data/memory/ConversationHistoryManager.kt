package com.sdassistant.data.memory

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Tier A: Dedicated Conversation History Manager.
 * Persists timestamped conversation turns separately from Long-Term Memory.
 */
class ConversationHistoryManager(private val memoryDao: MemoryDao) {

    private var activeSessionId: String = UUID.randomUUID().toString()

    fun startNewSession(): String {
        activeSessionId = UUID.randomUUID().toString()
        return activeSessionId
    }

    fun observeHistory(limit: Int = 100): Flow<List<ConversationTurnEntity>> =
        memoryDao.observeRecentTurns(limit)

    suspend fun recordTurn(role: String, content: String) = withContext(Dispatchers.IO) {
        val cleaned = content.trim()
        if (cleaned.isEmpty()) return@withContext
        memoryDao.insertTurn(
            ConversationTurnEntity(
                sessionId = activeSessionId,
                role = role,
                content = cleaned,
                timestampMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun getRecentTurns(limit: Int = 20): List<ConversationTurnEntity> =
        withContext(Dispatchers.IO) { memoryDao.getRecentTurns(limit).reversed() }

    suspend fun deleteTurn(id: Long) = withContext(Dispatchers.IO) {
        memoryDao.deleteTurnById(id)
    }

    suspend fun clearHistory() = withContext(Dispatchers.IO) {
        memoryDao.clearAllTurns()
    }
}
