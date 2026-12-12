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
import com.vrtime.app.model.LegacyBaseline
import com.vrtime.app.model.PlaySession
import com.vrtime.app.model.SyncConfig
import java.time.Instant
import java.time.ZoneId

class UsageStatsCollector(private val context: Context) {

    fun hasUsageStatsPermission(): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            @Suppress("DEPRECATION")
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

    private fun buildNameResolver(): (String) -> String {
        val nameCache = mutableMapOf<String, String>()
        val pm = context.packageManager
        return { pkg ->
            nameCache.getOrPut(pkg) {
                try {
                    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getApplicationInfo(pkg, 0)
                    }
                    pm.getApplicationLabel(info).toString().trim().ifBlank { pkg }
                } catch (_: Exception) {
                    pkg.substringAfterLast('.')
                        .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
                }
            }
        }
    }

    fun collectRecentSessions(config: SyncConfig, lookbackDays: Int = 10): List<PlaySession> {
        if (!hasUsageStatsPermission()) return emptyList()
        val usageStatsManager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return emptyList()
        return usageStatsManager.readRecent(
            config, lookbackDays, ZoneId.systemDefault(), System.currentTimeMillis(), buildNameResolver()
        ).orEmpty()
    }

    private fun UsageStatsManager.readRecent(
        config: SyncConfig,
        lookbackDays: Int,
        zoneId: ZoneId,
        endTime: Long,
        resolver: (String) -> String
    ): List<PlaySession>? {
        val beginTime = maxOf(config.collectFromMs, endTime - lookbackDays * 24L * 3_600_000L)
        if (beginTime >= endTime) return emptyList()

        val usageEvents = queryEvents(beginTime, endTime) ?: return null
        val rawEvents = mutableListOf<RawUsageEvent>()
        val event = UsageEvents.Event()

        while (usageEvents.hasNextEvent()) {
            usageEvents.getNextEvent(event)
            val mappedType = when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> RawEventType.FOREGROUND
                UsageEvents.Event.ACTIVITY_PAUSED -> RawEventType.BACKGROUND
                UsageEvents.Event.ACTIVITY_STOPPED -> RawEventType.STOPPED
                UsageEvents.Event.SCREEN_NON_INTERACTIVE,
                UsageEvents.Event.DEVICE_SHUTDOWN -> RawEventType.SCREEN_OFF
                else -> null
            } ?: continue

            rawEvents += RawUsageEvent(
                packageName = event.packageName.orEmpty(),
                timestampMs = event.timeStamp,
                type = mappedType,
                className = event.className.orEmpty()
            )
        }

        return SessionAggregator.buildSessionsFromEvents(
            events = rawEvents,
            deviceId = config.deviceId,
            deviceName = config.deviceName,
            platform = config.platform,
            appNameResolver = resolver,
            customStreamingPackages = config.customStreamingPackages,
            zoneId = zoneId,
            closeActiveAtMs = endTime
        )
    }

    /**
     * Best-effort full headset history recovery:
     * 1. Fine-grained UsageEvents (up to 10 days)
     * 2. Retained INTERVAL_DAILY buckets (up to 100 days, fills sparse active days missing from events)
     * 3. INTERVAL_MONTHLY (1y) & INTERVAL_YEARLY (2y) totals -> deduplicated LegacyBaselines
     */
    fun scanHeadsetHistory(
        config: SyncConfig,
        existingDeviceSessions: List<PlaySession>,
        zoneId: ZoneId = ZoneId.systemDefault(),
        existingDeviceBaselines: List<LegacyBaseline> = emptyList()
    ): HistoricalScanResult {
        if (!hasUsageStatsPermission()) return HistoricalScanResult()
        val usageStatsManager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return HistoricalScanResult()

        val resolver = buildNameResolver()
        val now = System.currentTimeMillis()
        if (config.collectFromMs >= now) return HistoricalScanResult()
        val recentSessions = usageStatsManager.readRecent(config, 10, zoneId, now, resolver)
            ?: return HistoricalScanResult()

        // 1. INTERVAL_DAILY fallback sweep (up to 100 days)
        val dailyBegin = maxOf(config.collectFromMs, now - 100L * 24L * 3_600_000L)
        val dailyStats = usageStatsManager
            .queryUsageStats(UsageStatsManager.INTERVAL_DAILY, dailyBegin, now)
            ?: return HistoricalScanResult()
        val rawDailyBuckets = dailyStats.mapNotNull { stat ->
            val fg = stat.totalTimeInForeground
            val ts = if (stat.lastTimeUsed > 0L) stat.lastTimeUsed else stat.firstTimeStamp
            if (fg <= 0L || ts <= 0L || stat.firstTimeStamp < config.collectFromMs) return@mapNotNull null
            val dateStr = Instant.ofEpochMilli(stat.firstTimeStamp.coerceAtLeast(ts - fg))
                .atZone(zoneId)
                .toLocalDate()
                .toString()
            RawDailyBucket(
                packageName = stat.packageName.orEmpty(),
                localDate = dateStr,
                bucketStartMs = stat.firstTimeStamp,
                lastTimeUsedMs = ts,
                totalForegroundMs = fg
            )
        }
        // Android can expand a query to whole buckets. Keep the actual boundaries, and never
        // use a bucket crossing the account handover, even if the query started after it.
        val futureEnd = now + 365L * 24L * 3_600_000L
        fun readBuckets(interval: Int, days: Int): List<RawAggregateTotal>? {
            val start = maxOf(config.collectFromMs, now - days * 24L * 3_600_000L)
            val stats = usageStatsManager.queryUsageStats(interval, start, futureEnd) ?: return null
            return stats.mapNotNull { stat ->
                val pkg = stat.packageName.orEmpty()
                val from = stat.firstTimeStamp
                val until = minOf(stat.lastTimeStamp, now)
                if (pkg.isBlank() || from < config.collectFromMs || until <= from || stat.totalTimeInForeground <= 0L) {
                    return@mapNotNull null
                }
                RawAggregateTotal(pkg, stat.totalTimeInForeground, from, until)
            }
        }
        val monthly = readBuckets(UsageStatsManager.INTERVAL_MONTHLY, 365) ?: return HistoricalScanResult()
        val yearly = readBuckets(UsageStatsManager.INTERVAL_YEARLY, 730) ?: return HistoricalScanResult()
        val totals = SessionAggregator.selectAggregateTotals(monthly, yearly)

        return SessionAggregator.reconcileHeadsetHistory(
            config = config,
            existingDeviceSessions = existingDeviceSessions,
            existingDeviceBaselines = existingDeviceBaselines,
            recentSessions = recentSessions,
            dailyBuckets = rawDailyBuckets,
            aggregateTotals = totals,
            appNameResolver = resolver,
            nowMs = now
        )
    }
}
