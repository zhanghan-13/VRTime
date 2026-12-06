package com.vrtime.app.tracking

import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.AppStat
import com.vrtime.app.model.DailyAppGroup
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.FilterMode
import com.vrtime.app.model.GameAlias
import com.vrtime.app.model.GameCatalog
import com.vrtime.app.model.HeatmapDay
import com.vrtime.app.model.LegacyBaseline
import com.vrtime.app.model.LegacySource
import com.vrtime.app.model.OverviewSummary
import com.vrtime.app.model.PlaySession
import com.vrtime.app.model.StreamingCatalog
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

enum class RawEventType {
    FOREGROUND,
    BACKGROUND,
    STOPPED,
    SCREEN_OFF
}

data class RawUsageEvent(
    val packageName: String,
    val timestampMs: Long,
    val type: RawEventType,
    val className: String = ""
)

data class RawDailyBucket(
    val packageName: String,
    val localDate: String,
    val bucketStartMs: Long,
    val lastTimeUsedMs: Long,
    val totalForegroundMs: Long
)

data class RawAggregateTotal(
    val packageName: String,
    val totalForegroundMs: Long
)

/**
 * Pure-Kotlin session aggregation, historical recovery deduplication, and analytics engine.
 */
object SessionAggregator {

    const val DEFAULT_MERGE_GAP_MS = 45_000L
    const val DEFAULT_REST_MERGE_GAP_MS = 5 * 60_000L
    const val MIN_SESSION_DURATION_MS = 10_000L
    const val MIN_HISTORICAL_BASELINE_MS = 60_000L
    const val MAX_LIVE_SESSION_MS = 12L * 3_600_000L

