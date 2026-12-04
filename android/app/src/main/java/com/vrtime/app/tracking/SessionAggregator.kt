package com.vrtime.app.tracking

import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.AppStat
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.FilterMode
import com.vrtime.app.model.HeatmapDay
import com.vrtime.app.model.OverviewSummary
import com.vrtime.app.model.PlaySession
import com.vrtime.app.model.StreamingCatalog
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

enum class RawEventType {
    FOREGROUND,
    BACKGROUND,
    SCREEN_OFF
}

data class RawUsageEvent(
    val packageName: String,
    val timestampMs: Long,
    val type: RawEventType
)

/**
 * Pure-Kotlin session aggregation & analytics engine.
 * - Reconstructs foreground/background intervals from Android UsageEvents.
 * - Filters out Quest/PICO system shells while preserving streaming apps (VD, Steam Link, Air Link, PICO Connect).
 * - Merges brief interruptions (< 45s) caused by Horizon universal menu / Guardian boundary popups.
 * - Splits midnight-crossing sessions cleanly across local calendar days.
 */
object SessionAggregator {

    const val DEFAULT_MERGE_GAP_MS = 45_000L
    const val MIN_SESSION_DURATION_MS = 10_000L

    private data class RawSpan(
        val packageName: String,
        val startMs: Long,
        val endMs: Long
    )

