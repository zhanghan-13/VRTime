package com.vrtime.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionDao {

    @Query("SELECT * FROM play_sessions ORDER BY startTimeMs DESC")
    fun observeAllSessions(): Flow<List<SessionEntity>>

    @Query("SELECT * FROM play_sessions WHERE synced = 0 ORDER BY startTimeMs ASC")
    suspend fun getUnsyncedSessions(): List<SessionEntity>

    @Query("SELECT * FROM play_sessions ORDER BY startTimeMs ASC")
    suspend fun getAllSessions(): List<SessionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(sessions: List<SessionEntity>)

    @Query("UPDATE play_sessions SET synced = 1 WHERE sessionId IN (:ids)")
    suspend fun markSynced(ids: List<String>)

    @Query("UPDATE play_sessions SET synced = 0 WHERE sessionId NOT LIKE 'demo:%'")
    suspend fun markAllRealUnsynced()

    @Query("DELETE FROM play_sessions WHERE sessionId IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    @Query("DELETE FROM play_sessions WHERE sessionId LIKE 'demo:%'")
    suspend fun clearDemoSessions()

    @Query("SELECT COUNT(*) FROM play_sessions WHERE synced = 0")
    fun observeUnsyncedCount(): Flow<Int>
}