    private data class RawSpan(
        val packageName: String,
        val startMs: Long,
        val endMs: Long,
        val activeDurationMs: Long = endMs - startMs,
        val wakeEpoch: Int = 0,
        val segments: List<Pair<Long, Long>> = listOf(startMs to endMs)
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
        restMergeGapMs: Long = DEFAULT_REST_MERGE_GAP_MS,
        minDurationMs: Long = MIN_SESSION_DURATION_MS,
        closeActiveAtMs: Long? = null
    ): List<PlaySession> {
        if (events.isEmpty()) return emptyList()

        val sorted = events.sortedBy { it.timestampMs }
        val spans = mutableListOf<RawSpan>()

        // Track active packages & their active activity classes so Spatial OS multi-display
        // environments (e.g. PICO 4 Ultra / Horizon OS where Home, VRTime 2D panels, and
        // StreamingGameActivity run concurrently on separate displays) never truncate real VR
        // sessions, AND a delayed ACTIVITY_STOPPED from an earlier Splash/DesktopActivity
        // inside the same package never kills a newly-resumed StreamingGameActivity.
        // Also increment wakeEpoch on SCREEN_OFF so spans before/after headset sleep never merge.
        val activeStarts = linkedMapOf<String, Long>()
        val activeActivities = mutableMapOf<String, MutableSet<String>>()
        val recentlyPaused = mutableMapOf<String, MutableSet<String>>()
        var wakeEpoch = 0

        fun closePackage(pkg: String, endMs: Long) {
            val startMs = activeStarts.remove(pkg) ?: return
            activeActivities.remove(pkg)
            if (endMs > startMs) {
                spans += RawSpan(pkg, startMs, endMs, endMs - startMs, wakeEpoch)
            }
        }

        fun closeAll(endMs: Long) {
            if (activeStarts.isEmpty()) {
                activeActivities.clear()
                recentlyPaused.clear()
                return
            }
            for ((pkg, startMs) in activeStarts.entries) {
                if (endMs > startMs) {
                    spans += RawSpan(pkg, startMs, endMs, endMs - startMs, wakeEpoch)
                }
            }
            activeStarts.clear()
            activeActivities.clear()
            recentlyPaused.clear()
        }

        for (ev in sorted) {
            when (ev.type) {
                RawEventType.SCREEN_OFF -> {
                    closeAll(ev.timestampMs)
                    wakeEpoch++
                }
                RawEventType.FOREGROUND -> {
                    if (StreamingCatalog.shouldIgnorePackage(ev.packageName, customStreamingPackages)) {
                        continue
                    }
                    activeActivities.getOrPut(ev.packageName) { mutableSetOf() }.add(ev.className)
                    activeStarts.putIfAbsent(ev.packageName, ev.timestampMs)
                }
                RawEventType.BACKGROUND -> {
                    if (StreamingCatalog.shouldIgnorePackage(ev.packageName, customStreamingPackages)) {
                        continue
                    }
                    val classes = activeActivities[ev.packageName]
                    if (classes != null) {
                        classes.remove(ev.className)
                        if (ev.className.isNotEmpty()) {
                            recentlyPaused.getOrPut(ev.packageName) { mutableSetOf() }.add(ev.className)
                        }
                        if (classes.isEmpty()) {
                            closePackage(ev.packageName, ev.timestampMs)
                        }
                    } else {
                        closePackage(ev.packageName, ev.timestampMs)
                    }
                }
                RawEventType.STOPPED -> {
                    if (StreamingCatalog.shouldIgnorePackage(ev.packageName, customStreamingPackages)) {
                        continue
                    }
                    // If this activity already emitted ACTIVITY_PAUSED, consume the pending
                    // stop without closing any newer resumed activity in the same package.
                    if (ev.className.isNotEmpty() && recentlyPaused[ev.packageName]?.remove(ev.className) == true) {
                        continue
                    }
                    val classes = activeActivities[ev.packageName]
                    if (classes != null && classes.remove(ev.className) && classes.isEmpty()) {
                        closePackage(ev.packageName, ev.timestampMs)
                    }
                }
            }
        }

        // Capture genuinely live / ongoing VR & streaming sessions when the user opens VRTime
        // on a secondary spatial display while the game/streaming activity stays RESUMED on Display #0.
        if (closeActiveAtMs != null && activeStarts.isNotEmpty()) {
            for ((pkg, startMs) in activeStarts.entries) {
                val liveDur = closeActiveAtMs - startMs
                if (liveDur in 1L..MAX_LIVE_SESSION_MS) {
                    spans += RawSpan(pkg, startMs, closeActiveAtMs, liveDur, wakeEpoch)
                }
            }
            activeStarts.clear()
        }

        if (spans.isEmpty()) return emptyList()

        // Merge brief interruptions per package:
        // 1. Same wakeEpoch with gap <= mergeGapMs (45s): Guardian/system menu blip -> bridge seamlessly.
        // 2. Across SCREEN_OFF with gap <= restMergeGapMs (5m) when BOTH sides are genuine spans
        //    (>= minDurationMs): brief visor-lift/rest break -> coalesce into one continuous session
        //    while keeping exact active segments so screen-off rest time is NEVER added to durationMs!
        val merged = mutableListOf<RawSpan>()
        for ((_, pkgSpans) in spans.groupBy { it.packageName }) {
            val sortedPkgSpans = pkgSpans.sortedBy { it.startMs }
            val pkgMerged = mutableListOf<RawSpan>()
            for (span in sortedPkgSpans) {
                val prev = pkgMerged.lastOrNull()
                val gap = if (prev != null) span.startMs - prev.endMs else Long.MAX_VALUE
                if (prev != null && prev.wakeEpoch == span.wakeEpoch && gap <= mergeGapMs) {
                    val prevSegs = prev.segments.toMutableList()
                    val lastSeg = prevSegs.removeAt(prevSegs.lastIndex)
                    prevSegs += lastSeg.first to maxOf(lastSeg.second, span.endMs)
                    val newEnd = maxOf(prev.endMs, span.endMs)
                    pkgMerged[pkgMerged.lastIndex] = prev.copy(
                        endMs = newEnd,
                        activeDurationMs = prev.activeDurationMs + span.activeDurationMs,
                        segments = prevSegs
                    )
                } else if (prev != null &&
                    gap in 0L..restMergeGapMs &&
                    prev.activeDurationMs >= minDurationMs &&
                    span.activeDurationMs >= minDurationMs
                ) {
                    pkgMerged[pkgMerged.lastIndex] = prev.copy(
                        endMs = maxOf(prev.endMs, span.endMs),
                        activeDurationMs = prev.activeDurationMs + span.activeDurationMs,
                        wakeEpoch = span.wakeEpoch,
                        segments = prev.segments + span.segments
                    )
                } else {
                    pkgMerged += span
                }
            }
            merged += pkgMerged
        }
        merged.sortBy { it.startMs }

        val sessions = mutableListOf<PlaySession>()
        for (span in merged) {
            // Require true foreground active time >= minDurationMs so 1-4s pinned Home panel
            // flashes separated by short pauses never synthesize phantom sessions.
            if (span.activeDurationMs < minDurationMs || span.endMs - span.startMs < minDurationMs) continue
            val isStreaming = StreamingCatalog.isStreamingPackage(span.packageName, customStreamingPackages)
            val resolvedName = appNameResolver(span.packageName)
            val displayName = if (isStreaming) {
                StreamingCatalog.streamingLabelFor(span.packageName, resolvedName)
            } else {
                StreamingCatalog.friendlyAppNameFor(span.packageName, resolvedName)
            }
            val category = if (isStreaming) AppCategory.STREAMING else AppCategory.STANDALONE
            val streamClient = if (isStreaming) displayName else ""

            val splitParts = splitSegmentsAcrossMidnight(span.segments, zoneId)
            for (part in splitParts) {
                if (part.activeMs < minDurationMs) continue
                sessions += PlaySession(
                    sessionId = "$deviceId:${span.packageName}:${part.startMs}",
                    deviceId = deviceId,
                    deviceName = deviceName,
                    platform = platform,
                    packageName = span.packageName,
                    appName = displayName,
                    category = category,
                    startTimeMs = part.startMs,
                    endTimeMs = part.endMs,
                    durationMs = part.activeMs,
                    localDate = part.localDate,
                    streamingClient = streamClient,
                    synced = false
                )
            }
        }
        return sessions
    }

