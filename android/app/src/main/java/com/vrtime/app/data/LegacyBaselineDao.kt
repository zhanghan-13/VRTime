package com.vrtime.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface LegacyBaselineDao {

    @Query("SELECT * FROM legacy_baselines WHERE deleted = 0 AND durationMs > 0 ORDER BY durationMs DESC")
    fun observeAllBaselines(): Flow<List<LegacyBaselineEntity>>

    @Query("SELECT * FROM legacy_baselines WHERE deleted = 0 AND durationMs > 0 ORDER BY durationMs DESC")
    suspend fun getAllBaselines(): List<LegacyBaselineEntity>

    @Query("SELECT * FROM legacy_baselines WHERE synced = 0")
    suspend fun getUnsyncedBaselines(): List<LegacyBaselineEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<LegacyBaselineEntity>)

    @Query("SELECT * FROM legacy_baselines")
    suspend fun allIncludingDeleted(): List<LegacyBaselineEntity>

    @Query("UPDATE legacy_baselines SET deleted = 1, synced = 0 WHERE baselineId IN (:ids) AND deleted = 0")
    suspend fun markDeleted(ids: List<String>)

    // A zero remainder may grow again when Android reports a later cumulative snapshot.
    // Explicit removals keep the positive original duration so a rescan can respect them.
    @Query("UPDATE legacy_baselines SET durationMs = 0, deleted = 1, synced = 0 WHERE baselineId IN (:ids) AND deleted = 0")
    suspend fun retireBalances(ids: List<String>)

    @Query("DELETE FROM legacy_baselines WHERE synced = 0 AND revision = 0 AND baselineId IN (:ids)")
    suspend fun removeUnpublished(ids: List<String>)

    @Query("DELETE FROM legacy_baselines WHERE baselineId LIKE 'demo:%'")
    suspend fun clearDemoBaselines()

    @Query("SELECT COUNT(*) FROM legacy_baselines WHERE synced = 0")
    fun observeUnsyncedCount(): Flow<Int>
}
