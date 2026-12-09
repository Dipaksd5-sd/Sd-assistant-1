package com.sdassistant.data.memory

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.util.UUID

data class RestoredMemoryContext(
    val summary: String,
    val preferences: List<String>,
    val recentTurnsText: String
)

/**
 * Persistent conversation memory manager backed by Room Database.
 * Stores turns, builds rolling context summaries, extracts user preferences,
 * and restores useful context across sessions without claiming model retraining.
 */
class ConversationMemoryManager(private val dao: MemoryDao) {

    private var activeSessionId: String = UUID.randomUUID().toString()

    fun startNewSessionId(): String {
        activeSessionId = UUID.randomUUID().toString()
        return activeSessionId
    }

    fun observeHistory(limit: Int = 50): Flow<List<ConversationTurnEntity>> =
        dao.observeRecentTurns(limit)

    fun observeSummary(): Flow<MemorySummaryEntity?> = dao.observeSummary()

    fun observePreferences(): Flow<List<UserPreferenceEntity>> = dao.observePreferences()

    suspend fun saveTurn(role: String, content: String) = withContext(Dispatchers.IO) {
        val cleaned = content.trim()
        if (cleaned.isEmpty()) return@withContext
        dao.insertTurn(
            ConversationTurnEntity(
                sessionId = activeSessionId,
                role = role,
                content = cleaned
            )
        )
        if (role == "user") {
            extractLocalPreferences(cleaned)
        }
    }

    suspend fun savePreference(keyName: String, valueText: String) = withContext(Dispatchers.IO) {
        if (keyName.isBlank() || valueText.isBlank()) return@withContext
        dao.upsertPreference(
            UserPreferenceEntity(keyName = keyName.trim(), valueText = valueText.trim())
        )
    }

    suspend fun saveSummary(summaryText: String) = withContext(Dispatchers.IO) {
        dao.upsertSummary(MemorySummaryEntity(id = 1, summaryText = summaryText.trim()))
    }

    suspend fun buildRollingSummaryFromHistory(): String = withContext(Dispatchers.IO) {
        val recent = dao.getRecentTurns(20).reversed()
        if (recent.isEmpty()) return@withContext ""
        val digest = recent.takeLast(8).joinToString(" | ") { turn ->
            val speaker = if (turn.role == "user") "Boss" else "SD"
            "$speaker: ${turn.content.take(120)}"
        }
        val summary = "Recent highlights — $digest"
        dao.upsertSummary(MemorySummaryEntity(id = 1, summaryText = summary))
        summary
    }

    suspend fun restoreContextForSession(): RestoredMemoryContext = withContext(Dispatchers.IO) {
        val summary = dao.getSummary()?.summaryText.orEmpty()
        val prefs = dao.getPreferences().map { "${it.keyName}: ${it.valueText}" }
        val recentTurns = dao.getRecentTurns(10).reversed().joinToString("\n") {
            val label = if (it.role == "user") "Boss" else "SD Assistant"
            "$label: ${it.content}"
        }
        val combinedSummary = buildString {
            if (summary.isNotBlank()) appendLine(summary)
            if (recentTurns.isNotBlank()) {
                appendLine("Latest turns:")
                append(recentTurns)
            }
        }.trim()
        RestoredMemoryContext(
            summary = combinedSummary,
            preferences = prefs,
            recentTurnsText = recentTurns
        )
    }

    suspend fun deleteTurn(id: Long) = withContext(Dispatchers.IO) {
        dao.deleteTurnById(id)
    }

    suspend fun clearAllMemory() = withContext(Dispatchers.IO) {
        dao.clearAllTurns()
        dao.clearSummary()
        dao.clearPreferences()
    }

    private suspend fun extractLocalPreferences(userText: String) {
        val lower = userText.lowercase()
        when {
            lower.contains("call me ") -> {
                val alias = userText.substringAfter("call me ", "").take(32).trim()
                if (alias.isNotBlank()) savePreference("preferred_name", alias)
            }
            lower.contains("speak in hindi") || lower.contains("hindi mein baat") -> {
                savePreference("preferred_language", "Hindi")
            }
            lower.contains("speak in hinglish") || lower.contains("hinglish") -> {
                savePreference("preferred_language", "Hinglish")
            }
            lower.contains("speak in english") -> {
                savePreference("preferred_language", "English")
            }
        }
    }
}
