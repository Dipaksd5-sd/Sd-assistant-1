package com.sdassistant.domain.memory

import com.sdassistant.data.memory.ConversationHistoryManager
import com.sdassistant.data.memory.LongTermMemoryEntity
import com.sdassistant.data.memory.MemoryRepository
import com.sdassistant.data.memory.TemporaryContextEntity
import kotlinx.coroutines.flow.Flow

data class MemoryOperationResult(
    val success: Boolean,
    val message: String,
    val affectedCount: Int = 0
)

/**
 * 3-Tier SmartMemoryManager:
 * A. Conversation History (via ConversationHistoryManager)
 * B. Long-Term Memory (durable user facts — deduplicated, updatable, explicit priority)
 * C. Temporary Context (short-lived auto-expiring readings — NEVER saved permanently)
 */
class SmartMemoryManager(
    private val memoryRepository: MemoryRepository,
    private val historyManager: ConversationHistoryManager
) {
    fun observeLongTermMemories(): Flow<List<LongTermMemoryEntity>> =
        memoryRepository.observeLongTermMemories()

    fun observeActiveTemporaryContext(): Flow<List<TemporaryContextEntity>> =
        memoryRepository.observeActiveTemporaryContext()

    /**
     * Deterministic filter rejecting transient info (battery %, time, weather,
     * temporary device states, arithmetic calculations, one-time questions).
     */
    fun isTemporaryInformation(text: String): Boolean {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return true
        return TEMPORARY_REGEXES.any { it.containsMatchIn(cleaned) }
    }

    fun normalizeKey(raw: String): String {
        return raw.lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(48)
    }

    suspend fun rememberFact(
        rawKey: String,
        category: String,
        fact: String,
        explicitInstruction: Boolean = true
    ): MemoryOperationResult {
        val cleanedFact = fact.trim()
        if (cleanedFact.isEmpty()) {
            return MemoryOperationResult(false, "Nothing to remember.")
        }
        if (isTemporaryInformation(cleanedFact)) {
            memoryRepository.putTemporaryContext(
                contextKey = normalizeKey(rawKey).ifEmpty { "temp_reading" },
                valueText = cleanedFact
            )
            return MemoryOperationResult(
                success = false,
                message = "Kept only in temporary context (temporary device/time status is not saved to permanent memory)."
            )
        }

        val normalizedKey = normalizeKey(rawKey.ifBlank { cleanedFact.take(32) })
        val validCat = if (category.lowercase() in VALID_CATEGORIES) {
            category.lowercase()
        } else {
            "preference"
        }

        // Prevent semantic duplicate by checking identical fact text across existing memories
        val existingAll = memoryRepository.getAllLongTermMemories()
        val exactDup = existingAll.firstOrNull {
            it.fact.equals(cleanedFact, ignoreCase = true)
        }
        if (exactDup != null) {
            return MemoryOperationResult(
                success = true,
                message = "Already remembered under '${exactDup.memoryKey}': ${exactDup.fact}",
                affectedCount = 0
            )
        }

        val saved = memoryRepository.upsertLongTermMemory(
            memoryKey = normalizedKey,
            category = validCat,
            fact = cleanedFact,
            explicitInstruction = explicitInstruction
        )
        return MemoryOperationResult(
            success = true,
            message = "Saved to long-term memory [${saved.category}/${saved.memoryKey}]: ${saved.fact}",
            affectedCount = 1
        )
    }

    suspend fun updateMemory(keyOrQuery: String, newFact: String): MemoryOperationResult {
        val cleaned = newFact.trim()
        if (cleaned.isEmpty() || isTemporaryInformation(cleaned)) {
            return MemoryOperationResult(
                false,
                "Cannot update permanent memory with empty or temporary information."
            )
        }
        val queryNorm = normalizeKey(keyOrQuery)
        val existing = memoryRepository.getAllLongTermMemories().firstOrNull { mem ->
            mem.memoryKey == queryNorm ||
                mem.memoryKey.contains(queryNorm, ignoreCase = true) ||
                mem.fact.contains(keyOrQuery.trim(), ignoreCase = true)
        }
        val targetKey = existing?.memoryKey ?: queryNorm
        val targetCat = existing?.category ?: "preference"
        val updated = memoryRepository.upsertLongTermMemory(
            memoryKey = targetKey,
            category = targetCat,
            fact = cleaned,
            explicitInstruction = true
        )
        return MemoryOperationResult(
            success = true,
            message = "Updated memory [${updated.memoryKey}] to: ${updated.fact}",
            affectedCount = 1
        )
    }

    /**
     * Deletes matching stored memory. Never claims success unless underlying row was actually removed.
     */
    suspend fun forgetFact(query: String): MemoryOperationResult {
        val q = query.trim()
        if (q.isEmpty()) return MemoryOperationResult(false, "Please specify what to forget.")
        val qKey = normalizeKey(q)
        val matches = memoryRepository.getAllLongTermMemories().filter { mem ->
            mem.memoryKey == qKey ||
                mem.memoryKey.contains(qKey, ignoreCase = true) ||
                mem.fact.contains(q, ignoreCase = true) ||
                mem.category.equals(q, ignoreCase = true)
        }
        if (matches.isEmpty()) {
            return MemoryOperationResult(false, "No saved long-term memory matched '$q'.")
        }
        var deletedCount = 0
        for (item in matches) {
            if (memoryRepository.deleteLongTermById(item.id)) {
                deletedCount++
            }
        }
        return if (deletedCount > 0) {
            MemoryOperationResult(
                success = true,
                message = "Deleted $deletedCount matching memory entry(s) for '$q'.",
                affectedCount = deletedCount
            )
        } else {
            MemoryOperationResult(false, "Failed to delete stored memory for '$q'.")
        }
    }

    suspend fun deleteMemoryById(id: Long): Boolean = memoryRepository.deleteLongTermById(id)

    suspend fun clearAllLongTermMemory() {
        memoryRepository.clearAllLongTerm()
    }

    suspend fun recordTemporaryReading(key: String, value: String) {
        memoryRepository.putTemporaryContext(normalizeKey(key), value)
    }

    suspend fun inspectTurnAndExtractDurableFacts(userText: String) {
        val text = userText.trim()
        if (text.isEmpty() || isTemporaryInformation(text)) return
        val lower = text.lowercase()
        when {
            lower.contains("my name is ") -> {
                val name = text.substringAfter("my name is ", "").take(40).trim()
                if (name.isNotBlank()) rememberFact("user_name", "identity", "Boss's name is $name", false)
            }
            lower.contains("mera naam ") -> {
                val name = text.substringAfter("mera naam ", "").substringBefore(" hai").take(40).trim()
                if (name.isNotBlank()) rememberFact("user_name", "identity", "Boss's name is $name", false)
            }
            lower.contains("i am building ") || lower.contains("working on ") -> {
                rememberFact("active_project", "project", text.take(140), false)
            }
            lower.contains("always ") && text.length > 15 -> {
                rememberFact("standing_instruction", "instruction", text.take(140), true)
            }
        }
    }

    suspend fun buildPromptMemoryBlock(): String {
        val longTerm = memoryRepository.getAllLongTermMemories()
        val tempActive = memoryRepository.getActiveTemporaryContext()
        val recentTurns = historyManager.getRecentTurns(8)
        return buildString {
            if (longTerm.isNotEmpty()) {
                appendLine("SMART LONG-TERM MEMORY:")
                longTerm.forEach { appendLine("- [${it.category}/${it.memoryKey}]: ${it.fact}") }
            }
            if (tempActive.isNotEmpty()) {
                appendLine("TEMPORARY CONTEXT (EXPIRES AUTOMATICALLY — DO NOT STORE PERMANENTLY):")
                tempActive.forEach { appendLine("- ${it.contextKey}: ${it.valueText}") }
            }
            if (recentTurns.isNotEmpty()) {
                appendLine("RECENT CONVERSATION HISTORY:")
                recentTurns.forEach {
                    val label = if (it.role == "user") "Boss" else "SD"
                    appendLine("$label: ${it.content}")
                }
            }
        }.trim()
    }

    companion object {
        private val VALID_CATEGORIES = setOf(
            "preference",
            "identity",
            "project",
            "configuration",
            "workflow",
            "instruction",
            "goal",
            "decision"
        )

        private val TEMPORARY_REGEXES = listOf(
            Regex("\\bbattery\\b.*\\b(\\d+%|percent|charging|level|low|full)\\b", RegexOption.IGNORE_CASE),
            Regex("\\b(\\d+%)\\s*(battery|charge|charging)\\b", RegexOption.IGNORE_CASE),
            Regex("\\bcurrent\\s+(time|date|temperature|weather|battery|volume|status)\\b", RegexOption.IGNORE_CASE),
            Regex("\\bwhat\\s+time\\s+is\\s+it\\b", RegexOption.IGNORE_CASE),
            Regex("\\bkitne\\s+baje\\b", RegexOption.IGNORE_CASE),
            Regex("\\bflashlight\\s+(is\\s+)?(on|off)\\b", RegexOption.IGNORE_CASE),
            Regex("\\bvolume\\s+(is\\s+|set\\s+to\\s+)?\\d+", RegexOption.IGNORE_CASE),
            Regex("\\balarm\\s+set\\s+for\\b", RegexOption.IGNORE_CASE),
            Regex("\\b\\d+\\s*[+\\-*/x]\\s*\\d+\\s*=", RegexOption.IGNORE_CASE),
            Regex("\\bweather\\s+(today|right\\s+now|currently)\\b", RegexOption.IGNORE_CASE)
        )
    }
}