    fun buildSessionsFromEvents(
        events: List<RawUsageEvent>,
        deviceId: String,
        deviceName: String,
        platform: DevicePlatform,
        appNameResolver: (String) -> String,
        customStreamingPackages: Set<String> = emptySet(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        mergeGapMs: Long = DEFAULT_MERGE_GAP_MS,
        minDurationMs: Long = MIN_SESSION_DURATION_MS
    ): List<PlaySession> {
        if (events.isEmpty()) return emptyList()

        val sorted = events.sortedBy { it.timestampMs }
        val spans = mutableListOf<RawSpan>()

        var activePkg: String? = null
        var activeStartMs = 0L

        fun closeActive(endMs: Long) {
            val pkg = activePkg ?: return
            if (endMs > activeStartMs) {
                spans += RawSpan(pkg, activeStartMs, endMs)
            }
            activePkg = null
            activeStartMs = 0L
        }

        for (ev in sorted) {
            when (ev.type) {
                RawEventType.SCREEN_OFF -> closeActive(ev.timestampMs)
                RawEventType.FOREGROUND -> {
                    if (StreamingCatalog.shouldIgnorePackage(ev.packageName, customStreamingPackages)) {
                        // Entering system shell / overlay pauses current tracked app
                        closeActive(ev.timestampMs)
                    } else {
                        if (activePkg != ev.packageName) {
                            closeActive(ev.timestampMs)
                            activePkg = ev.packageName
                            activeStartMs = ev.timestampMs
                        }
                    }
                }
                RawEventType.BACKGROUND -> {
                    if (activePkg == ev.packageName) {
                        closeActive(ev.timestampMs)
                    }
                }
            }
        }

        if (spans.isEmpty()) return emptyList()

        // Merge consecutive spans of the same app interrupted briefly (e.g., Horizon menu / Guardian)
        val merged = mutableListOf<RawSpan>()
        for (span in spans) {
            val prev = merged.lastOrNull()
            if (prev != null &&
                prev.packageName == span.packageName &&
                span.startMs - prev.endMs <= mergeGapMs
            ) {
                merged[merged.lastIndex] = prev.copy(endMs = maxOf(prev.endMs, span.endMs))
            } else {
                merged += span
            }
        }

        // Filter tiny accidental launches and split sessions crossing local midnight
        val sessions = mutableListOf<PlaySession>()
        for (span in merged) {
            if (span.endMs - span.startMs < minDurationMs) continue
            val isStreaming = StreamingCatalog.isStreamingPackage(span.packageName, customStreamingPackages)
            val resolvedName = appNameResolver(span.packageName)
            val displayName = if (isStreaming) {
                StreamingCatalog.streamingLabelFor(span.packageName, resolvedName)
            } else {
                resolvedName.ifBlank { span.packageName }
            }
            val category = if (isStreaming) AppCategory.STREAMING else AppCategory.STANDALONE
            val streamClient = if (isStreaming) displayName else ""

            val splitParts = splitAcrossMidnight(span.startMs, span.endMs, zoneId)
            for ((partStart, partEnd, dateStr) in splitParts) {
                val dur = partEnd - partStart
                if (dur < minDurationMs) continue
                sessions += PlaySession(
                    sessionId = "$deviceId:${span.packageName}:$partStart",
                    deviceId = deviceId,
                    deviceName = deviceName,
                    platform = platform,
                    packageName = span.packageName,
                    appName = displayName,
                    category = category,
                    startTimeMs = partStart,
                    endTimeMs = partEnd,
                    durationMs = dur,
                    localDate = dateStr,
                    streamingClient = streamClient,
                    synced = false
                )
            }
        }
        return sessions
    }

    private fun splitAcrossMidnight(
        startMs: Long,
        endMs: Long,
        zoneId: ZoneId
    ): List<Triple<Long, Long, String>> {
        val result = mutableListOf<Triple<Long, Long, String>>()
        var cursorStart = startMs
        while (cursorStart < endMs) {
            val zdt = Instant.ofEpochMilli(cursorStart).atZone(zoneId)
            val localDate = zdt.toLocalDate()
            val nextMidnightMs = localDate.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            val chunkEnd = minOf(endMs, nextMidnightMs)
            result += Triple(cursorStart, chunkEnd, localDate.toString())
            cursorStart = chunkEnd
        }
        return result
    }

    fun filterSessions(sessions: List<PlaySession>, filter: FilterMode): List<PlaySession> {
        return when (filter) {
            FilterMode.ALL -> sessions
            FilterMode.QUEST -> sessions.filter { it.platform == DevicePlatform.QUEST }
            FilterMode.PICO -> sessions.filter { it.platform == DevicePlatform.PICO }
            FilterMode.STREAMING -> sessions.filter { it.category == AppCategory.STREAMING }
        }
    }

    fun computeHeatmapMap(sessions: List<PlaySession>): Map<String, HeatmapDay> {
        return sessions.groupBy { it.localDate }.mapValues { (date, list) ->
            val total = list.sumOf { it.durationMs }
            val streaming = list.filter { it.category == AppCategory.STREAMING }.sumOf { it.durationMs }
            HeatmapDay(
                date = date,
                totalMs = total,
                standaloneMs = total - streaming,
                streamingMs = streaming,
                sessionCount = list.size
            )
        }
    }

    fun computeSummary(
        sessions: List<PlaySession>,
        today: LocalDate = LocalDate.now(),
        windowDays: Int = 182
    ): OverviewSummary {
        val startDate = today.minusDays((windowDays - 1).toLong())
        val startStr = startDate.toString()
        val todayStr = today.toString()
        val weekStartStr = today.minusDays(6).toString()

        val inWindow = sessions.filter { it.localDate >= startStr && it.localDate <= todayStr }
        val heatmap = computeHeatmapMap(inWindow)

        val todayBucket = heatmap[todayStr]
        val last7Ms = heatmap.values
            .filter { it.date >= weekStartStr && it.date <= todayStr }
            .sumOf { it.totalMs }
        val totalMs = inWindow.sumOf { it.durationMs }
        val streamingMs = inWindow
            .filter { it.category == AppCategory.STREAMING }
            .sumOf { it.durationMs }
        val streamingPct = if (totalMs > 0) ((streamingMs * 100.0) / totalMs).toInt() else 0

        var longestStreak = 0
        var running = 0
        for (i in 0 until windowDays) {
            val d = startDate.plusDays(i.toLong()).toString()
            if ((heatmap[d]?.totalMs ?: 0L) > 0L) {
                running++
                if (running > longestStreak) longestStreak = running
            } else {
                running = 0
            }
        }
        var currentStreak = running
        if (currentStreak == 0) {
            var yRunning = 0
            for (i in (windowDays - 2) downTo 0) {
                val d = startDate.plusDays(i.toLong()).toString()
                if ((heatmap[d]?.totalMs ?: 0L) > 0L) yRunning++ else break
            }
            currentStreak = yRunning
        }

        return OverviewSummary(
            todayMs = todayBucket?.totalMs ?: 0L,
            todaySessions = todayBucket?.sessionCount ?: 0,
            last7DaysMs = last7Ms,
            totalMs = totalMs,
            streamingMs = streamingMs,
            streamingSharePct = streamingPct,
            activeDays = heatmap.count { it.value.totalMs > 0L },
            currentStreak = currentStreak,
            longestStreak = longestStreak
        )
    }

    fun computeAppStats(sessions: List<PlaySession>): List<AppStat> {
        return sessions.groupBy { it.packageName }.map { (pkg, list) ->
            val sortedRecent = list.sortedByDescending { it.startTimeMs }
            val latest = sortedRecent.first()
            AppStat(
                packageName = pkg,
                appName = latest.appName,
                category = latest.category,
                totalMs = list.sumOf { it.durationMs },
                questMs = list.filter { it.platform == DevicePlatform.QUEST }.sumOf { it.durationMs },
                picoMs = list.filter { it.platform == DevicePlatform.PICO }.sumOf { it.durationMs },
                sessionCount = list.size,
                lastDate = sortedRecent.maxOf { it.localDate },
                recentSessions = sortedRecent.take(12)
            )
        }.sortedByDescending { it.totalMs }
    }
}