    /**
     * Deduplicates overlapping or NTP-clock-drifted duplicate sessions for the same
     * `(deviceId, packageName)`. Meta Quest / PICO headsets occasionally shift stored
     * UsageEvents wall-clock timestamps by 1~10 seconds after NTP sync or reboot,
     * which would otherwise create a second sessionId for the exact same play span.
     *
     * Returns Pair(sessionsToUpsert, obsoleteSessionIdsToDelete).
     */
    fun reconcileWithExisting(
        existing: List<PlaySession>,
        incoming: List<PlaySession>,
        driftToleranceMs: Long = 15_000L
    ): Pair<List<PlaySession>, List<String>> {
        val toDelete = mutableSetOf<String>()
        val keptByGroup = mutableMapOf<String, MutableList<PlaySession>>()

        // 1. Self-heal any already-stored drifted duplicates in existing DB rows
        for (s in existing.sortedWith(compareByDescending<PlaySession> { it.synced }.thenByDescending { it.durationMs }.thenBy { it.startTimeMs })) {
            if (s.sessionId.startsWith("demo:")) continue
            val groupKey = "${s.deviceId}|${s.packageName}"
            val group = keptByGroup.getOrPut(groupKey) { mutableListOf() }
            val dup = group.firstOrNull { isSamePhysicalSession(it, s, driftToleranceMs) }
            if (dup != null) {
                toDelete += s.sessionId
            } else {
                group += s
            }
        }

        // 2. Match incoming sessions against kept sessions so drifted timestamps reuse the existing sessionId
        // and newly coalesced continuous sessions automatically absorb & remove old fragmented sub-sessions.
        val toUpsert = mutableListOf<PlaySession>()
        for (inc in incoming) {
            val groupKey = "${inc.deviceId}|${inc.packageName}"
            val group = keptByGroup.getOrPut(groupKey) { mutableListOf() }
            val matchedIndices = group.indices.filter { isSamePhysicalSession(group[it], inc, driftToleranceMs) }
            if (matchedIndices.isNotEmpty()) {
                // Prefer exact sessionId match, otherwise earliest startTimeMs
                val primaryIdx = matchedIndices.firstOrNull { group[it].sessionId == inc.sessionId }
                    ?: matchedIndices.minBy { group[it].startTimeMs }
                val cur = group[primaryIdx]
                val extraIndices = matchedIndices.filter { it != primaryIdx }.sortedDescending()
                for (ei in extraIndices) {
                    toDelete += group[ei].sessionId
                    group.removeAt(ei)
                }
                val newPrimaryIdx = group.indexOfFirst { it.sessionId == cur.sessionId }
                val durationGrew = inc.durationMs > cur.durationMs + 1_000L
                val endGrew = inc.endTimeMs > cur.endTimeMs + 1_000L
                val metadataChanged = cur.deviceName != inc.deviceName || cur.appName != inc.appName
                if (durationGrew || endGrew || metadataChanged || extraIndices.isNotEmpty()) {
                    val updated = cur.copy(
                        endTimeMs = maxOf(cur.endTimeMs, inc.endTimeMs),
                        durationMs = if (durationGrew || extraIndices.isNotEmpty()) inc.durationMs else cur.durationMs,
                        appName = inc.appName,
                        deviceName = inc.deviceName,
                        synced = false
                    )
                    if (newPrimaryIdx >= 0) {
                        group[newPrimaryIdx] = updated
                    }
                    toUpsert += updated
                }
            } else {
                group += inc
                toUpsert += inc
            }
        }

        return toUpsert to toDelete.toList()
    }

