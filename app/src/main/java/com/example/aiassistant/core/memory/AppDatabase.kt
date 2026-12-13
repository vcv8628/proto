package com.example.aiassistant.core.memory

import android.content.Context
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Room
import androidx.room.RoomDatabase

/** Tier 3: durable, distilled facts (max 100). */
@Entity(tableName = "core_facts", indices = [Index(value = ["category", "entity"])])
data class CoreFact(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val category: String,
    val entity: String,
    val rule: String,
    val confidence: Double,
    val importanceScore: Double,
    val reinforcement: Int = 1,
    val createdAt: Long,
    val updatedAt: Long,
    val lastAccessed: Long
)

/** Tier 2: timestamped summaries of recent actions (7-day rolling window). */
@Entity(tableName = "episodic_logs", indices = [Index(value = ["timestamp"])])
data class EpisodicLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val channel: String,
    val summary: String,
    val distilled: Boolean = false
)

@Database(entities = [CoreFact::class, EpisodicLog::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun memoryDao(): MemoryDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "assistant.db"
            ).fallbackToDestructiveMigration().build().also { instance = it }
        }
    }
}
