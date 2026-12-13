package com.example.aiassistant.core.memory

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface MemoryDao {
    // ---- core_facts ----
    @Query("SELECT * FROM core_facts ORDER BY importanceScore DESC, lastAccessed DESC")
    fun observeFacts(): Flow<List<CoreFact>>

    @Query("SELECT * FROM core_facts")
    suspend fun allFacts(): List<CoreFact>

    @Query("SELECT * FROM core_facts WHERE category = :category AND entity = :entity COLLATE NOCASE LIMIT 1")
    suspend fun findFact(category: String, entity: String): CoreFact?

    @Insert
    suspend fun insertFact(fact: CoreFact): Long

    @Update
    suspend fun updateFact(fact: CoreFact)

    @Query("UPDATE core_facts SET rule = :rule, updatedAt = :now WHERE id = :id")
    suspend fun editRule(id: Long, rule: String, now: Long)

    @Query("DELETE FROM core_facts WHERE id = :id")
    suspend fun deleteFact(id: Long)

    @Query("SELECT COUNT(*) FROM core_facts")
    suspend fun factCount(): Int

    @Query("DELETE FROM core_facts WHERE id IN (SELECT id FROM core_facts ORDER BY importanceScore ASC, lastAccessed ASC LIMIT :n)")
    suspend fun evictLowest(n: Int)

    @Query("DELETE FROM core_facts WHERE importanceScore < :threshold")
    suspend fun deleteBelowImportance(threshold: Double)

    @Query("UPDATE core_facts SET lastAccessed = :now WHERE id IN (:ids)")
    suspend fun touchFacts(ids: List<Long>, now: Long)

    // ---- episodic_logs ----
    @Insert
    suspend fun insertLog(log: EpisodicLog): Long

    @Query("SELECT * FROM episodic_logs ORDER BY timestamp DESC LIMIT :limit")
    fun observeLogs(limit: Int): Flow<List<EpisodicLog>>

    @Query("SELECT * FROM episodic_logs ORDER BY timestamp DESC LIMIT :limit")
    suspend fun recentLogs(limit: Int): List<EpisodicLog>

    @Query("SELECT * FROM episodic_logs WHERE distilled = 0 AND timestamp >= :since ORDER BY timestamp ASC")
    suspend fun undistilledLogs(since: Long): List<EpisodicLog>

    @Query("UPDATE episodic_logs SET distilled = 1 WHERE id IN (:ids)")
    suspend fun markDistilled(ids: List<Long>)

    @Query("DELETE FROM episodic_logs WHERE distilled = 1 AND timestamp < :cutoff")
    suspend fun purgeDistilledBefore(cutoff: Long)

    @Query("DELETE FROM episodic_logs WHERE timestamp < :cutoff")
    suspend fun purgeAllBefore(cutoff: Long)
}