    private fun isSamePhysicalSession(a: PlaySession, b: PlaySession, driftToleranceMs: Long): Boolean {
        if (a.sessionId == b.sessionId) return true
        if (a.deviceId != b.deviceId || a.packageName != b.packageName) return false
        val startDiff = kotlin.math.abs(a.startTimeMs - b.startTimeMs)
        val durDiff = kotlin.math.abs(a.durationMs - b.durationMs)
        if (startDiff <= driftToleranceMs && durDiff <= driftToleranceMs) return true
        val overlap = minOf(a.endTimeMs, b.endTimeMs) - maxOf(a.startTimeMs, b.startTimeMs)
        val minSpan = minOf(a.endTimeMs - a.startTimeMs, b.endTimeMs - b.startTimeMs).coerceAtLeast(1L)
        return overlap > 0L && overlap.toDouble() / minSpan.toDouble() >= 0.65
    }

    /**
     * Converts retained Android `INTERVAL_DAILY` buckets into daily sessions ONLY for
     * `(packageName, localDate)` pairs that are not already covered by fine-grained events.
     */
    fun buildDailyFallbackSessions(
        dailyBuckets: List<RawDailyBucket>,
        existingDeviceSessions: List<PlaySession>,
        deviceId: String,
        deviceName: String,
        platform: DevicePlatform,
        appNameResolver: (String) -> String,
        customStreamingPackages: Set<String> = emptySet(),
        minDurationMs: Long = MIN_HISTORICAL_BASELINE_MS
    ): List<PlaySession> {
        val coveredKeys = existingDeviceSessions
            .filter { it.deviceId == deviceId && !it.sessionId.startsWith("daily-agg:") }
            .map { "${it.packageName}|${it.localDate}" }
            .toSet()

        val grouped = dailyBuckets
            .filter { it.totalForegroundMs >= minDurationMs }
            .filterNot { StreamingCatalog.shouldIgnorePackage(it.packageName, customStreamingPackages) }
            .groupBy { "${it.packageName}|${it.localDate}" }

        val recovered = mutableListOf<PlaySession>()
        for ((key, list) in grouped) {
            if (key in coveredKeys) continue
            val first = list.first()
            val totalMs = list.sumOf { it.totalForegroundMs }.coerceAtMost(24L * 3_600_000L)
            if (totalMs < minDurationMs) continue

            val endMs = list.maxOf { maxOf(it.lastTimeUsedMs, it.bucketStartMs + totalMs) }
            val startMs = (endMs - totalMs).coerceAtLeast(first.bucketStartMs)
            val isStreaming = StreamingCatalog.isStreamingPackage(first.packageName, customStreamingPackages)
            val resolvedName = appNameResolver(first.packageName)
            val displayName = if (isStreaming) {
                StreamingCatalog.streamingLabelFor(first.packageName, resolvedName)
            } else {
                StreamingCatalog.friendlyAppNameFor(first.packageName, resolvedName)
            }

            recovered += PlaySession(
                sessionId = "daily-agg:$deviceId:${first.packageName}:${first.localDate}",
                deviceId = deviceId,
                deviceName = deviceName,
                platform = platform,
                packageName = first.packageName,
                appName = displayName,
                category = if (isStreaming) AppCategory.STREAMING else AppCategory.STANDALONE,
                startTimeMs = startMs,
                endTimeMs = startMs + totalMs,
                durationMs = totalMs,
                localDate = first.localDate,
                streamingClient = if (isStreaming) displayName else "",
                synced = false
            )
        }
        return recovered
    }

    /**
     * Converts headset `INTERVAL_YEARLY` / `INTERVAL_MONTHLY` OS totals into historical
     * baselines, automatically subtracting already-recorded exact PlaySessions on this
     * device so total playtime is NEVER double-counted.
     */
    fun buildLegacyBaselinesFromAggregates(
        aggregateTotals: List<RawAggregateTotal>,
        allKnownDeviceSessions: List<PlaySession>,
        deviceId: String,
        platform: DevicePlatform,
        appNameResolver: (String) -> String,
        customStreamingPackages: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis()
    ): List<LegacyBaseline> {
        val exactMsByPkg = allKnownDeviceSessions
            .filter { it.deviceId == deviceId && !it.sessionId.startsWith("demo:") }
            .groupBy { it.packageName }
            .mapValues { (_, list) -> list.sumOf { it.durationMs } }

        val baselines = mutableListOf<LegacyBaseline>()
        for (agg in aggregateTotals) {
            if (StreamingCatalog.shouldIgnorePackage(agg.packageName, customStreamingPackages)) continue
            val alreadyCounted = exactMsByPkg[agg.packageName] ?: 0L
            val remainder = agg.totalForegroundMs - alreadyCounted
            if (remainder < MIN_HISTORICAL_BASELINE_MS) continue

            val isStreaming = StreamingCatalog.isStreamingPackage(agg.packageName, customStreamingPackages)
            val resolvedName = appNameResolver(agg.packageName)
            val displayName = if (isStreaming) {
                StreamingCatalog.streamingLabelFor(agg.packageName, resolvedName)
            } else {
                StreamingCatalog.friendlyAppNameFor(agg.packageName, resolvedName)
            }

            baselines += LegacyBaseline(
                baselineId = "headset:$deviceId:${agg.packageName}",
                platform = platform,
                packageName = agg.packageName,
                appName = displayName,
                category = if (isStreaming) AppCategory.STREAMING else AppCategory.STANDALONE,
                durationMs = remainder,
                source = LegacySource.HEADSET_USAGE_STATS,
                note = "头显系统历史存量（已自动扣除精确记录防重复）",
                updatedAtMs = nowMs,
                synced = false
            )
        }
        return baselines.sortedByDescending { it.durationMs }
    }

