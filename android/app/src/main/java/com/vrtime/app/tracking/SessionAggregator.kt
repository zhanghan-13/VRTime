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
import com.vrtime.app.model.SyncConfig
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
    val totalForegroundMs: Long,
    val coveredFromMs: Long = 0L,
    val coveredUntilMs: Long = Long.MAX_VALUE
)

data class HistoricalScanResult(
    val recentSessions: List<PlaySession> = emptyList(),
    val dailyFallbackSessions: List<PlaySession> = emptyList(),
    val legacyBaselines: List<LegacyBaseline> = emptyList(),
    val obsoleteBaselineIds: List<String> = emptyList(),
    val baselinesToUpsert: List<LegacyBaseline> = emptyList(),
    val sessionsToUpsert: List<PlaySession> = emptyList(),
    val obsoleteSessionIds: List<String> = emptyList(),
    val scanCompleted: Boolean = false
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
                return
            }
            for ((pkg, startMs) in activeStarts.entries) {
                if (endMs > startMs) {
                    spans += RawSpan(pkg, startMs, endMs, endMs - startMs, wakeEpoch)
                }
            }
            activeStarts.clear()
            activeActivities.clear()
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
                    // PAUSED already removed this class, so a late STOP from a different
                    // activity is harmless. A resumed class must accept its next STOP.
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
                } else if (prev != null && prev.wakeEpoch != span.wakeEpoch &&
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
                // Apply the minimum to the entire session. Midnight can split it into two short parts.
                if (part.activeMs <= 0L) continue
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

    private data class AppDay(val deviceId: String, val packageName: String, val localDate: String)

    private val PlaySession.appDay get() = AppDay(deviceId, packageName, localDate)
    private val PlaySession.isDaily get() = sessionId.startsWith("daily-agg:")

    /**
     * Only reconcile the device, package and day for which the collector has new evidence.
     * A daily bucket is an amount of time, not a physical session with a known start.
     */
    fun reconcileWithExisting(
        existing: List<PlaySession>,
        incoming: List<PlaySession>,
        driftToleranceMs: Long = 15_000L
    ): Pair<List<PlaySession>, List<String>> {
        if (incoming.isEmpty()) return emptyList<PlaySession>() to emptyList()
        val updates = incoming.filterNot { it.deleted }.groupBy { it.appDay }
        val previous = existing.filter { !it.deleted && it.appDay in updates }.groupBy { it.appDay }
        val changed = mutableListOf<PlaySession>()
        val removed = mutableListOf<String>()
        for ((day, fresh) in updates) {
            val stored = previous[day].orEmpty()
            val oldById = stored.associateBy { it.sessionId }
            val exact = mutableListOf<PlaySession>()
            val oldExact = stored.filterNot { it.isDaily }
            // Retain the longest known copy if two clocks produced different IDs.
            for (row in oldExact.sortedWith(
                compareByDescending<PlaySession> { it.durationMs }.thenByDescending { it.synced }.thenBy { it.startTimeMs }
            )) {
                if (exact.none { isSamePhysicalSession(it, row, driftToleranceMs) }) exact += row
            }
            for (inc in fresh.filterNot { it.isDaily }) {
                val matches = exact.filter { isSamePhysicalSession(it, inc, driftToleranceMs) }
                val cur = matches.firstOrNull { it.sessionId == inc.sessionId } ?: matches.minByOrNull { it.startTimeMs }
                if (cur == null) {
                    exact += inc
                    continue
                }
                exact.removeAll(matches.toSet())
                // The same event ID may now have an actual STOP instead of the estimated live end.
                // A shorter, different-ID fragment at the edge of the lookback must not truncate it.
                val useIncoming = cur.sessionId == inc.sessionId || matches.size > 1 || inc.durationMs > cur.durationMs
                exact += cur.copy(
                    startTimeMs = if (useIncoming) inc.startTimeMs else cur.startTimeMs,
                    endTimeMs = if (useIncoming) inc.endTimeMs else cur.endTimeMs,
                    durationMs = if (useIncoming) inc.durationMs else cur.durationMs,
                    deviceName = inc.deviceName,
                    platform = inc.platform,
                    appName = inc.appName,
                    category = inc.category,
                    streamingClient = inc.streamingClient
                )
            }

            val daily = fresh.lastOrNull { it.isDaily } ?: stored.firstOrNull { it.isDaily }?.let { old ->
                // Only late-arriving activity before the bucket's last use consumes its balance.
                // A new game played later today must increase the day's total.
                val before = oldExact.sumOf { it.durationWithin(0, old.endTimeMs) }
                val after = exact.sumOf { it.durationWithin(0, old.endTimeMs) }
                val remaining = old.durationMs - (after - before).coerceAtLeast(0L)
                if (remaining <= 0L) null else old.copy(
                    startTimeMs = old.endTimeMs - remaining,
                    durationMs = remaining
                )
            }
            val rows = if (daily == null) exact else exact + daily
            val keptIds = rows.mapTo(mutableSetOf()) { it.sessionId }
            removed += oldById.keys - keptIds
            changed += rows.filter { oldById[it.sessionId] != it }.map { it.copy(synced = false) }
        }
        return changed to removed
    }

    private fun isSamePhysicalSession(a: PlaySession, b: PlaySession, driftToleranceMs: Long): Boolean {
        if (a.sessionId == b.sessionId) return true
        val overlap = minOf(a.endTimeMs, b.endTimeMs) - maxOf(a.startTimeMs, b.startTimeMs)
        if (overlap <= 0L) return false
        val startDiff = kotlin.math.abs(a.startTimeMs - b.startTimeMs)
        val durDiff = kotlin.math.abs(a.durationMs - b.durationMs)
        if (startDiff <= driftToleranceMs && durDiff <= driftToleranceMs) return true
        val minSpan = minOf(a.endTimeMs - a.startTimeMs, b.endTimeMs - b.startTimeMs).coerceAtLeast(1L)
        return overlap.toDouble() / minSpan.toDouble() >= 0.65
    }

    /** Prorate only a session straddling a bucket boundary, preserving excluded rest time. */
    private fun PlaySession.durationWithin(fromMs: Long, untilMs: Long): Long {
        if (startTimeMs >= untilMs || endTimeMs <= fromMs) return 0L
        if (startTimeMs >= fromMs && endTimeMs <= untilMs) return durationMs
        val overlap = minOf(endTimeMs, untilMs) - maxOf(startTimeMs, fromMs)
        return (durationMs.toDouble() * overlap / (endTimeMs - startTimeMs).coerceAtLeast(1L)).toLong()
    }

    /** Return just the portion of each day not accounted for by exact events. */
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
        val known = existingDeviceSessions.filter { it.deviceId == deviceId && !it.isDaily && !it.deleted }
            .groupBy { it.appDay }
        val grouped = dailyBuckets
            .filter { it.totalForegroundMs > 0L }
            .filterNot { StreamingCatalog.shouldIgnorePackage(it.packageName, customStreamingPackages) }
            .groupBy { AppDay(deviceId, it.packageName, it.localDate) }

        return grouped.mapNotNull { (day, list) ->
            val totalMs = list.sumOf { it.totalForegroundMs }.coerceAtMost(24L * 3_600_000L)
            val startMs = list.minOf { it.bucketStartMs }
            val endMs = maxOf(list.maxOf { it.lastTimeUsedMs }, startMs + totalMs)
            // UsageEvents can be newer than the daily snapshot. Later play must survive
            // both a recent refresh and a full scan of the same stale snapshot.
            val remainder = totalMs - known[day].orEmpty().sumOf { it.durationWithin(startMs, endMs) }
            if (totalMs < minDurationMs || remainder <= 0L) return@mapNotNull null
            val streaming = StreamingCatalog.isStreamingPackage(day.packageName, customStreamingPackages)
            val label = resolveLabel(day.packageName, appNameResolver, streaming)
            PlaySession(
                sessionId = "daily-agg:$deviceId:${day.packageName}:${day.localDate}",
                deviceId = deviceId,
                deviceName = deviceName,
                platform = platform,
                packageName = day.packageName,
                appName = label,
                category = if (streaming) AppCategory.STREAMING else AppCategory.STANDALONE,
                startTimeMs = endMs - remainder,
                endTimeMs = endMs,
                durationMs = remainder,
                localDate = day.localDate,
                streamingClient = if (streaming) label else ""
            )
        }
    }

    private fun resolveLabel(pkg: String, resolver: (String) -> String, streaming: Boolean): String {
        val name = resolver(pkg)
        return if (streaming) StreamingCatalog.streamingLabelFor(pkg, name)
        else StreamingCatalog.friendlyAppNameFor(pkg, name)
    }

    /** Compare month and year totals only where they describe the same period. */
    internal fun selectAggregateTotals(
        monthly: List<RawAggregateTotal>,
        yearly: List<RawAggregateTotal>
    ): List<RawAggregateTotal> {
        val byPackage = (monthly.map { it to false } + yearly.map { it to true })
            .groupBy { it.first.packageName }
        return buildList {
            for (rows in byPackage.values) {
                val sorted = rows.sortedBy { it.first.coveredFromMs }
                var index = 0
                while (index < sorted.size) {
                    val months = mutableListOf<RawAggregateTotal>()
                    val years = mutableListOf<RawAggregateTotal>()
                    var until = sorted[index].first.coveredUntilMs
                    do {
                        val (bucket, annual) = sorted[index++]
                        until = maxOf(until, bucket.coveredUntilMs)
                        if (annual) years += bucket else months += bucket
                    } while (index < sorted.size && sorted[index].first.coveredFromMs < until)
                    addAll(if (years.sumOf { it.totalForegroundMs } >= months.sumOf { it.totalForegroundMs }) years else months)
                }
            }
        }
    }

    fun buildLegacyBaselinesFromAggregates(
        aggregateTotals: List<RawAggregateTotal>,
        allKnownDeviceSessions: List<PlaySession>,
        deviceId: String,
        platform: DevicePlatform,
        appNameResolver: (String) -> String,
        customStreamingPackages: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis()
    ): List<LegacyBaseline> {
        val known = allKnownDeviceSessions.filter { it.deviceId == deviceId && !it.deleted }.groupBy { it.packageName }
        return aggregateTotals.mapNotNull { agg ->
            val pkg = agg.packageName
            if (StreamingCatalog.shouldIgnorePackage(pkg, customStreamingPackages)) return@mapNotNull null
            val accounted = known[pkg].orEmpty().sumOf { it.durationWithin(agg.coveredFromMs, agg.coveredUntilMs) }
            val remainder = agg.totalForegroundMs - accounted
            if (remainder < MIN_HISTORICAL_BASELINE_MS) return@mapNotNull null
            val streaming = StreamingCatalog.isStreamingPackage(pkg, customStreamingPackages)
            val suffix = if (agg.coveredFromMs > 0L) ":${agg.coveredFromMs}" else ""
            LegacyBaseline(
                baselineId = "headset:$deviceId:$pkg$suffix",
                platform = platform,
                packageName = pkg,
                appName = resolveLabel(pkg, appNameResolver, streaming),
                category = if (streaming) AppCategory.STREAMING else AppCategory.STANDALONE,
                durationMs = remainder,
                source = LegacySource.HEADSET_USAGE_STATS,
                note = "头显系统历史存量（已扣除同期记录）",
                updatedAtMs = nowMs,
                cumulativeMs = agg.totalForegroundMs,
                coveredFromMs = agg.coveredFromMs,
                coveredUntilMs = minOf(agg.coveredUntilMs, nowMs)
            )
        }.sortedByDescending { it.durationMs }
    }

    /**
     * Plan a single transaction from the same snapshot for both a history scan and a recent refresh.
     * Recalculate in order: physical sessions, daily balances, then month/year balances.
     */
    fun reconcileHeadsetHistory(
        config: SyncConfig,
        existingDeviceSessions: List<PlaySession>,
        existingDeviceBaselines: List<LegacyBaseline>,
        recentSessions: List<PlaySession>,
        dailyBuckets: List<RawDailyBucket> = emptyList(),
        aggregateTotals: List<RawAggregateTotal> = emptyList(),
        appNameResolver: (String) -> String = { it },
        nowMs: Long = System.currentTimeMillis(),
        recheckBaselines: Boolean = false
    ): HistoricalScanResult {
        val device = config.deviceId
        val previous = existingDeviceSessions.filter { !it.deleted && it.deviceId == device }.associateBy { it.sessionId }
        val current = previous.toMutableMap()
        val recent = recentSessions.filter {
            it.deviceId == device && !it.deleted && it.startTimeMs >= config.collectFromMs
        }
        val (changed, removed) = reconcileWithExisting(previous.values.toList(), recent)
        removed.forEach(current::remove)
        for (row in changed) current[row.sessionId] = row

        val eligibleDays = dailyBuckets.filter {
            it.bucketStartMs >= config.collectFromMs && it.totalForegroundMs > 0L &&
                !StreamingCatalog.shouldIgnorePackage(it.packageName, config.customStreamingPackages)
        }
        val daily = buildDailyFallbackSessions(
            eligibleDays, current.values.toList(), device, config.deviceName, config.platform,
            appNameResolver, config.customStreamingPackages
        )
        // Missing OS data is not evidence of deletion. Only replace days actually returned.
        for (bucket in eligibleDays) {
            current.remove("daily-agg:$device:${bucket.packageName}:${bucket.localDate}")
        }
        for (row in daily) {
            val old = previous[row.sessionId]
            current[row.sessionId] = row.copy(revision = old?.revision ?: 0L, synced = old?.synced ?: false)
        }
        val sessionChanges = current.values.filter { it != previous[it.sessionId] }.map { it.copy(synced = false) }
        val sessionDeletes = previous.keys - current.keys
        val affected = sessionChanges.mapTo(mutableSetOf()) { it.packageName }
        sessionDeletes.mapNotNullTo(affected) { previous[it]?.packageName }
        val scanned = aggregateTotals.filter {
            it.totalForegroundMs > 0L && it.coveredFromMs >= config.collectFromMs && it.coveredUntilMs > it.coveredFromMs &&
                !StreamingCatalog.shouldIgnorePackage(it.packageName, config.customStreamingPackages)
        }.groupBy { it.packageName }
        affected += scanned.keys

        val oldBaselines = existingDeviceBaselines.filter {
            !it.deleted && it.source == LegacySource.HEADSET_USAGE_STATS && (recheckBaselines || it.packageName in affected) &&
                it.baselineId.startsWith("headset:$device:")
        }.associateBy { it.baselineId }
        val totals = scanned.values.flatten().toMutableList()
        // Retain archived buckets outside the OS retention window and re-evaluate them when
        // backfilled events arrive. Never subtract this year's sessions from a previous year.
        val preserved = mutableListOf<LegacyBaseline>()
        for (old in oldBaselines.values) {
            val fresh = scanned[old.packageName].orEmpty()
            if (old.cumulativeMs > 0L && old.coveredUntilMs > old.coveredFromMs) {
                val overlap = fresh.filter { it.coveredFromMs < old.coveredUntilMs && it.coveredUntilMs > old.coveredFromMs }
                if (overlap.isEmpty()) {
                    totals += RawAggregateTotal(old.packageName, old.cumulativeMs, old.coveredFromMs, old.coveredUntilMs)
                } else if (overlap.all { it.coveredFromMs >= old.coveredFromMs && it.coveredUntilMs < old.coveredUntilMs } &&
                    overlap.sumOf { it.totalForegroundMs } <= old.cumulativeMs
                ) {
                    // A partial set of older months cannot tell us how much of the remaining
                    // year belongs before or after it. Keep the enclosing snapshot and deduct
                    // all recovered activity from that one total, without stacking the months.
                    totals.removeAll(overlap.toSet())
                    totals += RawAggregateTotal(old.packageName, old.cumulativeMs, old.coveredFromMs, old.coveredUntilMs)
                } else {
                    // An annual bucket can disappear while later monthly buckets remain.
                    // Preserve the unrepresented prefix instead of losing the entire year.
                    val boundary = overlap.minOf { it.coveredFromMs }
                    val prefixMs = minOf(
                        boundary - old.coveredFromMs,
                        old.cumulativeMs - overlap.sumOf { it.totalForegroundMs }
                    )
                    if (prefixMs >= MIN_HISTORICAL_BASELINE_MS) {
                        totals += RawAggregateTotal(old.packageName, prefixMs, old.coveredFromMs, boundary)
                    }
                }
            } else if (fresh.isEmpty()) {
                preserved += old
            } else {
                // v1 stored a single remainder with no coverage dates. Preserve any hours
                // that cannot be represented by the current buckets, without stacking both.
                val earliest = fresh.minOf { it.coveredFromMs }
                val outside = if (old.updatedAtMs < earliest) old.durationMs
                    else old.durationMs - fresh.sumOf { it.totalForegroundMs }
                if (outside >= MIN_HISTORICAL_BASELINE_MS && earliest > 0L) {
                    val accounted = current.values.filter { it.packageName == old.packageName }
                        .sumOf { it.durationWithin(0L, earliest) }
                    totals += RawAggregateTotal(old.packageName, outside + accounted, 0L, earliest)
                }
            }
        }
        val names = oldBaselines.values.associate { it.packageName to it.appName }
        val computed = buildLegacyBaselinesFromAggregates(
            totals, current.values.toList(), device, config.platform,
            { pkg -> if (pkg in scanned) appNameResolver(pkg) else names[pkg] ?: pkg },
            config.customStreamingPackages, nowMs
        )
        // Explicit user removals retain the deleted positive amount. Fully consumed
        // balances have zero duration and can be regenerated by newer OS snapshots.
        val dismissed = existingDeviceBaselines.asSequence()
            .filter { it.deleted && it.durationMs > 0L && it.source == LegacySource.HEADSET_USAGE_STATS }
            .map { it.baselineId }.toSet()
        val effective = (computed + preserved).filterNot { it.baselineId in dismissed }.map { row ->
            val old = oldBaselines[row.baselineId] ?: return@map row
            val candidate = row.copy(revision = old.revision, updatedAtMs = old.updatedAtMs, synced = old.synced)
            if (candidate == old) old else candidate.copy(updatedAtMs = nowMs, synced = false)
        }
        return HistoricalScanResult(
            recentSessions = recent,
            dailyFallbackSessions = daily,
            legacyBaselines = effective,
            obsoleteBaselineIds = (oldBaselines.keys - effective.map { it.baselineId }.toSet()).toList(),
            baselinesToUpsert = effective.filter { it != oldBaselines[it.baselineId] },
            sessionsToUpsert = sessionChanges,
            obsoleteSessionIds = sessionDeletes.toList(),
            scanCompleted = recent.isNotEmpty() || daily.isNotEmpty() || scanned.isNotEmpty()
        )
    }

    /** Rebuild Steam balances from an imported snapshot, even if the JSON already deducted some logs. */
    fun reconcileSteamBaselines(
        sessions: List<PlaySession>,
        baselines: List<LegacyBaseline>
    ): List<LegacyBaseline> {
        val pcvr = sessions.filter { !it.deleted && it.platform == DevicePlatform.PCVR }
            .distinctBy { it.sessionId }
            .groupBy { it.packageName }
        return baselines.map { baseline ->
            if (baseline.deleted || baseline.source != LegacySource.STEAM_IMPORT ||
                baseline.cumulativeMs <= 0L || baseline.coveredUntilMs <= baseline.coveredFromMs
            ) return@map baseline
            val covered = pcvr[baseline.packageName].orEmpty().sumOf { session ->
                val from = maxOf(session.startTimeMs, baseline.coveredFromMs)
                val until = minOf(session.endTimeMs, baseline.coveredUntilMs)
                minOf(session.durationMs, (until - from).coerceAtLeast(0L))
            }
            baseline.copy(durationMs = (baseline.cumulativeMs - covered).coerceAtLeast(0L))
        }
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
     * When concrete PCVR game sessions (`platform == PCVR`, e.g. from SteamVR auto-sync) exist
     * for the account, headset-side streaming transport connectors (PICO 互联, Virtual Desktop,
     * Steam Link, Air Link, ALVR) are pure transport pipes that duplicate SteamVR playtime —
     * excluding them completely prevents both double-counting and residual desktop/lobby noise
     * across ALL platform tabs (`ALL`, `PICO`, `QUEST`, `STREAMING`).
     *
     * Pure headset-only users (without PCVR sessions) keep tracking streaming
     * clients normally so they still see their PCVR streaming duration.
     */
    fun effectiveSessionsForTotals(
        sessions: List<PlaySession>,
        suppressStreamingTransport: Boolean = false
    ): List<PlaySession> {
        val hasPcvrSessions = suppressStreamingTransport ||
            sessions.any { !it.deleted && it.platform == DevicePlatform.PCVR }
        return sessions.filterNot { it.deleted || (hasPcvrSessions && isStreamingTransport(it)) }
    }

    /**
     * Excludes headset streaming-transport historical baselines (e.g. PICO 互联 22h) whenever
     * concrete PCVR game tracking is active; when only PCVR baselines exist (without PCVR
     * sessions yet), deducts covered hours so transport baselines never double-count.
     */
    fun effectiveBaselinesForTotals(
        sessions: List<PlaySession>,
        baselines: List<LegacyBaseline>,
        suppressStreamingTransport: Boolean = false
    ): List<LegacyBaseline> {
        val hasPcvrSessions = suppressStreamingTransport ||
            sessions.any { !it.deleted && it.platform == DevicePlatform.PCVR }
        val visible = baselines.filter { !it.deleted && it.durationMs > 0L }
        if (hasPcvrSessions) {
            return visible.filterNot { isStreamingTransportBaseline(it) }
        }
        val pcvrBaselineTotalMs = visible
            .filter { it.platform == DevicePlatform.PCVR }
            .sumOf { it.durationMs }
        if (pcvrBaselineTotalMs <= 0L) return visible

        var remainingCreditMs = pcvrBaselineTotalMs
        val out = mutableListOf<LegacyBaseline>()
        for (b in visible.sortedWith(compareByDescending<LegacyBaseline> { it.durationMs }.thenBy { it.baselineId })) {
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
        windowDays: Int = 182,
        preprocessed: Boolean = false
    ): OverviewSummary {
        val startDate = today.minusDays((windowDays - 1).toLong())
        val startStr = startDate.toString()
        val todayStr = today.toString()
        val weekStartStr = today.minusDays(6).toString()

        val effectiveSessions = if (preprocessed) sessions else effectiveSessionsForTotals(sessions)
        val effectiveBaselines = if (preprocessed) baselines else effectiveBaselinesForTotals(effectiveSessions, baselines)
        val inWindow = effectiveSessions.filter { it.localDate >= startStr && it.localDate <= todayStr }
        val heatmap = computeHeatmapMap(inWindow)

        val todayBucket = heatmap[todayStr]
        val last7Ms = heatmap.values
            .filter { it.date >= weekStartStr && it.date <= todayStr }
            .sumOf { it.totalMs }
        val exactWindowMs = inWindow.sumOf { it.durationMs }
        val allExactMs = effectiveSessions.sumOf { it.durationMs }

        val legacyMs = effectiveBaselines.sumOf { it.durationMs }
        val lifetimeTotalMs = allExactMs + legacyMs

        val exactStreamMs = effectiveSessions
            .filter { it.category == AppCategory.STREAMING }
            .sumOf { it.durationMs }
        val legacyStreamMs = effectiveBaselines
            .filter { it.category == AppCategory.STREAMING }
            .sumOf { it.durationMs }
        val streamingMs = exactStreamMs + legacyStreamMs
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
        customAliases: Map<String, GameAlias> = emptyMap(),
        preprocessed: Boolean = false
    ): List<AppStat> {
        val effectiveSessions = if (preprocessed) sessions else effectiveSessionsForTotals(sessions)
        val effectiveBaselines = if (preprocessed) baselines else effectiveBaselinesForTotals(effectiveSessions, baselines)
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
