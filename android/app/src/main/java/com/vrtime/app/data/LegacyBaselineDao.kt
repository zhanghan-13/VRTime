package com.vrtime.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface LegacyBaselineDao {

    @Query("SELECT * FROM legacy_baselines ORDER BY durationMs DESC")
    fun observeAllBaselines(): Flow<List<LegacyBaselineEntity>>

    @Query("SELECT * FROM legacy_baselines ORDER BY durationMs DESC")
    suspend fun getAllBaselines(): List<LegacyBaselineEntity>

    @Query("SELECT * FROM legacy_baselines WHERE synced = 0")
    suspend fun getUnsyncedBaselines(): List<LegacyBaselineEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<LegacyBaselineEntity>)

    @Query("UPDATE legacy_baselines SET synced = 1 WHERE baselineId IN (:ids)")
    suspend fun markSynced(ids: List<String>)

    @Query("UPDATE legacy_baselines SET synced = 0 WHERE baselineId NOT LIKE 'demo:%'")
    suspend fun markAllRealUnsynced()

    @Query("DELETE FROM legacy_baselines WHERE baselineId = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM legacy_baselines WHERE baselineId LIKE 'demo:%'")
    suspend fun clearDemoBaselines()

    @Query("SELECT COUNT(*) FROM legacy_baselines WHERE synced = 0")
    fun observeUnsyncedCount(): Flow<Int>
}