    private data class DaySplitPart(
        val startMs: Long,
        val endMs: Long,
        val activeMs: Long,
        val localDate: String
    )

    private fun splitSegmentsAcrossMidnight(
        segments: List<Pair<Long, Long>>,
        zoneId: ZoneId
    ): List<DaySplitPart> {
        val byDate = linkedMapOf<String, MutableList<Pair<Long, Long>>>()
        for ((segStart, segEnd) in segments) {
            var cursorStart = segStart
            while (cursorStart < segEnd) {
                val zdt = Instant.ofEpochMilli(cursorStart).atZone(zoneId)
                val localDate = zdt.toLocalDate()
                val nextMidnightMs = localDate.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
                val chunkEnd = minOf(segEnd, nextMidnightMs)
                byDate.getOrPut(localDate.toString()) { mutableListOf() }.add(cursorStart to chunkEnd)
                cursorStart = chunkEnd
            }
        }
        return byDate.map { (dateStr, chunks) ->
            DaySplitPart(
                startMs = chunks.minOf { it.first },
                endMs = chunks.maxOf { it.second },
                activeMs = chunks.sumOf { (it.second - it.first).coerceAtLeast(0L) },
                localDate = dateStr
            )
        }
    }

    /**
     * Identifies headset-side streaming transport sessions (e.g. PICO 互联, Virtual Desktop, Air Link)
     * as opposed to concrete PCVR game sessions imported from SteamVR/PC companion (`platform == PCVR`).
     */
    fun isStreamingTransport(session: PlaySession): Boolean =
        session.category == AppCategory.STREAMING && session.platform != DevicePlatform.PCVR

    fun isStreamingTransportBaseline(baseline: LegacyBaseline): Boolean =
        baseline.category == AppCategory.STREAMING && baseline.platform != DevicePlatform.PCVR

    /**
     * When BOTH headset streaming-transport sessions (e.g. PICO 互联) AND concrete PCVR game sessions
     * (e.g. Arizona Sunshine 2, Red Matter 2 from SteamVR) exist for overlapping time ranges,
     * subtracts the overlapping intervals from the transport session so total VR duration is NEVER
     * double-counted, while preserving any uncovered streaming time (e.g. desktop / non-Steam apps).
     */
    fun effectiveSessionsForTotals(sessions: List<PlaySession>): List<PlaySession> {
        val pcvrIntervals = sessions
            .filter { it.platform == DevicePlatform.PCVR && it.endTimeMs > it.startTimeMs }
            .map { it.startTimeMs to it.endTimeMs }
            .sortedBy { it.first }
        if (pcvrIntervals.isEmpty()) return sessions

        val mergedPcvr = mutableListOf<Pair<Long, Long>>()
        for (iv in pcvrIntervals) {
            val prev = mergedPcvr.lastOrNull()
            if (prev != null && iv.first <= prev.second) {
                mergedPcvr[mergedPcvr.lastIndex] = prev.first to maxOf(prev.second, iv.second)
            } else {
                mergedPcvr += iv
            }
        }

        val out = mutableListOf<PlaySession>()
        for (s in sessions) {
            if (!isStreamingTransport(s)) {
                out += s
                continue
            }
            val spanMs = (s.endTimeMs - s.startTimeMs).coerceAtLeast(1L)
            var overlapMs = 0L
            for ((pStart, pEnd) in mergedPcvr) {
                if (pEnd <= s.startTimeMs) continue
                if (pStart >= s.endTimeMs) break
                overlapMs += (minOf(s.endTimeMs, pEnd) - maxOf(s.startTimeMs, pStart)).coerceAtLeast(0L)
            }
            if (overlapMs <= 0L) {
                out += s
            } else {
                val uncoveredRatio = (1.0 - overlapMs.toDouble() / spanMs.toDouble()).coerceIn(0.0, 1.0)
                val remainingMs = (s.durationMs * uncoveredRatio).toLong()
                // Only keep residual streaming tunnel time if meaningful (>= 60s and >= 25% uncovered)
                if (remainingMs >= 60_000L && uncoveredRatio >= 0.25) {
                    out += s.copy(durationMs = remainingMs)
                }
            }
        }
        return out
    }

