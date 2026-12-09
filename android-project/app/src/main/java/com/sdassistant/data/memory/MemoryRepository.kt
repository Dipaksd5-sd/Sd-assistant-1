package com.sdassistant.data.memory

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * Repository backing Smart Long-Term Memory and auto-expiring Temporary Context.
 */
class MemoryRepository(private val smartDao: SmartMemoryDao) {

    fun observeLongTermMemories(): Flow<List<LongTermMemoryEntity>> =
        smartDao.observeLongTerm()

    fun observeActiveTemporaryContext(): Flow<List<TemporaryContextEntity>> =
        smartDao.observeActiveTempContext(System.currentTimeMillis())

    suspend fun getAllLongTermMemories(): List<LongTermMemoryEntity> =
        withContext(Dispatchers.IO) { smartDao.getAllLongTerm() }

    suspend fun upsertLongTermMemory(
        memoryKey: String,
        category: String,
        fact: String,
        explicitInstruction: Boolean
    ): LongTermMemoryEntity = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val existing = smartDao.findByKey(memoryKey)
        val entity = if (existing != null) {
            existing.copy(
                category = category,
                fact = fact,
                explicitInstruction = existing.explicitInstruction || explicitInstruction,
                updatedAtMs = now
            )
        } else {
            LongTermMemoryEntity(
                memoryKey = memoryKey,
                category = category,
                fact = fact,
                explicitInstruction = explicitInstruction,
                createdAtMs = now,
                updatedAtMs = now
            )
        }
        val rowId = smartDao.upsertLongTerm(entity)
        entity.copy(id = if (entity.id == 0L) rowId else entity.id)
    }

    suspend fun deleteLongTermById(id: Long): Boolean = withContext(Dispatchers.IO) {
        smartDao.deleteLongTermById(id) > 0
    }

    suspend fun deleteLongTermByKey(memoryKey: String): Boolean = withContext(Dispatchers.IO) {
        smartDao.deleteLongTermByKey(memoryKey) > 0
    }

    suspend fun clearAllLongTerm() = withContext(Dispatchers.IO) {
        smartDao.clearLongTerm()
    }

    suspend fun putTemporaryContext(
        contextKey: String,
        valueText: String,
        ttlMillis: Long = DEFAULT_TEMP_TTL_MS
    ) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        smartDao.purgeExpiredTempContext(now)
        smartDao.upsertTempContext(
            TemporaryContextEntity(
                contextKey = contextKey,
                valueText = valueText,
                expiresAtMs = now + ttlMillis,
                updatedAtMs = now
            )
        )
    }

    suspend fun getActiveTemporaryContext(): List<TemporaryContextEntity> =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            smartDao.purgeExpiredTempContext(now)
            smartDao.getActiveTempContext(now)
        }

    suspend fun purgeExpiredTemporaryContext(): Int = withContext(Dispatchers.IO) {
        smartDao.purgeExpiredTempContext(System.currentTimeMillis())
    }

    companion object {
        const val DEFAULT_TEMP_TTL_MS = 10 * 60 * 1000L // 10 minutes
    }
}
