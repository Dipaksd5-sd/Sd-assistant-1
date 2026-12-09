package com.sdassistant.data.memory

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

// 1. Tier A: Conversation History (preserved from v1)
@Entity(tableName = "conversation_turns")
data class ConversationTurnEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String,
    val role: String, // "user" | "assistant" | "tool"
    val content: String,
    val timestampMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "memory_summaries")
data class MemorySummaryEntity(
    @PrimaryKey val id: Int = 1,
    val summaryText: String,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "user_preferences")
data class UserPreferenceEntity(
    @PrimaryKey val keyName: String,
    val valueText: String,
    val updatedAtMs: Long = System.currentTimeMillis()
)

// 2. Tier B: Smart Long-Term Memory (added safely in v2 migration)
@Entity(
    tableName = "long_term_memories",
    indices = [Index(value = ["memoryKey"], unique = true)]
)
data class LongTermMemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val memoryKey: String,
    val category: String, // preference | identity | project | configuration | workflow | instruction | goal | decision
    val fact: String,
    val explicitInstruction: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

// 3. Tier C: Temporary Context (auto-expiring, never promoted to permanent memory)
@Entity(tableName = "temporary_context")
data class TemporaryContextEntity(
    @PrimaryKey val contextKey: String,
    val valueText: String,
    val expiresAtMs: Long,
    val updatedAtMs: Long = System.currentTimeMillis()
)

// 4. Separate AI Workspace Generated Content storage (isolated from user long-term memory)
@Entity(tableName = "generated_contents")
data class GeneratedContentEntity(
    @PrimaryKey val id: String,
    val title: String,
    val content: String,
    val fileType: String, // prompt | script | html | css | js | python | kotlin | txt | markdown | pdf | json | image
    val mimeType: String,
    val description: String,
    val filePath: String?, // absolute path inside app-private filesDir/ai_workspace
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Dao
interface MemoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTurn(turn: ConversationTurnEntity)

    @Query("SELECT * FROM conversation_turns ORDER BY timestampMs DESC LIMIT :limit")
    suspend fun getRecentTurns(limit: Int): List<ConversationTurnEntity>

    @Query("SELECT * FROM conversation_turns ORDER BY timestampMs DESC LIMIT :limit")
    fun observeRecentTurns(limit: Int): Flow<List<ConversationTurnEntity>>

    @Query("DELETE FROM conversation_turns WHERE id = :id")
    suspend fun deleteTurnById(id: Long)

    @Query("DELETE FROM conversation_turns")
    suspend fun clearAllTurns()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSummary(summary: MemorySummaryEntity)

    @Query("SELECT * FROM memory_summaries WHERE id = 1")
    suspend fun getSummary(): MemorySummaryEntity?

    @Query("SELECT * FROM memory_summaries WHERE id = 1")
    fun observeSummary(): Flow<MemorySummaryEntity?>

    @Query("DELETE FROM memory_summaries")
    suspend fun clearSummary()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPreference(pref: UserPreferenceEntity)

    @Query("SELECT * FROM user_preferences ORDER BY updatedAtMs DESC")
    suspend fun getPreferences(): List<UserPreferenceEntity>

    @Query("SELECT * FROM user_preferences ORDER BY updatedAtMs DESC")
    fun observePreferences(): Flow<List<UserPreferenceEntity>>

    @Query("DELETE FROM user_preferences WHERE keyName = :keyName")
    suspend fun deletePreference(keyName: String)

    @Query("DELETE FROM user_preferences")
    suspend fun clearPreferences()
}

