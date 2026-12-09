package com.sdassistant.data.memory

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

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

@Database(
    entities = [
        ConversationTurnEntity::class,
        MemorySummaryEntity::class,
        UserPreferenceEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class MemoryDatabase : RoomDatabase() {
    abstract fun memoryDao(): MemoryDao

    companion object {
        @Volatile
        private var instance: MemoryDatabase? = null

        fun getInstance(context: Context): MemoryDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    MemoryDatabase::class.java,
                    "sd_assistant_memory.db"
                ).fallbackToDestructiveMigration().build().also { instance = it }
            }
        }
    }
}
