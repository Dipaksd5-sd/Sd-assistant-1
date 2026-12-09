package com.sdassistant

import com.sdassistant.data.memory.ConversationHistoryManager
import com.sdassistant.data.memory.ConversationTurnEntity
import com.sdassistant.data.memory.LongTermMemoryEntity
import com.sdassistant.data.memory.MemoryDao
import com.sdassistant.data.memory.MemoryRepository
import com.sdassistant.data.memory.MemorySummaryEntity
import com.sdassistant.data.memory.SmartMemoryDao
import com.sdassistant.data.memory.TemporaryContextEntity
import com.sdassistant.data.memory.UserPreferenceEntity
import com.sdassistant.domain.memory.SmartMemoryManager
import com.sdassistant.workspace.UnconfiguredImageGenerationProvider
import com.sdassistant.workspace.WorkspaceFileType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests verifying:
 * - Temporary information filtering (battery %, time, weather, calculations)
 * - Durable memory extraction, deduplication, updating, and actual deletion
 * - Honest unconfigured ImageGenerationProvider behavior (never fakes images)
 * - WorkspaceFileType mapping
 */
class SmartMemoryAndWorkspaceTest {

    private class FakeSmartDao : SmartMemoryDao {
        val longTerm = mutableListOf<LongTermMemoryEntity>()
        val temp = mutableMapOf<String, TemporaryContextEntity>()
        private var nextId = 1L

        override suspend fun upsertLongTerm(item: LongTermMemoryEntity): Long {
            val idx = longTerm.indexOfFirst { it.memoryKey == item.memoryKey }
            return if (idx >= 0) {
                val existing = longTerm[idx]
                longTerm[idx] = item.copy(id = existing.id)
                existing.id
            } else {
                val id = nextId++
                longTerm.add(item.copy(id = id))
                id
            }
        }

        override suspend fun findByKey(memoryKey: String) =
            longTerm.firstOrNull { it.memoryKey == memoryKey }

        override suspend fun getAllLongTerm() = longTerm.toList()
        override fun observeLongTerm(): Flow<List<LongTermMemoryEntity>> = flowOf(longTerm.toList())
        override suspend fun deleteLongTermById(id: Long): Int =
            if (longTerm.removeAll { it.id == id }) 1 else 0

        override suspend fun deleteLongTermByKey(memoryKey: String): Int =
            if (longTerm.removeAll { it.memoryKey == memoryKey }) 1 else 0

        override suspend fun clearLongTerm() = longTerm.clear()

        override suspend fun upsertTempContext(item: TemporaryContextEntity) {
            temp[item.contextKey] = item
        }

        override suspend fun getActiveTempContext(nowMs: Long) =
            temp.values.filter { it.expiresAtMs > nowMs }

        override fun observeActiveTempContext(nowMs: Long): Flow<List<TemporaryContextEntity>> =
            flowOf(temp.values.filter { it.expiresAtMs > nowMs })

        override suspend fun purgeExpiredTempContext(nowMs: Long): Int {
            val expired = temp.values.filter { it.expiresAtMs <= nowMs }.map { it.contextKey }
            expired.forEach { temp.remove(it) }
            return expired.size
        }

        override suspend fun clearTempContext() = temp.clear()
    }

    private class NoOpMemoryDao : MemoryDao {
        override suspend fun insertTurn(turn: ConversationTurnEntity) = Unit
        override suspend fun getRecentTurns(limit: Int) = emptyList<ConversationTurnEntity>()
        override fun observeRecentTurns(limit: Int) = flowOf(emptyList<ConversationTurnEntity>())
        override suspend fun deleteTurnById(id: Long) = Unit
        override suspend fun clearAllTurns() = Unit
        override suspend fun upsertSummary(summary: MemorySummaryEntity) = Unit
        override suspend fun getSummary(): MemorySummaryEntity? = null
        override fun observeSummary(): Flow<MemorySummaryEntity?> = flowOf(null)
        override suspend fun clearSummary() = Unit
        override suspend fun upsertPreference(pref: UserPreferenceEntity) = Unit
        override suspend fun getPreferences() = emptyList<UserPreferenceEntity>()
        override fun observePreferences() = flowOf(emptyList<UserPreferenceEntity>())
        override suspend fun deletePreference(keyName: String) = Unit
        override suspend fun clearPreferences() = Unit
    }

    @Test
    fun temporaryBatteryInfoIsNeverSavedPermanently() = runTest {
        val dao = FakeSmartDao()
        val manager = SmartMemoryManager(MemoryRepository(dao), ConversationHistoryManager(NoOpMemoryDao()))

        val res = manager.rememberFact("battery", "status", "Current battery percentage is 84% charging")
        assertFalse(res.success)
        assertTrue(dao.longTerm.isEmpty())
        assertTrue(dao.temp.isNotEmpty())
    }

    @Test
    fun durableMemoryPreventsDuplicatesSupportsUpdateAndDeletesReally() = runTest {
        val dao = FakeSmartDao()
        val manager = SmartMemoryManager(MemoryRepository(dao), ConversationHistoryManager(NoOpMemoryDao()))

        val first = manager.rememberFact("active_project", "project", "Building SD Assistant Android app")
        assertTrue(first.success)
        assertEquals(1, dao.longTerm.size)

        // Duplicate prevention
        val dup = manager.rememberFact("another_key", "project", "Building SD Assistant Android app")
        assertEquals(1, dao.longTerm.size)
        assertEquals(0, dup.affectedCount)

        // Update outdated memory
        val updated = manager.updateMemory("active_project", "Building SD Assistant v2 with AI Workspace")
        assertTrue(updated.success)
        assertEquals(1, dao.longTerm.size)
        assertEquals("Building SD Assistant v2 with AI Workspace", dao.longTerm.first().fact)

        // Forget actually deletes stored row
        val forgotten = manager.forgetFact("active_project")
        assertTrue(forgotten.success)
        assertTrue(dao.longTerm.isEmpty())

        // Forgetting non-existent memory honestly returns false
        val missing = manager.forgetFact("active_project")
        assertFalse(missing.success)
    }

    @Test
    fun unconfiguredImageProviderNeverFakesImage() = runTest {
        val provider = UnconfiguredImageGenerationProvider()
        assertFalse(provider.isConfigured())
        val response = provider.generateImage("A futuristic blue orb logo")
        assertFalse(response.configured)
        assertNull(response.imageBytes)
    }

    @Test
    fun workspaceFileTypesResolveCorrectExtensions() {
        assertEquals("html", WorkspaceFileType.fromRaw("html").extension)
        assertEquals("py", WorkspaceFileType.fromRaw("python").extension)
        assertEquals("kt", WorkspaceFileType.fromRaw("kotlin").extension)
        assertEquals("pdf", WorkspaceFileType.fromRaw("pdf").extension)
        assertEquals("md", WorkspaceFileType.fromRaw("markdown").extension)
    }
}
