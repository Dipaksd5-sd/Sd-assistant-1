package com.sdassistant.data.workspace

import com.sdassistant.data.memory.GeneratedContentDao
import com.sdassistant.data.memory.GeneratedContentEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * Persistent Room repository for AI Workspace outputs (prompts, scripts, code, files, images).
 * Kept strictly separate from Long-Term User Memory.
 */
class GeneratedContentRepository(private val dao: GeneratedContentDao) {

    fun observeAll(): Flow<List<GeneratedContentEntity>> = dao.observeAll()

    suspend fun getAll(): List<GeneratedContentEntity> =
        withContext(Dispatchers.IO) { dao.getAll() }

    suspend fun getById(id: String): GeneratedContentEntity? =
        withContext(Dispatchers.IO) { dao.getById(id) }

    suspend fun getLatest(): GeneratedContentEntity? =
        withContext(Dispatchers.IO) { dao.getLatest() }

    suspend fun findMatching(query: String): GeneratedContentEntity? =
        withContext(Dispatchers.IO) {
            val cleaned = query.trim()
            if (cleaned.isEmpty()) dao.getLatest() else dao.findMatching(cleaned)
        }

    suspend fun save(item: GeneratedContentEntity) = withContext(Dispatchers.IO) {
        dao.upsert(item)
    }

    suspend fun deleteById(id: String): Boolean = withContext(Dispatchers.IO) {
        dao.deleteById(id) > 0
    }
}
