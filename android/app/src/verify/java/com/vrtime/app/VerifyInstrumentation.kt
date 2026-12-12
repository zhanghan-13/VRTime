package com.vrtime.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import androidx.room.Room
import androidx.room.withTransaction
import com.vrtime.app.data.AliasEntity
import com.vrtime.app.data.LegacyBaselineEntity
import com.vrtime.app.data.SessionEntity
import com.vrtime.app.data.SettingsStore
import com.vrtime.app.data.SyncState
import com.vrtime.app.data.VRPulseDatabase
import com.vrtime.app.data.toDomain
import com.vrtime.app.data.toEntity
import com.vrtime.app.model.AccountProfile
import com.vrtime.app.model.StreamingCatalog
import com.vrtime.app.model.SyncConfig
import com.vrtime.app.tracking.RawAggregateTotal
import com.vrtime.app.tracking.SessionAggregator
import com.vrtime.app.tracking.UsageStatsCollector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Included only in the offline verification APK. Never log UsageStats rows or exception messages. */
class VerifyInstrumentation : Instrumentation() {
    private val results = Bundle()
    private val failures = mutableListOf<String>()

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        if (targetContext.packageName != "com.vrtime.app.verify") {
            failures += "WRONG_PACKAGE"
        } else {
            runBlocking(Dispatchers.IO) {
                verify("room") { verifyRoom() }
                verify("migration") { verifyMigration() }
                verify("profiles") { verifyProfiles() }
                verify("history") { verifyHistory() }
            }
        }
        val passed = failures.isEmpty()
        results.putString("vrtimeVerify", if (passed) "PASS" else "FAIL")
        if (!passed) results.putString("error", failures.joinToString(","))
        finish(if (passed) Activity.RESULT_OK else Activity.RESULT_CANCELED, results)
    }

    private class VerificationError(val code: String) : Exception()

    private suspend fun verify(name: String, block: suspend () -> Unit) {
        try {
            block()
            results.putString(name, "PASS")
        } catch (e: Throwable) {
            val reason = (e as? VerificationError)?.code ?: e.javaClass.simpleName
            failures += "$name/$reason"
            results.putString(name, "FAIL")
        }
    }

    private fun memoryDb() =
        Room.inMemoryDatabaseBuilder(targetContext, VRPulseDatabase::class.java).build()

    private val session = SessionEntity(
        "s", "device", "Headset", "pico", "test", "Game", "standalone",
        1000L, 61000L, 60000L, "1970-01-01", "", false
    )
    private val baseline = LegacyBaselineEntity(
        "b", "pico", "test", "Game", "standalone", 120000L, "manual", "", 61000L, false
    )

    private suspend fun verifyRoom() {
        val db = memoryDb()
        try {
            val sessions = db.sessionDao()
            val baselines = db.legacyBaselineDao()
            val s = session.copy(revision = 2L)
            val b = baseline.copy(revision = 3L, cumulativeMs = 180000L, coveredUntilMs = 200000L)
            repeat(2) {
                sessions.upsertAll(listOf(s))
                baselines.upsertAll(listOf(b))
            }
            check(sessions.getAllSessions().single() == s && baselines.getAllBaselines().single() == b)
            sessions.upsertAll(listOf(s.copy(synced = true)))
            baselines.upsertAll(listOf(b.copy(synced = true)))
            check(sessions.getUnsyncedSessions().isEmpty() && baselines.getUnsyncedBaselines().isEmpty())
            sessions.markDeleted(listOf(s.sessionId))
            baselines.markDeleted(listOf(b.baselineId))
            check(sessions.getAllSessions().isEmpty() && baselines.getAllBaselines().isEmpty())
            check(sessions.getUnsyncedSessions().single() == s.copy(deleted = true))
            check(baselines.getUnsyncedBaselines().single() == b.copy(deleted = true))
        } finally {
            db.close()
        }
    }

    private suspend fun verifyMigration() {
        val name = "migration-${UUID.randomUUID()}.db"
        try {
            // Use a throwaway v2 file so Room itself validates the upgraded schema and indexes.
            targetContext.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { old ->
                old.execSQL(
                    """CREATE TABLE play_sessions (
                        sessionId TEXT NOT NULL PRIMARY KEY, deviceId TEXT NOT NULL, deviceName TEXT NOT NULL,
                        platform TEXT NOT NULL, packageName TEXT NOT NULL, appName TEXT NOT NULL,
                        category TEXT NOT NULL, startTimeMs INTEGER NOT NULL, endTimeMs INTEGER NOT NULL,
                        durationMs INTEGER NOT NULL, localDate TEXT NOT NULL, streamingClient TEXT NOT NULL,
                        synced INTEGER NOT NULL)"""
                )
                old.execSQL(
                    """CREATE TABLE legacy_baselines (
                        baselineId TEXT NOT NULL PRIMARY KEY, platform TEXT NOT NULL, packageName TEXT NOT NULL,
                        appName TEXT NOT NULL, category TEXT NOT NULL, durationMs INTEGER NOT NULL,
                        source TEXT NOT NULL, note TEXT NOT NULL, updatedAtMs INTEGER NOT NULL,
                        synced INTEGER NOT NULL)"""
                )
                for (table in listOf("play_sessions", "legacy_baselines")) {
                    for (col in listOf("packageName", "synced")) {
                        old.execSQL("CREATE INDEX index_${table}_$col ON $table($col)")
                    }
                }
                old.execSQL("CREATE INDEX index_play_sessions_localDate ON play_sessions(localDate)")
                old.execSQL("INSERT INTO play_sessions VALUES ('s','device','Headset','pico','test','Game','standalone',1000,61000,60000,'1970-01-01','',0)")
                old.execSQL("INSERT INTO legacy_baselines VALUES ('b','pico','test','Game','standalone',120000,'manual','',61000,1)")
                old.version = 2
            }
            val db = Room.databaseBuilder(targetContext, VRPulseDatabase::class.java, name)
                .addMigrations(VRPulseDatabase.MIGRATION_2_3, VRPulseDatabase.MIGRATION_3_4).build()
            try {
                check(db.sessionDao().getUnsyncedSessions().single() == session)
                check(db.legacyBaselineDao().getAllBaselines().single() == baseline.copy(synced = true))
                check(db.syncDao().state() == null && db.syncDao().aliases().isEmpty())
                check(db.syncDao().attempts().isEmpty())
            } finally {
                db.close()
            }
        } finally {
            targetContext.deleteDatabase(name)
        }
    }

    private suspend fun verifyProfiles() {
        val name = "profiles-${UUID.randomUUID()}"
        val prefs = targetContext.getSharedPreferences(name, Context.MODE_PRIVATE)
        val context = object : ContextWrapper(targetContext) {
            override fun getSharedPreferences(name: String, mode: Int) = prefs
        }
        val databases = mutableMapOf<String, VRPulseDatabase>()
        fun db(config: SyncConfig) = databases.getOrPut(config.profileId) { memoryDb() }
        try {
            prefs.edit().putString("device_id", "verify").apply()
            val settings = SettingsStore(context)
            val a = AccountProfile("a", "testA")
            val b = AccountProfile("b", "testB")
            val first = settings.bind(a, "vrt_test_a")
            val firstDb = db(first)
            firstDb.sessionDao().upsertAll(listOf(session))
            firstDb.legacyBaselineDao().upsertAll(listOf(baseline))
            firstDb.syncDao().upsertAliases(listOf(AliasEntity("test", "game", "Game", 1L, false, false)))
            firstDb.syncDao().saveState(SyncState(revision = 7L, historyScanned = true))
            val guest = settings.logout()
            check(!guest.isAccountLoggedIn && guest.profileId != first.profileId)
            val sameUser = settings.bind(a, "vrt_test_a2")
            check(sameUser.collectFromMs > 0L && sameUser.profileId == first.profileId)
            check(settings.bind(a, "vrt_test_a3").collectFromMs == sameUser.collectFromMs)
            settings.logout()
            val second = settings.bind(b, "vrt_test_b")
            check(second.profileId != first.profileId && second.collectFromMs > 0)
            val secondDb = db(second)
            check(secondDb.sessionDao().allIncludingDeleted().isEmpty())
            check(secondDb.legacyBaselineDao().allIncludingDeleted().isEmpty())
            check(secondDb.syncDao().aliases().isEmpty() && secondDb.syncDao().state() == null)
            settings.logout()
            val restored = db(settings.bind(a, "vrt_test_a2"))
            check(restored.sessionDao().getUnsyncedSessions().single() == session)
            check(restored.syncDao().state()?.revision == 7L && restored.syncDao().aliases().size == 1)
        } finally {
            databases.values.forEach { it.close() }
            targetContext.deleteSharedPreferences(name)
        }
    }

    private suspend fun verifyHistory() {
        val collector = UsageStatsCollector(targetContext)
        if (!collector.hasUsageStatsPermission()) throw VerificationError("NO_USAGE_PERMISSION")
        val config = SyncConfig(deviceId = "verify", platform = StreamingCatalog.detectCurrentPlatform())
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val cutoff = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val db = memoryDb()
        val sessions = db.sessionDao()
        val baselines = db.legacyBaselineDao()
        var duplicates = 0

        suspend fun scan(replay: Boolean): Pair<Map<String, Map<String, Long>>, Long> {
            val plan = collector.scanHeadsetHistory(
                config, sessions.getAllSessions().map { it.toDomain() }, zone,
                baselines.getAllBaselines().map { it.toDomain() }
            )
            if (!plan.scanCompleted) throw VerificationError("NO_USAGE_DATA")
            db.withTransaction {
                plan.obsoleteSessionIds.chunked(300).forEach { sessions.markDeleted(it) }
                plan.obsoleteBaselineIds.chunked(300).forEach { baselines.retireBalances(it) }
                sessions.upsertAll(plan.sessionsToUpsert.map { it.toEntity() })
                baselines.upsertAll(plan.baselinesToUpsert.map { it.toEntity() })
            }
            val rows = sessions.getAllSessions()
            val closed = rows.filter { it.localDate < today.toString() }
            if (replay) replaySnapshots(config, rows, closed)
            // Daily balances may overlap precise sessions by construction. Compare like with like.
            duplicates += closed.size - closed.distinctBy {
                Triple(it.packageName, it.localDate, if (it.sessionId.startsWith("daily-agg:")) -1L else it.startTimeMs)
            }.size
            val days = closed.groupBy { it.localDate }.mapValues { (_, rows) ->
                rows.groupBy { it.packageName }.mapValues { (_, group) -> group.sumOf { it.durationMs } }
            }
            val archived = baselines.getAllBaselines().filter { it.coveredUntilMs in 1L..cutoff }
            duplicates += archived.size - archived.distinctBy { it.packageName to it.coveredFromMs }.size
            return days to archived.sumOf { it.durationMs }
        }

        try {
            val (first, firstArchive) = scan(replay = true)
            val (second, secondArchive) = scan(replay = false)
            val days = first.keys + second.keys
            val changed = days.count { first[it] != second[it] }
            val delta = secondArchive - firstArchive +
                second.values.sumOf { it.values.sum() } - first.values.sumOf { it.values.sum() }
            results.putInt("stableDays", days.size)
            results.putInt("duplicateCount", duplicates)
            results.putInt("changedDays", changed)
            results.putLong("stableDeltaMs", delta)
            if (days.isEmpty() && firstArchive == 0L && secondArchive == 0L) {
                throw VerificationError("NO_STABLE_HISTORY")
            }
            if (duplicates > 0 || changed > 0 || delta != 0L) throw VerificationError("UNSTABLE_HISTORY")
        } finally {
            db.close()
        }
    }

    /** Counterfactual replay on a frozen copy. No replay rows are persisted or uploaded. */
    private fun replaySnapshots(config: SyncConfig, rows: List<SessionEntity>, closed: List<SessionEntity>) {
        val (daily, exact) = closed.partition { it.sessionId.startsWith("daily-agg:") }
        val exactDays = exact.mapTo(mutableSetOf()) { it.packageName to it.localDate }
        val mixed = daily.filter { (it.packageName to it.localDate) in exactDays }
        results.putInt("replayMixedAppDays", mixed.size)
        results.putLong("replaySkippedDailyMs", mixed.sumOf { it.durationMs })

        // Model a prior collection halfway through the same session, keeping the total fixed.
        val samples = rows.asSequence().filter {
            !it.sessionId.startsWith("daily-agg:") &&
                it.durationMs >= 2 * SessionAggregator.MIN_HISTORICAL_BASELINE_MS
        }.take(12).map { it.toDomain() }.toList()
        results.putInt("replaySamples", samples.size)
        if (samples.isEmpty()) throw VerificationError("NO_REPLAY_SAMPLES")
        var oldExcess = 0L
        var newExcess = 0L
        var mismatches = 0
        for (full in samples) {
            val half = full.copy(durationMs = full.durationMs / 2, endTimeMs = full.startTimeMs + full.durationMs / 2)
            val total = RawAggregateTotal(full.packageName, full.durationMs, full.startTimeMs, full.endTimeMs)
            // Before the fix, distinctBy(sessionId) preferred the previously stored snapshot.
            val oldKnown = listOf(half, full).distinctBy { it.sessionId }
            oldExcess += total.totalForegroundMs - oldKnown.single().durationMs
            val plan = SessionAggregator.reconcileHeadsetHistory(
                config, listOf(half), emptyList(), listOf(full), aggregateTotals = listOf(total)
            )
            val updated = plan.sessionsToUpsert.single()
            val delta = updated.durationMs + plan.legacyBaselines.sumOf { it.durationMs } - total.totalForegroundMs
            newExcess += delta
            // Count each sample so an undercount cannot cancel an overcount in the total.
            if (delta != 0L) mismatches++
        }
        results.putInt("replayMismatches", mismatches)
        results.putLong("replayOldExcessMs", oldExcess)
        results.putLong("replayNewExcessMs", newExcess)
        if (mismatches != 0) throw VerificationError("REPLAY_MISMATCH")
    }
}