    /**
     * Deducts concrete PCVR game totals (exact + baseline) from headset streaming-transport
     * historical baselines (e.g. PICO 互联 22h) so the streaming transport pipe is never
     * double-counted or shown above the real SteamVR games played through it.
     */
    fun effectiveBaselinesForTotals(
        sessions: List<PlaySession>,
        baselines: List<LegacyBaseline>
    ): List<LegacyBaseline> {
        val pcvrGameTotalMs = sessions
            .filter { it.platform == DevicePlatform.PCVR }
            .sumOf { it.durationMs } +
            baselines.filter { it.platform == DevicePlatform.PCVR }.sumOf { it.durationMs }
        if (pcvrGameTotalMs <= 0L) return baselines

        var remainingCreditMs = pcvrGameTotalMs
        val out = mutableListOf<LegacyBaseline>()
        for (b in baselines.sortedByDescending { it.durationMs }) {
            if (!isStreamingTransportBaseline(b)) {
                out += b
            } else {
                val deducted = minOf(b.durationMs, remainingCreditMs)
                remainingCreditMs -= deducted
                val left = b.durationMs - deducted
                if (left >= MIN_HISTORICAL_BASELINE_MS) {
                    out += b.copy(durationMs = left)
                }
            }
        }
        return out
    }

    fun filterSessions(sessions: List<PlaySession>, filter: FilterMode): List<PlaySession> {
        return when (filter) {
            FilterMode.ALL -> sessions
            FilterMode.QUEST -> sessions.filter { it.platform == DevicePlatform.QUEST }
            FilterMode.PICO -> sessions.filter { it.platform == DevicePlatform.PICO }
            FilterMode.STREAMING -> sessions.filter { it.category == AppCategory.STREAMING }
        }
    }

    fun filterBaselines(baselines: List<LegacyBaseline>, filter: FilterMode): List<LegacyBaseline> {
        return when (filter) {
            FilterMode.ALL -> baselines
            FilterMode.QUEST -> baselines.filter { it.platform == DevicePlatform.QUEST }
            FilterMode.PICO -> baselines.filter { it.platform == DevicePlatform.PICO }
            FilterMode.STREAMING -> baselines.filter { it.category == AppCategory.STREAMING }
        }
    }

    fun computeHeatmapMap(sessions: List<PlaySession>): Map<String, HeatmapDay> {
        val effective = effectiveSessionsForTotals(sessions)
        return effective.groupBy { it.localDate }.mapValues { (date, list) ->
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
        baselines: List<LegacyBaseline> = emptyList(),
        today: LocalDate = LocalDate.now(),
        windowDays: Int = 182
    ): OverviewSummary {
        val startDate = today.minusDays((windowDays - 1).toLong())
        val startStr = startDate.toString()
        val todayStr = today.toString()
        val weekStartStr = today.minusDays(6).toString()

        val effectiveSessions = effectiveSessionsForTotals(sessions)
        val inWindow = effectiveSessions.filter { it.localDate >= startStr && it.localDate <= todayStr }
        val heatmap = computeHeatmapMap(inWindow)

        val todayBucket = heatmap[todayStr]
        val last7Ms = heatmap.values
            .filter { it.date >= weekStartStr && it.date <= todayStr }
            .sumOf { it.totalMs }
        val exactWindowMs = inWindow.sumOf { it.durationMs }
        val allExactMs = effectiveSessions.sumOf { it.durationMs }

        // Avoid double-counting headset streaming-transport historical baselines (e.g. PICO 互联 22h)
        // on top of concrete PCVR game totals (SteamVR games played through that streaming client).
        val pcvrGameTotalMs = effectiveSessions
            .filter { it.platform == DevicePlatform.PCVR }
            .sumOf { it.durationMs } +
            baselines.filter { it.platform == DevicePlatform.PCVR }.sumOf { it.durationMs }
        val transportBaselineMs = baselines
            .filter { isStreamingTransportBaseline(it) }
            .sumOf { it.durationMs }
        val nonTransportBaselineMs = baselines
            .filterNot { isStreamingTransportBaseline(it) }
            .sumOf { it.durationMs }
        val effectiveTransportBaselineMs = (transportBaselineMs - pcvrGameTotalMs).coerceAtLeast(0L)
        val legacyMs = nonTransportBaselineMs + effectiveTransportBaselineMs
        val lifetimeTotalMs = allExactMs + legacyMs

        val exactStreamMs = effectiveSessions
            .filter { it.category == AppCategory.STREAMING }
            .sumOf { it.durationMs }
        val nonTransportLegacyStreamMs = baselines
            .filter { !isStreamingTransportBaseline(it) && it.category == AppCategory.STREAMING }
            .sumOf { it.durationMs }
        val streamingMs = exactStreamMs + nonTransportLegacyStreamMs + effectiveTransportBaselineMs
        val streamingPct = if (lifetimeTotalMs > 0) ((streamingMs * 100.0) / lifetimeTotalMs).toInt() else 0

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
            exactWindowMs = exactWindowMs,
            legacyMs = legacyMs,
            totalMs = lifetimeTotalMs,
            streamingMs = streamingMs,
            streamingSharePct = streamingPct,
            activeDays = heatmap.count { it.value.totalMs > 0L },
            currentStreak = currentStreak,
            longestStreak = longestStreak
        )
    }