@Dao
interface SmartMemoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLongTerm(item: LongTermMemoryEntity): Long

    @Query("SELECT * FROM long_term_memories WHERE memoryKey = :memoryKey LIMIT 1")
    suspend fun findByKey(memoryKey: String): LongTermMemoryEntity?

    @Query("SELECT * FROM long_term_memories ORDER BY explicitInstruction DESC, updatedAtMs DESC")
    suspend fun getAllLongTerm(): List<LongTermMemoryEntity>

    @Query("SELECT * FROM long_term_memories ORDER BY explicitInstruction DESC, updatedAtMs DESC")
    fun observeLongTerm(): Flow<List<LongTermMemoryEntity>>

    @Query("DELETE FROM long_term_memories WHERE id = :id")
    suspend fun deleteLongTermById(id: Long): Int

    @Query("DELETE FROM long_term_memories WHERE memoryKey = :memoryKey")
    suspend fun deleteLongTermByKey(memoryKey: String): Int

    @Query("DELETE FROM long_term_memories")
    suspend fun clearLongTerm()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTempContext(item: TemporaryContextEntity)

    @Query("SELECT * FROM temporary_context WHERE expiresAtMs > :nowMs ORDER BY updatedAtMs DESC")
    suspend fun getActiveTempContext(nowMs: Long): List<TemporaryContextEntity>

    @Query("SELECT * FROM temporary_context WHERE expiresAtMs > :nowMs ORDER BY updatedAtMs DESC")
    fun observeActiveTempContext(nowMs: Long): Flow<List<TemporaryContextEntity>>

    @Query("DELETE FROM temporary_context WHERE expiresAtMs <= :nowMs")
    suspend fun purgeExpiredTempContext(nowMs: Long): Int

    @Query("DELETE FROM temporary_context")
    suspend fun clearTempContext()
}

@Dao
interface GeneratedContentDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: GeneratedContentEntity)

    @Query("SELECT * FROM generated_contents ORDER BY updatedAtMs DESC")
    fun observeAll(): Flow<List<GeneratedContentEntity>>

    @Query("SELECT * FROM generated_contents ORDER BY updatedAtMs DESC")
    suspend fun getAll(): List<GeneratedContentEntity>

    @Query("SELECT * FROM generated_contents WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): GeneratedContentEntity?

    @Query("SELECT * FROM generated_contents ORDER BY updatedAtMs DESC LIMIT 1")
    suspend fun getLatest(): GeneratedContentEntity?

    @Query(
        "SELECT * FROM generated_contents WHERE LOWER(title) LIKE '%' || LOWER(:query) || '%' OR LOWER(fileType) LIKE '%' || LOWER(:query) || '%' OR LOWER(description) LIKE '%' || LOWER(:query) || '%' ORDER BY updatedAtMs DESC LIMIT 1"
    )
    suspend fun findMatching(query: String): GeneratedContentEntity?

    @Query("DELETE FROM generated_contents WHERE id = :id")
    suspend fun deleteById(id: String): Int
}

@Database(
    entities = [
        ConversationTurnEntity::class,
        MemorySummaryEntity::class,
        UserPreferenceEntity::class,
        LongTermMemoryEntity::class,
        TemporaryContextEntity::class,
        GeneratedContentEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class MemoryDatabase : RoomDatabase() {
    abstract fun memoryDao(): MemoryDao
    abstract fun smartMemoryDao(): SmartMemoryDao
    abstract fun generatedContentDao(): GeneratedContentDao

    companion object {
        /**
         * Safe non-destructive migration from v1 to v2.
         * Preserves all existing conversation_turns, memory_summaries, and user_preferences rows.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `long_term_memories` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `memoryKey` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `fact` TEXT NOT NULL,
                        `explicitInstruction` INTEGER NOT NULL DEFAULT 0,
                        `createdAtMs` INTEGER NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_long_term_memories_memoryKey` ON `long_term_memories` (`memoryKey`)"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `temporary_context` (
                        `contextKey` TEXT NOT NULL,
                        `valueText` TEXT NOT NULL,
                        `expiresAtMs` INTEGER NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`contextKey`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `generated_contents` (
                        `id` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `fileType` TEXT NOT NULL,
                        `mimeType` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `filePath` TEXT,
                        `createdAtMs` INTEGER NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        @Volatile
        private var instance: MemoryDatabase? = null

        fun getInstance(context: Context): MemoryDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    MemoryDatabase::class.java,
                    "sd_assistant_memory.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
