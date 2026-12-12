package com.vrtime.app.sync

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.vrtime.app.data.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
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
            val retry = try {
                val config = SettingsStore(applicationContext).load()
                if (config.isAccountLoggedIn) SyncRepository(applicationContext).sync(config)
                false
            } catch (cancel: CancellationException) {
                if (!isActive) throw cancel
                false
            } catch (_: ChooseHeadset) {
                false // The foreground dialog must resolve identity before any upload.
            } catch (_: Exception) {
                true
            }
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        runningJob?.cancel()
        return true
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