    fun computeAppStats(
        sessions: List<PlaySession>,
        baselines: List<LegacyBaseline> = emptyList(),
        customAliases: Map<String, GameAlias> = emptyMap()
    ): List<AppStat> {
        val effectiveSessions = effectiveSessionsForTotals(sessions)
        val effectiveBaselines = effectiveBaselinesForTotals(effectiveSessions, baselines)
        val titleToCanonical = mutableMapOf<String, Pair<String, String>>()
        val sessionsByCanonical = linkedMapOf<String, MutableList<PlaySession>>()
        val baselinesByCanonical = linkedMapOf<String, MutableList<LegacyBaseline>>()
        val canonicalNames = mutableMapOf<String, String>()
        val canonicalPackages = linkedMapOf<String, LinkedHashSet<String>>()
        val customMergedIds = mutableSetOf<String>()

        fun resolveGroup(pkg: String, appName: String): String {
            val resolved = GameCatalog.resolve(pkg, appName, customAliases)
            val norm = GameCatalog.normalizeTitleKey(resolved.displayName)
            val cid: String
            val displayName: String
            if (resolved.canonicalId.startsWith("pkg:") && norm.length >= 3 && titleToCanonical.containsKey(norm)) {
                val existing = titleToCanonical.getValue(norm)
                cid = existing.first
                displayName = existing.second
            } else {
                cid = resolved.canonicalId
                displayName = resolved.displayName
                if (norm.length >= 3 && !titleToCanonical.containsKey(norm)) {
                    titleToCanonical[norm] = cid to displayName
                }
            }
            canonicalNames.putIfAbsent(cid, displayName)
            canonicalPackages.getOrPut(cid) { linkedSetOf() }.add(pkg)
            if (resolved.isCustomAlias) customMergedIds += cid
            return cid
        }

        for (s in effectiveSessions) {
            val cid = resolveGroup(s.packageName, s.appName)
            sessionsByCanonical.getOrPut(cid) { mutableListOf() }.add(s)
        }
        for (b in effectiveBaselines) {
            val cid = resolveGroup(b.packageName, b.appName)
            baselinesByCanonical.getOrPut(cid) { mutableListOf() }.add(b)
        }

        val allIds = sessionsByCanonical.keys + baselinesByCanonical.keys
        return allIds.map { cid ->
            val sList = sessionsByCanonical[cid].orEmpty().sortedByDescending { it.startTimeMs }
            val bList = baselinesByCanonical[cid].orEmpty().sortedByDescending { it.durationMs }
            val pkgs = canonicalPackages[cid]?.toList().orEmpty()
            val primaryPkg = pkgs.firstOrNull() ?: cid

            val exactMs = sList.sumOf { it.durationMs }
            val legacyMs = bList.sumOf { it.durationMs }
            val displayName = canonicalNames[cid] ?: sList.firstOrNull()?.appName ?: bList.firstOrNull()?.appName ?: primaryPkg

            val streamMs = sList.filter { it.category == AppCategory.STREAMING }.sumOf { it.durationMs } +
                bList.filter { it.category == AppCategory.STREAMING }.sumOf { it.durationMs }
            val standaloneMs = (exactMs + legacyMs) - streamMs
            val category = if (streamMs > 0L && standaloneMs <= 0L) AppCategory.STREAMING else AppCategory.STANDALONE

            val questMs = sList.filter { it.platform == DevicePlatform.QUEST }.sumOf { it.durationMs } +
                bList.filter { it.platform == DevicePlatform.QUEST }.sumOf { it.durationMs }
            val picoMs = sList.filter { it.platform == DevicePlatform.PICO }.sumOf { it.durationMs } +
                bList.filter { it.platform == DevicePlatform.PICO }.sumOf { it.durationMs }
            val pcvrMs = sList.filter { it.platform == DevicePlatform.PCVR }.sumOf { it.durationMs } +
                bList.filter { it.platform == DevicePlatform.PCVR }.sumOf { it.durationMs }
            val androidMs = sList.filter { it.platform == DevicePlatform.ANDROID }.sumOf { it.durationMs } +
                bList.filter { it.platform == DevicePlatform.ANDROID }.sumOf { it.durationMs }
            val platformCount = listOf(questMs, picoMs, pcvrMs, androidMs).count { it > 0L }

            AppStat(
                canonicalId = cid,
                packageName = primaryPkg,
                packages = pkgs,
                appName = displayName,
                category = category,
                exactMs = exactMs,
                legacyMs = legacyMs,
                totalMs = exactMs + legacyMs,
                questMs = questMs,
                picoMs = picoMs,
                pcvrMs = pcvrMs,
                androidMs = androidMs,
                platformCount = platformCount,
                sessionCount = sList.size,
                lastDate = sList.maxOfOrNull { it.localDate } ?: "历史存量",
                recentSessions = sList.take(12),
                baselines = bList,
                isCustomMerged = cid in customMergedIds
            )
        }.sortedByDescending { it.totalMs }
    }

