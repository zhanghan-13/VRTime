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

data class HistoricalScanResult(
    val recentSessions: List<PlaySession>,
    val dailyFallbackSessions: List<PlaySession>,
    val legacyBaselines: List<LegacyBaseline>
)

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

        val endTime = System.currentTimeMillis()
        val beginTime = endTime - lookbackDays * 24L * 60L * 60L * 1000L

        val usageEvents = usageStatsManager.queryEvents(beginTime, endTime) ?: return emptyList()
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
            appNameResolver = buildNameResolver(),
            customStreamingPackages = config.customStreamingPackages,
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
        zoneId: ZoneId = ZoneId.systemDefault()
    ): HistoricalScanResult {
        if (!hasUsageStatsPermission()) {
            return HistoricalScanResult(emptyList(), emptyList(), emptyList())
        }
        val usageStatsManager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return HistoricalScanResult(emptyList(), emptyList(), emptyList())

        val resolver = buildNameResolver()
        val now = System.currentTimeMillis()
        val recentSessions = collectRecentSessions(config, lookbackDays = 10)
        val combinedKnown = (existingDeviceSessions + recentSessions).distinctBy { it.sessionId }

        // 1. INTERVAL_DAILY fallback sweep (up to 100 days)
        val dailyBegin = now - 100L * 24L * 3_600_000L
        val dailyStats = usageStatsManager
            .queryUsageStats(UsageStatsManager.INTERVAL_DAILY, dailyBegin, now)
            .orEmpty()
        val rawDailyBuckets = dailyStats.mapNotNull { stat ->
            val fg = stat.totalTimeInForeground
            val ts = if (stat.lastTimeUsed > 0L) stat.lastTimeUsed else stat.firstTimeStamp
            if (fg <= 0L || ts <= 0L) return@mapNotNull null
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
        val dailyFallbacks = SessionAggregator.buildDailyFallbackSessions(
            dailyBuckets = rawDailyBuckets,
            existingDeviceSessions = combinedKnown,
            deviceId = config.deviceId,
            deviceName = config.deviceName,
            platform = config.platform,
            appNameResolver = resolver,
            customStreamingPackages = config.customStreamingPackages
        )

        // 2. INTERVAL_MONTHLY (1y) + INTERVAL_YEARLY (2y) aggregate sweep -> LegacyBaselines
        // Extend endTime slightly into the future so headsets with past clock skew still return yearly buckets.
        val futureEnd = now + 365L * 24L * 3_600_000L
        val monthlyTotals = usageStatsManager
            .queryUsageStats(UsageStatsManager.INTERVAL_MONTHLY, now - 365L * 24L * 3_600_000L, futureEnd)
            .orEmpty()
            .groupBy { it.packageName.orEmpty() }
            .mapValues { (_, list) -> list.sumOf { it.totalTimeInForeground } }

        val yearlyTotals = usageStatsManager
            .queryUsageStats(UsageStatsManager.INTERVAL_YEARLY, now - 730L * 24L * 3_600_000L, futureEnd)
            .orEmpty()
            .groupBy { it.packageName.orEmpty() }
            .mapValues { (_, list) -> list.sumOf { it.totalTimeInForeground } }

        val allPkgs = (monthlyTotals.keys + yearlyTotals.keys).filter { it.isNotBlank() }
        val aggregateTotals = allPkgs.map { pkg ->
            val best = maxOf(monthlyTotals[pkg] ?: 0L, yearlyTotals[pkg] ?: 0L)
            RawAggregateTotal(packageName = pkg, totalForegroundMs = best)
        }

        val allAfterDaily = (combinedKnown + dailyFallbacks).distinctBy { it.sessionId }
        val baselines = SessionAggregator.buildLegacyBaselinesFromAggregates(
            aggregateTotals = aggregateTotals,
            allKnownDeviceSessions = allAfterDaily,
            deviceId = config.deviceId,
            platform = config.platform,
            appNameResolver = resolver,
            customStreamingPackages = config.customStreamingPackages,
            nowMs = now
        )

        return HistoricalScanResult(
            recentSessions = recentSessions,
            dailyFallbackSessions = dailyFallbacks,
            legacyBaselines = baselines
        )
    }
}
