package com.vrtime.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [SessionEntity::class, LegacyBaselineEntity::class],
    version = 2,
    exportSchema = false
)
abstract class VRPulseDatabase : RoomDatabase() {
    abstract fun sessionDao(): SessionDao
    abstract fun legacyBaselineDao(): LegacyBaselineDao

    companion object {
        @Volatile
        private var INSTANCE: VRPulseDatabase? = null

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

        fun getInstance(context: Context): VRPulseDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    VRPulseDatabase::class.java,
                    "vrtime.db"
                ).addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
