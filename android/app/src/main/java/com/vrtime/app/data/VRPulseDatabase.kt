package com.vrtime.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [SessionEntity::class, LegacyBaselineEntity::class, AliasEntity::class, SyncState::class, UploadAttempt::class],
    version = 4,
    exportSchema = false
)
abstract class VRPulseDatabase : RoomDatabase() {
    abstract fun sessionDao(): SessionDao
    abstract fun legacyBaselineDao(): LegacyBaselineDao

    abstract fun syncDao(): SyncDao

    companion object {
        private val instances = mutableMapOf<String, VRPulseDatabase>()

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS legacy_baselines (
                        baselineId TEXT NOT NULL PRIMARY KEY,
                        platform TEXT NOT NULL,
                        packageName TEXT NOT NULL,
                        appName TEXT NOT NULL,
                        category TEXT NOT NULL,
                        durationMs INTEGER NOT NULL,
                        source TEXT NOT NULL,
                        note TEXT NOT NULL,
                        updatedAtMs INTEGER NOT NULL,
                        synced INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_legacy_baselines_packageName ON legacy_baselines(packageName)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_legacy_baselines_synced ON legacy_baselines(synced)")
            }
        }

        internal val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (table in listOf("play_sessions", "legacy_baselines")) {
                    db.execSQL("ALTER TABLE $table ADD COLUMN revision INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("ALTER TABLE $table ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
                }
                for (column in listOf("cumulativeMs", "coveredFromMs", "coveredUntilMs")) {
                    db.execSQL("ALTER TABLE legacy_baselines ADD COLUMN $column INTEGER NOT NULL DEFAULT 0")
                }
                db.execSQL(
                    """CREATE TABLE game_aliases (
                        packageName TEXT NOT NULL PRIMARY KEY, canonicalId TEXT NOT NULL,
                        displayName TEXT NOT NULL, revision INTEGER NOT NULL,
                        deleted INTEGER NOT NULL, synced INTEGER NOT NULL
                    )""".trimIndent()
                )
                db.execSQL(
                    """CREATE TABLE sync_state (
                        id INTEGER NOT NULL PRIMARY KEY, revision INTEGER NOT NULL,
                        lastSyncAtMs INTEGER NOT NULL, historyScanned INTEGER NOT NULL,
                        initialized INTEGER NOT NULL
                    )""".trimIndent()
                )
            }
        }

        internal val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE upload_attempts (rowKey TEXT NOT NULL PRIMARY KEY, fingerprint TEXT NOT NULL)")
            }
        }

        @Synchronized
        fun getInstance(context: Context, profileId: String): VRPulseDatabase {
            val name = if (profileId == "local") "vrtime.db" else "vrtime-$profileId.db"
            return instances.getOrPut(name) {
                Room.databaseBuilder(context.applicationContext, VRPulseDatabase::class.java, name)
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .build()
            }
        }
    }
}