    /**
     * Groups a single day's sessions by canonical game/app (matching [computeAppStats]) and
     * ranks them by that day's total duration descending, while keeping each group's individual
     * time-range sessions ordered chronologically (`startTimeMs ASC`) for inline expansion.
     */
    fun groupDaySessions(
        sessions: List<PlaySession>,
        customAliases: Map<String, GameAlias> = emptyMap()
    ): List<DailyAppGroup> {
        if (sessions.isEmpty()) return emptyList()
        val effective = effectiveSessionsForTotals(sessions)
        val titleToCanonical = mutableMapOf<String, Pair<String, String>>()
        val byCanonical = linkedMapOf<String, MutableList<PlaySession>>()
        val names = mutableMapOf<String, String>()

        for (s in effective) {
            val resolved = GameCatalog.resolve(s.packageName, s.appName, customAliases)
            val norm = GameCatalog.normalizeTitleKey(resolved.displayName)
            val cid: String
            val displayName: String
            if (resolved.canonicalId.startsWith("pkg:") && norm.length >= 3 && titleToCanonical.containsKey(norm)) {
                val existing = titleToCanonical.getValue(norm)
                cid = existing.first
                displayName = existing.second
            } else {
                cid = resolved.canonicalId
                displayName = resolved.displayName
                if (norm.length >= 3 && !titleToCanonical.containsKey(norm)) {
                    titleToCanonical[norm] = cid to displayName
                }
            }
            names.putIfAbsent(cid, displayName)
            byCanonical.getOrPut(cid) { mutableListOf() }.add(s)
        }

        return byCanonical.map { (cid, list) ->
            val sortedSessions = list.sortedBy { it.startTimeMs }
            val totalMs = sortedSessions.sumOf { it.durationMs }
            val streamingMs = sortedSessions
                .filter { it.category == AppCategory.STREAMING }
                .sumOf { it.durationMs }
            val questMs = sortedSessions
                .filter { it.platform == DevicePlatform.QUEST }
                .sumOf { it.durationMs }
            val picoMs = sortedSessions
                .filter { it.platform == DevicePlatform.PICO }
                .sumOf { it.durationMs }
            val pcvrMs = sortedSessions
                .filter { it.platform == DevicePlatform.PCVR }
                .sumOf { it.durationMs }
            val androidMs = sortedSessions
                .filter { it.platform == DevicePlatform.ANDROID }
                .sumOf { it.durationMs }
            val platformCount = listOf(questMs, picoMs, pcvrMs, androidMs).count { it > 0L }
            val category = if (streamingMs > 0L && streamingMs >= totalMs) {
                AppCategory.STREAMING
            } else {
                AppCategory.STANDALONE
            }
            val dominant = sortedSessions.maxByOrNull { it.durationMs } ?: sortedSessions.first()
            DailyAppGroup(
                canonicalId = cid,
                appName = names[cid] ?: dominant.appName,
                category = category,
                totalMs = totalMs,
                streamingMs = streamingMs,
                questMs = questMs,
                picoMs = picoMs,
                pcvrMs = pcvrMs,
                androidMs = androidMs,
                platformCount = platformCount,
                primaryPlatform = dominant.platform,
                primaryDeviceName = dominant.deviceName,
                sessions = sortedSessions
            )
        }.sortedByDescending { it.totalMs }
    }
}
