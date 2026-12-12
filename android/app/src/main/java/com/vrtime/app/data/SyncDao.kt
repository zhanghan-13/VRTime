package com.vrtime.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import com.vrtime.app.model.GameAlias
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "game_aliases")
data class AliasEntity(
    @PrimaryKey val packageName: String,
    val canonicalId: String,
    val displayName: String,
    val revision: Long,
    val deleted: Boolean,
    val synced: Boolean
) {
    fun toDomain() = GameAlias(packageName, canonicalId, displayName, revision, deleted)
}

fun GameAlias.toEntity(synced: Boolean) =
    AliasEntity(packageName, canonicalId, displayName, revision, deleted, synced)

@Entity(tableName = "sync_state")
data class SyncState(
    @PrimaryKey val id: Int = 1,
    val revision: Long = 0,
    val lastSyncAtMs: Long = 0,
    val historyScanned: Boolean = false,
    val initialized: Boolean = false
)

/** Contents of the last unacknowledged push, without duplicating the play history. */
@Entity(tableName = "upload_attempts")
data class UploadAttempt(@PrimaryKey val rowKey: String, val fingerprint: String)

@Dao
interface SyncDao {
    @Query("SELECT * FROM upload_attempts")
    suspend fun attempts(): List<UploadAttempt>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun recordAttempts(rows: List<UploadAttempt>)

    @Query("DELETE FROM upload_attempts")
    suspend fun clearAttempts()

    @Query("SELECT * FROM sync_state WHERE id = 1")
    suspend fun state(): SyncState?

    @Query("SELECT * FROM sync_state WHERE id = 1")
    fun observeState(): Flow<SyncState?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveState(state: SyncState)

    @Query("SELECT * FROM game_aliases")
    suspend fun aliases(): List<AliasEntity>

    @Query("SELECT * FROM game_aliases")
    fun observeAliases(): Flow<List<AliasEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAliases(aliases: List<AliasEntity>)
}
