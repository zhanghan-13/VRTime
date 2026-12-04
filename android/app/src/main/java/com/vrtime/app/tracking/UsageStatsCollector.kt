package com.vrtime.app.tracking

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import com.vrtime.app.model.PlaySession
import com.vrtime.app.model.SyncConfig

class UsageStatsCollector(private val context: Context) {

    fun hasUsageStatsPermission(): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun openUsageAccessSettings(): Boolean {
        return try {
            val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun adbGrantCommand(): String =
        "adb shell cmd appops set ${context.packageName} GET_USAGE_STATS allow"

    fun collectRecentSessions(config: SyncConfig, lookbackDays: Int = 7): List<PlaySession> {
        if (!hasUsageStatsPermission()) return emptyList()
        val usageStatsManager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return emptyList()

        val endTime = System.currentTimeMillis()
        val beginTime = endTime - lookbackDays * 24L * 60L * 60L * 1000L

        val usageEvents = usageStatsManager.queryEvents(beginTime, endTime) ?: return emptyList()
        val rawEvents = mutableListOf<RawUsageEvent>()
        val event = UsageEvents.Event()

        while (usageEvents.hasNextEvent()) {
            usageEvents.getNextEvent(event)
            val mappedType = when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> RawEventType.FOREGROUND
                UsageEvents.Event.ACTIVITY_PAUSED,
                UsageEvents.Event.ACTIVITY_STOPPED -> RawEventType.BACKGROUND
                UsageEvents.Event.SCREEN_NON_INTERACTIVE,
                UsageEvents.Event.DEVICE_SHUTDOWN -> RawEventType.SCREEN_OFF
                else -> null
            } ?: continue

            rawEvents += RawUsageEvent(
                packageName = event.packageName.orEmpty(),
                timestampMs = event.timeStamp,
                type = mappedType
            )
        }

        val nameCache = mutableMapOf<String, String>()
        val pm = context.packageManager

        fun resolveAppName(pkg: String): String {
            return nameCache.getOrPut(pkg) {
                try {
                    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getApplicationInfo(pkg, 0)
                    }
                    pm.getApplicationLabel(info)?.toString()?.trim().orEmpty().ifBlank { pkg }
                } catch (_: Exception) {
                    pkg.substringAfterLast('.')
                        .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
                }
            }
        }

        return SessionAggregator.buildSessionsFromEvents(
            events = rawEvents,
            deviceId = config.deviceId,
            deviceName = config.deviceName,
            platform = config.platform,
            appNameResolver = ::resolveAppName,
            customStreamingPackages = config.customStreamingPackages
        )
    }
}
