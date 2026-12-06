package com.vrtime.app.sync

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.vrtime.app.data.SettingsStore
import com.vrtime.app.data.VRPulseDatabase
import com.vrtime.app.data.toDomain
import com.vrtime.app.data.toEntity
import com.vrtime.app.tracking.SessionAggregator
import com.vrtime.app.tracking.UsageStatsCollector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Schedules zero-dependency periodic background sync via Android's built-in JobScheduler
 * so VRTime collects and syncs streaming / standalone sessions every 15 minutes even when
 * the headset user doesn't open the app manually.
 */
object AutoSyncScheduler {
    private const val JOB_ID = 4201
    private const val PERIOD_MS = 15L * 60_000L

    fun updateSchedule(context: Context, enabled: Boolean) {
        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        if (!enabled) {
            scheduler.cancel(JOB_ID)
            return
        }
        val alreadyScheduled = scheduler.allPendingJobs.any { it.id == JOB_ID }
        if (alreadyScheduled) return

        val component = ComponentName(context, AutoSyncJobService::class.java)
        val info = JobInfo.Builder(JOB_ID, component)
            .setPeriodic(PERIOD_MS)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .build()
        runCatching { scheduler.schedule(info) }
    }
}

class AutoSyncJobService : JobService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var runningJob: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        runningJob?.cancel()
        runningJob = serviceScope.launch {
            try {
                runBackgroundCollectAndSync()
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        runningJob?.cancel()
        return true
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    private suspend fun runBackgroundCollectAndSync() {
        val ctx = applicationContext
        val settingsStore = SettingsStore(ctx)
        var cfg = settingsStore.load()
        if (!cfg.autoSyncEnabled || !cfg.isAccountLoggedIn || cfg.demoMode) return

        val db = VRPulseDatabase.getInstance(ctx)
        val dao = db.sessionDao()
        val baselineDao = db.legacyBaselineDao()
        val collector = UsageStatsCollector(ctx)

        if (collector.hasUsageStatsPermission()) {
            val existing = dao.getAllSessions().map { it.toDomain() }
            val fresh = collector.collectRecentSessions(cfg, lookbackDays = 10)
            val (toUpsert, toDelete) = SessionAggregator.reconcileWithExisting(existing, fresh)
            if (toDelete.isNotEmpty()) {
                dao.deleteByIds(toDelete)
            }
            if (toUpsert.isNotEmpty()) {
                dao.upsertAll(toUpsert.map { it.toEntity(syncedOverride = false) })
            }
        }

        val unsyncedSessions = dao.getUnsyncedSessions().map { it.toDomain() }
        val unsyncedBaselines = baselineDao.getUnsyncedBaselines().map { it.toDomain() }

        val client = CloudSyncClient()
        var discoveredLan = cfg.discoveredLanUrl
        val result = client.syncBidirectional(
            config = cfg,
            unsyncedSessions = unsyncedSessions,
            unsyncedBaselines = unsyncedBaselines,
            onLanServerDiscovered = { lanUrl ->
                discoveredLan = lanUrl
            }
        )
        result.onSuccess { bundle ->
            val pushedSessionIds = unsyncedSessions
                .filterNot { it.sessionId.startsWith("demo:") }
                .map { it.sessionId }
            if (pushedSessionIds.isNotEmpty()) {
                dao.markSynced(pushedSessionIds)
            }
            val pushedBaselineIds = unsyncedBaselines
                .filterNot { it.baselineId.startsWith("demo:") }
                .map { it.baselineId }
            if (pushedBaselineIds.isNotEmpty()) {
                baselineDao.markSynced(pushedBaselineIds)
            }
            if (bundle.pulledSessions.isNotEmpty()) {
                dao.upsertAll(bundle.pulledSessions.map { it.toEntity(syncedOverride = true) })
            }
            if (bundle.pulledBaselines.isNotEmpty()) {
                baselineDao.upsertAll(bundle.pulledBaselines.map { it.toEntity(syncedOverride = true) })
            }
            val mergedAliases = cfg.customGameAliases.toMutableMap()
            for (a in bundle.pulledAliases) {
                mergedAliases[a.packageName.lowercase()] = a
            }
            cfg = cfg.copy(
                discoveredLanUrl = discoveredLan,
                lastSyncAtMs = System.currentTimeMillis(),
                lastPullCursorMs = bundle.result.serverTimeMs,
                customGameAliases = mergedAliases
            )
            settingsStore.save(cfg)
        }
    }
}
