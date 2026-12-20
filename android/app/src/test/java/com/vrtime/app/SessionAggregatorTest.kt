package com.vrtime.app

import com.vrtime.app.data.DataExporter
import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.FilterMode
import com.vrtime.app.model.GameAlias
import com.vrtime.app.model.LegacyBaseline
import com.vrtime.app.model.LegacySource
import com.vrtime.app.model.PlaySession
import com.vrtime.app.model.SyncConfig
import com.vrtime.app.tracking.RawAggregateTotal
import com.vrtime.app.tracking.RawDailyBucket
import com.vrtime.app.tracking.RawEventType
import com.vrtime.app.tracking.RawUsageEvent
import com.vrtime.app.tracking.SessionAggregator
import com.vrtime.app.ui.components.calendarWeeks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class SessionAggregatorTest {

    private val shanghai = ZoneId.of("Asia/Shanghai")

    @Test
    fun mergesBriefGuardianMenuInterruptions() {
        val base = LocalDate.of(2026, 12, 4).atTime(20, 0).atZone(shanghai).toInstant().toEpochMilli()
        val events = listOf(
            RawUsageEvent("com.beatgames.beatsaber", base, RawEventType.FOREGROUND),
            RawUsageEvent("com.beatgames.beatsaber", base + 10 * 60_000L, RawEventType.BACKGROUND),
            RawUsageEvent("com.oculus.vrshell", base + 10 * 60_000L, RawEventType.FOREGROUND),
            RawUsageEvent("com.beatgames.beatsaber", base + 10 * 60_000L + 18_000L, RawEventType.FOREGROUND),
            RawUsageEvent("com.beatgames.beatsaber", base + 25 * 60_000L, RawEventType.BACKGROUND)
        )

        val sessions = SessionAggregator.buildSessionsFromEvents(
            events = events,
            deviceId = "q3",
            deviceName = "Quest 3",
            platform = DevicePlatform.QUEST,
            appNameResolver = { "Beat Saber" },
            zoneId = shanghai
        )

        assertEquals(1, sessions.size)
        assertEquals(25 * 60_000L, sessions[0].durationMs)
        assertEquals(AppCategory.STANDALONE, sessions[0].category)
    }

    @Test
    fun handlesPicoSpatialMultiDisplayConcurrentShellEvents() {
        // Real PICO 4 Ultra Spatial OS fires ACTIVITY_RESUMED for com.pvr.home & com.pvr.vrshell
        // concurrently on separate virtual displays while a VR/streaming app stays active.
        val base = LocalDate.of(2026, 12, 5).atTime(19, 0).atZone(shanghai).toInstant().toEpochMilli()
        val events = listOf(
            RawUsageEvent("com.picovr.picostreamassistant", base, RawEventType.FOREGROUND),
            RawUsageEvent("com.pvr.home", base, RawEventType.FOREGROUND),
            RawUsageEvent("com.pvr.vrshell", base, RawEventType.FOREGROUND),
            RawUsageEvent("com.pvr.shortcut", base + 5 * 60_000L, RawEventType.FOREGROUND),
            RawUsageEvent("com.pvr.home", base + 45 * 60_000L, RawEventType.BACKGROUND),
            RawUsageEvent("android", base + 45 * 60_000L, RawEventType.SCREEN_OFF)
        )

        val sessions = SessionAggregator.buildSessionsFromEvents(
            events = events,
            deviceId = "pico4u",
            deviceName = "PICO 4 Ultra",
            platform = DevicePlatform.PICO,
            appNameResolver = { it },
            zoneId = shanghai
        )

        assertEquals(1, sessions.size)
        assertEquals(45 * 60_000L, sessions[0].durationMs)
        assertEquals(AppCategory.STREAMING, sessions[0].category)
        assertEquals("PICO 互联", sessions[0].appName)
    }

    @Test
    fun filtersQuest3HorizonOsPanelsAndTracksRemoteDesktopStreaming() {
        // Real Meta Quest 3 Horizon OS fires concurrent vrshell/systemux/panelapp/Home World widgets
        // alongside real VR apps and Meta Remote Desktop.
        val base = LocalDate.of(2026, 12, 5).atTime(22, 0).atZone(shanghai).toInstant().toEpochMilli()
        val events = listOf(
            RawUsageEvent("com.oculus.vrshell", base, RawEventType.FOREGROUND),
            RawUsageEvent("com.oculus.systemux", base, RawEventType.FOREGROUND),
            RawUsageEvent("com.oculus.panelapp.library", base, RawEventType.FOREGROUND),
            RawUsageEvent("com.oculus.igvr", base, RawEventType.FOREGROUND),
            RawUsageEvent("com.oculus.remotedesktop", base + 60_000L, RawEventType.FOREGROUND),
            RawUsageEvent("com.oculus.vrshell", base + 120_000L, RawEventType.FOREGROUND),
            RawUsageEvent("android", base + 31 * 60_000L, RawEventType.SCREEN_OFF)
        )

        val sessions = SessionAggregator.buildSessionsFromEvents(
            events = events,
            deviceId = "q3",
            deviceName = "Meta Quest 3",
            platform = DevicePlatform.QUEST,
            appNameResolver = { it },
            zoneId = shanghai
        )

        assertEquals(1, sessions.size)
        assertEquals(30 * 60_000L, sessions[0].durationMs)
        assertEquals(AppCategory.STREAMING, sessions[0].category)
        assertEquals("Meta Remote Desktop", sessions[0].appName)
    }

    @Test
    fun doesNotMergeBriefFlashesAcrossScreenOffOrBelowMinActiveTime() {
        // Real Meta Quest 3 trace: pinned Browser flashes 3s -> SCREEN_OFF -> 1s -> 29s pause -> 4s
        // Total actual foreground time is only 8s across a sleep boundary, so must NOT emit a session.
        val base = LocalDate.of(2026, 12, 5).atTime(22, 28, 38).atZone(shanghai).toInstant().toEpochMilli()
        val events = listOf(
            RawUsageEvent("com.oculus.browser", base, RawEventType.FOREGROUND),
            RawUsageEvent("com.oculus.browser", base + 3_000L, RawEventType.BACKGROUND),
            RawUsageEvent("android", base + 17_000L, RawEventType.SCREEN_OFF),
            RawUsageEvent("com.oculus.browser", base + 47_000L, RawEventType.FOREGROUND),
            RawUsageEvent("com.oculus.browser", base + 48_000L, RawEventType.BACKGROUND),
            RawUsageEvent("com.oculus.browser", base + 77_000L, RawEventType.FOREGROUND),
            RawUsageEvent("com.oculus.browser", base + 81_000L, RawEventType.BACKGROUND)
        )

        val sessions = SessionAggregator.buildSessionsFromEvents(
            events = events,
            deviceId = "q3",
            deviceName = "Meta Quest 3",
            platform = DevicePlatform.QUEST,
            appNameResolver = { "Browser" },
            zoneId = shanghai
        )

        assertEquals(0, sessions.size)
    }

    @Test
    fun tracksWhitelistedSystemStreamingApps() {
        val base = LocalDate.of(2026, 12, 4).atTime(21, 0).atZone(shanghai).toInstant().toEpochMilli()
        val events = listOf(
            RawUsageEvent("com.oculus.xrstreamingclient", base, RawEventType.FOREGROUND),
            RawUsageEvent("com.oculus.xrstreamingclient", base + 40 * 60_000L, RawEventType.SCREEN_OFF)
        )

        val sessions = SessionAggregator.buildSessionsFromEvents(
            events = events,
            deviceId = "q3",
            deviceName = "Quest 3",
            platform = DevicePlatform.QUEST,
            appNameResolver = { it },
            zoneId = shanghai
        )

        assertEquals(1, sessions.size)
        assertEquals(AppCategory.STREAMING, sessions[0].category)
        assertTrue(sessions[0].appName.contains("Link"))
    }

    @Test
    fun recoversDailyFallbacksAndDeduplicatesLegacyBaselines() {
        val dayStart = LocalDate.of(2026, 12, 4).atTime(20, 0).atZone(shanghai).toInstant().toEpochMilli()
        val exact = SessionAggregator.buildSessionsFromEvents(
            events = listOf(
                RawUsageEvent("com.beatgames.beatsaber", dayStart, RawEventType.FOREGROUND),
                RawUsageEvent("com.beatgames.beatsaber", dayStart + 3_600_000L, RawEventType.BACKGROUND) // 1h exact
            ),
            deviceId = "pico4u",
            deviceName = "PICO 4 Ultra",
            platform = DevicePlatform.PICO,
            appNameResolver = { "Beat Saber" },
            zoneId = shanghai
        )

        val oldDayStart = LocalDate.of(2026, 11, 20).atTime(19, 0).atZone(shanghai).toInstant().toEpochMilli()
        val fallbacks = SessionAggregator.buildDailyFallbackSessions(
            dailyBuckets = listOf(
                // Already covered day (2026-12-04) -> must be skipped!
                RawDailyBucket("com.beatgames.beatsaber", "2026-12-04", dayStart, dayStart + 3_600_000L, 3_600_000L),
                // Older day not in UsageEvents -> must be recovered!
                RawDailyBucket("com.beatgames.beatsaber", "2026-11-20", oldDayStart, oldDayStart + 7_200_000L, 7_200_000L)
            ),
            existingDeviceSessions = exact,
            deviceId = "pico4u",
            deviceName = "PICO 4 Ultra",
            platform = DevicePlatform.PICO,
            appNameResolver = { "Beat Saber" }
        )
        assertEquals(1, fallbacks.size)
        assertEquals("2026-11-20", fallbacks[0].localDate)
        assertEquals(7_200_000L, fallbacks[0].durationMs)

        // Yearly OS aggregate reports 10h total; we already have 1h exact + 2h fallback = 3h -> baseline must be 7h!
        val baselines = SessionAggregator.buildLegacyBaselinesFromAggregates(
            aggregateTotals = listOf(
                RawAggregateTotal("com.beatgames.beatsaber", 10L * 3_600_000L)
            ),
            allKnownDeviceSessions = exact + fallbacks,
            deviceId = "pico4u",
            platform = DevicePlatform.PICO,
            appNameResolver = { "Beat Saber" }
        )
        assertEquals(1, baselines.size)
        assertEquals(7L * 3_600_000L, baselines[0].durationMs)
        assertEquals(LegacySource.HEADSET_USAGE_STATS, baselines[0].source)

        // Combined lifetime summary = 10h, without duplicating or distorting daily heatmap!
        val summary = SessionAggregator.computeSummary(
            sessions = exact + fallbacks,
            baselines = baselines,
            today = LocalDate.of(2026, 12, 4),
            windowDays = 30
        )
        assertEquals(3_600_000L, summary.todayMs)
        assertEquals(7L * 3_600_000L, summary.legacyMs)
        assertEquals(10L * 3_600_000L, summary.totalMs)

        val apps = SessionAggregator.computeAppStats(exact + fallbacks, baselines)
        assertEquals(1, apps.size)
        assertEquals(3L * 3_600_000L, apps[0].exactMs)
        assertEquals(7L * 3_600_000L, apps[0].legacyMs)
        assertEquals(10L * 3_600_000L, apps[0].totalMs)
    }

    @Test
    fun splitsSessionsCrossingMidnightAndExportsCsv() {
        val start = LocalDate.of(2026, 12, 3).atTime(23, 30).atZone(shanghai).toInstant().toEpochMilli()
        val end = LocalDate.of(2026, 12, 4).atTime(0, 45).atZone(shanghai).toInstant().toEpochMilli()
        val events = listOf(
            RawUsageEvent("com.VirtualDesktop.Android", start, RawEventType.FOREGROUND),
            RawUsageEvent("com.VirtualDesktop.Android", end, RawEventType.BACKGROUND)
        )

        val sessions = SessionAggregator.buildSessionsFromEvents(
            events = events,
            deviceId = "pico4u",
            deviceName = "PICO 4 Ultra",
            platform = DevicePlatform.PICO,
            appNameResolver = { "Virtual Desktop" },
            zoneId = shanghai
        )

        assertEquals(2, sessions.size)
        assertEquals("2026-12-03", sessions[0].localDate)
        assertEquals(30 * 60_000L, sessions[0].durationMs)
        assertEquals("2026-12-04", sessions[1].localDate)
        assertEquals(45 * 60_000L, sessions[1].durationMs)

        val csv = DataExporter.toCsv(sessions, emptyList(), shanghai)
        assertTrue(csv.contains("Virtual Desktop"))
        assertTrue(csv.contains("2026-12-03"))
        assertTrue(csv.contains("2026-12-04"))
    }

    @Test
    fun unifiesSameGameAcrossQuestPicoAndPcvrAndSupportsCustomAliases() {
        val base = LocalDate.of(2026, 12, 5).atTime(20, 0).atZone(shanghai).toInstant().toEpochMilli()
        val questVrchat = PlaySession(
            sessionId = "q3:vrchat:1",
            deviceId = "q3",
            deviceName = "Meta Quest 3",
            platform = DevicePlatform.QUEST,
            packageName = "com.vrchat.oculus.quest",
            appName = "VRChat",
            category = AppCategory.STANDALONE,
            startTimeMs = base,
            endTimeMs = base + 3_600_000L,
            durationMs = 3_600_000L,
            localDate = "2026-12-05"
        )
        val picoVrchat = LegacyBaseline(
            baselineId = "pico:vrchat",
            platform = DevicePlatform.PICO,
            packageName = "com.vrchat.pico",
            appName = "VRChat",
            category = AppCategory.STANDALONE,
            durationMs = 7_200_000L,
            source = LegacySource.HEADSET_USAGE_STATS
        )
        val steamVrchat = LegacyBaseline(
            baselineId = "steam:438100",
            platform = DevicePlatform.PCVR,
            packageName = "steam:438100",
            appName = "VRChat",
            category = AppCategory.STREAMING,
            durationMs = 10_800_000L,
            source = LegacySource.STEAM_IMPORT
        )
        val customQ = LegacyBaseline(
            baselineId = "q:indie",
            platform = DevicePlatform.QUEST,
            packageName = "com.studio.indie_quest",
            appName = "Indie Quest",
            category = AppCategory.STANDALONE,
            durationMs = 1_800_000L
        )
        val customP = LegacyBaseline(
            baselineId = "p:indie",
            platform = DevicePlatform.PICO,
            packageName = "com.studio.indie_pico",
            appName = "Indie Pico",
            category = AppCategory.STANDALONE,
            durationMs = 1_200_000L
        )

        val aliases = mapOf(
            "com.studio.indie_pico" to GameAlias("com.studio.indie_pico", "pkg:com.studio.indie_quest", "Indie Quest")
        )
        val apps = SessionAggregator.computeAppStats(
            sessions = listOf(questVrchat),
            baselines = listOf(picoVrchat, steamVrchat, customQ, customP),
            customAliases = aliases
        )

        assertEquals(2, apps.size)
        val vrchat = apps.first { it.canonicalId == "game:vrchat" }
        assertEquals("VRChat", vrchat.appName)
        assertEquals(21_600_000L, vrchat.totalMs)
        assertEquals(3_600_000L, vrchat.questMs)
        assertEquals(7_200_000L, vrchat.picoMs)
        assertEquals(10_800_000L, vrchat.pcvrMs)
        assertEquals(3, vrchat.platformCount)
        assertEquals(3, vrchat.packages.size)

        val indie = apps.first { it.canonicalId == "pkg:com.studio.indie_quest" }
        assertEquals(3_000_000L, indie.totalMs)
        assertEquals(2, indie.platformCount)
        assertTrue(indie.isCustomMerged)
    }

    @Test
    fun reconcilesNtpClockDriftDuplicatesWithoutDoubleCounting() {
        // Real Meta Quest 3 trace: NTP clock drift shifted UsageEvents by -2237ms between runs
        val orig = PlaySession(
            sessionId = "q3:com.Sanzaru.Wrath2:1796488093661",
            deviceId = "q3",
            deviceName = "Meta Quest 3",
            platform = DevicePlatform.QUEST,
            packageName = "com.Sanzaru.Wrath2",
            appName = "Asgard's Wrath 2",
            category = AppCategory.STANDALONE,
            startTimeMs = 1796488093661L,
            endTimeMs = 1796488093661L + 1115457L,
            durationMs = 1115457L,
            localDate = "2026-12-06",
            synced = false
        )
        val drifted = orig.copy(
            sessionId = "q3:com.Sanzaru.Wrath2:1796488091424",
            startTimeMs = 1796488091424L,
            endTimeMs = 1796488091424L + 1115457L
        )
        val distinct = orig.copy(
            sessionId = "q3:com.Sanzaru.Wrath2:1796527738163",
            startTimeMs = 1796527738163L,
            endTimeMs = 1796527738163L + 2448543L,
            durationMs = 2448543L
        )

        // Existing DB already polluted with both orig + drifted; incoming has drifted + distinct
        val (toUpsert, toDelete) = SessionAggregator.reconcileWithExisting(
            existing = listOf(orig, drifted),
            incoming = listOf(drifted, distinct)
        )
        assertEquals(1, toDelete.size)
        assertEquals(1, toUpsert.size)
        assertEquals(distinct.sessionId, toUpsert[0].sessionId)
    }

    @Test
    fun capturesOngoingStreamingSessionWhenVrTimeOpensOnSpatialDisplayAndExtendsOnClose() {
        // Real PICO 4 Ultra trace (2026-12-06 16:20:58 -> 16:29:12 -> 16:30:13):
        // StreamingGameActivity stayed RESUMED on Display #0 while VRTime opened on Display #13.
        val start = LocalDate.of(2026, 12, 6).atTime(16, 20, 58).atZone(shanghai).toInstant().toEpochMilli()
        val checkTime = LocalDate.of(2026, 12, 6).atTime(16, 29, 12).atZone(shanghai).toInstant().toEpochMilli()
        val endTime = LocalDate.of(2026, 12, 6).atTime(16, 30, 13).atZone(shanghai).toInstant().toEpochMilli()

        val liveEvents = listOf(
            RawUsageEvent(
                "com.picovr.picostreamassistant",
                start,
                RawEventType.FOREGROUND,
                "com.picoxr.streaming.deviceservice.StreamingGameActivity"
            ),
            RawUsageEvent("com.vrtime.app", checkTime, RawEventType.FOREGROUND, "com.vrtime.app.MainActivity")
        )

        val liveSessions = SessionAggregator.buildSessionsFromEvents(
            events = liveEvents,
            deviceId = "pico4u",
            deviceName = "PICO 4 Ultra",
            platform = DevicePlatform.PICO,
            appNameResolver = { it },
            zoneId = shanghai,
            closeActiveAtMs = checkTime
        )
        assertEquals(1, liveSessions.size)
        assertEquals(AppCategory.STREAMING, liveSessions[0].category)
        assertEquals("PICO 互联", liveSessions[0].appName)
        assertEquals(checkTime - start, liveSessions[0].durationMs)

        // Later the headset sleeps at 16:30:13 -> session finishes and extends seamlessly without duplicating.
        val finishedEvents = liveEvents + listOf(
            RawUsageEvent("android", endTime, RawEventType.SCREEN_OFF),
            RawUsageEvent(
                "com.picovr.picostreamassistant",
                endTime,
                RawEventType.BACKGROUND,
                "com.picoxr.streaming.deviceservice.StreamingGameActivity"
            )
        )
        val finishedSessions = SessionAggregator.buildSessionsFromEvents(
            events = finishedEvents,
            deviceId = "pico4u",
            deviceName = "PICO 4 Ultra",
            platform = DevicePlatform.PICO,
            appNameResolver = { it },
            zoneId = shanghai,
            closeActiveAtMs = endTime + 5_000L
        )
        val (toUpsert, toDelete) = SessionAggregator.reconcileWithExisting(
            existing = liveSessions,
            incoming = finishedSessions
        )
        assertEquals(0, toDelete.size)
        assertEquals(1, toUpsert.size)
        assertEquals(liveSessions[0].sessionId, toUpsert[0].sessionId)
        assertEquals(endTime - start, toUpsert[0].durationMs)
    }

    @Test
    fun delayedActivityStoppedFromPreviousActivityDoesNotKillStreamingSession() {
        // Real Android lifecycle order when DesktopActivity transitions to StreamingGameActivity:
        // Desktop.PAUSED -> Streaming.RESUMED -> Desktop.STOPPED (1s later!) -> Streaming runs 40m.
        val base = LocalDate.of(2026, 12, 6).atTime(17, 0, 0).atZone(shanghai).toInstant().toEpochMilli()
        val pkg = "com.picovr.picostreamassistant"
        val desktop = "$pkg.ui.DesktopActivity"
        val game = "com.picoxr.streaming.deviceservice.StreamingGameActivity"
        val events = listOf(
            RawUsageEvent(pkg, base, RawEventType.FOREGROUND, desktop),
            RawUsageEvent(pkg, base + 8_000L, RawEventType.BACKGROUND, desktop),
            RawUsageEvent(pkg, base + 8_500L, RawEventType.FOREGROUND, game),
            RawUsageEvent(pkg, base + 9_500L, RawEventType.STOPPED, desktop),
            RawUsageEvent(pkg, base + 8_500L + 40 * 60_000L, RawEventType.BACKGROUND, game),
            RawUsageEvent(pkg, base + 8_600L + 40 * 60_000L, RawEventType.STOPPED, game)
        )

        val sessions = SessionAggregator.buildSessionsFromEvents(
            events = events,
            deviceId = "pico4u",
            deviceName = "PICO 4 Ultra",
            platform = DevicePlatform.PICO,
            appNameResolver = { it },
            zoneId = shanghai
        )
        assertEquals(1, sessions.size)
        assertEquals(AppCategory.STREAMING, sessions[0].category)
        assertEquals(40 * 60_000L + 8_500L, sessions[0].durationMs)
    }

    @Test
    fun coalescesBriefVisorLiftBreaksWithoutInflatingActiveDurationAndSelfHealsFragments() {
        // Real PICO 4 Ultra pattern: user plays 10m -> lifts headset 2m (SCREEN_OFF) -> plays 20m.
        // Should coalesce into ONE continuous session spanning 32m wall-clock with EXACT 30m active duration.
        val base = LocalDate.of(2026, 12, 6).atTime(17, 0, 0).atZone(shanghai).toInstant().toEpochMilli()
        val pkg = "com.picovr.picostreamassistant"
        val game = "com.picoxr.streaming.deviceservice.StreamingGameActivity"
        val events = listOf(
            RawUsageEvent(pkg, base, RawEventType.FOREGROUND, game),
            RawUsageEvent("android", base + 10 * 60_000L, RawEventType.SCREEN_OFF),
            RawUsageEvent(pkg, base + 10 * 60_000L, RawEventType.BACKGROUND, game),
            RawUsageEvent(pkg, base + 12 * 60_000L, RawEventType.FOREGROUND, game),
            RawUsageEvent("android", base + 32 * 60_000L, RawEventType.SCREEN_OFF),
            RawUsageEvent(pkg, base + 32 * 60_000L, RawEventType.BACKGROUND, game)
        )

        val coalesced = SessionAggregator.buildSessionsFromEvents(
            events = events,
            deviceId = "pico4u",
            deviceName = "PICO 4 Ultra",
            platform = DevicePlatform.PICO,
            appNameResolver = { it },
            zoneId = shanghai
        )
        assertEquals(1, coalesced.size)
        assertEquals(base, coalesced[0].startTimeMs)
        assertEquals(base + 32 * 60_000L, coalesced[0].endTimeMs)
        assertEquals(30 * 60_000L, coalesced[0].durationMs) // Exact active wearing time, 2m break excluded!

        // Verify upgrading from old fragmented rows absorbs & deletes old sub-fragments automatically
        val oldFrag1 = coalesced[0].copy(
            sessionId = "pico4u:$pkg:$base",
            endTimeMs = base + 10 * 60_000L,
            durationMs = 10 * 60_000L
        )
        val oldFrag2 = coalesced[0].copy(
            sessionId = "pico4u:$pkg:${base + 12 * 60_000L}",
            startTimeMs = base + 12 * 60_000L,
            endTimeMs = base + 32 * 60_000L,
            durationMs = 20 * 60_000L
        )
        val (toUpsert, toDelete) = SessionAggregator.reconcileWithExisting(
            existing = listOf(oldFrag1, oldFrag2),
            incoming = coalesced
        )
        assertEquals(listOf(oldFrag2.sessionId), toDelete)
        assertEquals(1, toUpsert.size)
        assertEquals(30 * 60_000L, toUpsert[0].durationMs)
    }

    @Test
    fun avoidsDoubleCountingStreamingTransportAndConcretePcvrGameSessions() {
        val base = LocalDate.of(2026, 12, 6).atTime(16, 30, 0).atZone(shanghai).toInstant().toEpochMilli()
        val picoTransportOverlap = PlaySession(
            sessionId = "pico:stream:1",
            deviceId = "pico4u",
            deviceName = "PICO 4 Ultra",
            platform = DevicePlatform.PICO,
            packageName = "com.picovr.picostreamassistant",
            appName = "PICO 互联",
            category = AppCategory.STREAMING,
            startTimeMs = base,
            endTimeMs = base + 120 * 60_000L,
            durationMs = 120 * 60_000L,
            localDate = "2026-12-06",
            streamingClient = "PICO 互联"
        )
        // Non-overlapping 11m PICO 互联 lobby/desktop session later that evening
        val picoTransportLobby = PlaySession(
            sessionId = "pico:stream:2",
            deviceId = "pico4u",
            deviceName = "PICO 4 Ultra",
            platform = DevicePlatform.PICO,
            packageName = "com.picovr.picostreamassistant",
            appName = "PICO 互联",
            category = AppCategory.STREAMING,
            startTimeMs = base + 300 * 60_000L,
            endTimeMs = base + 311 * 60_000L,
            durationMs = 11 * 60_000L,
            localDate = "2026-12-06",
            streamingClient = "PICO 互联"
        )
        val picoNative = PlaySession(
            sessionId = "pico:video:1",
            deviceId = "pico4u",
            deviceName = "PICO 4 Ultra",
            platform = DevicePlatform.PICO,
            packageName = "com.ss.android.ttvr",
            appName = "PICO 视频",
            category = AppCategory.STANDALONE,
            startTimeMs = base + 320 * 60_000L,
            endTimeMs = base + 330 * 60_000L,
            durationMs = 10 * 60_000L,
            localDate = "2026-12-06"
        )
        val pcvrGame = PlaySession(
            sessionId = "steamvr:steam:1540210:$base",
            deviceId = "pc-steamvr",
            deviceName = "PCVR · PICO 4 Ultra",
            platform = DevicePlatform.PCVR,
            packageName = "steam:1540210",
            appName = "Arizona Sunshine 2",
            category = AppCategory.STREAMING,
            startTimeMs = base,
            endTimeMs = base + 120 * 60_000L,
            durationMs = 120 * 60_000L,
            localDate = "2026-12-06",
            streamingClient = "PICO 互联 / SteamVR"
        )
        val picoTransportBaseline = LegacyBaseline(
            baselineId = "headset:pico4u:com.picovr.picostreamassistant",
            platform = DevicePlatform.PICO,
            packageName = "com.picovr.picostreamassistant",
            appName = "PICO 互联",
            category = AppCategory.STREAMING,
            durationMs = 22L * 3_600_000L
        )
        val picoNativeBaseline = LegacyBaseline(
            baselineId = "headset:pico4u:com.halfbrick.fruitninjavr2",
            platform = DevicePlatform.PICO,
            packageName = "com.halfbrick.fruitninjavr2",
            appName = "水果忍者2",
            category = AppCategory.STANDALONE,
            durationMs = 3_600_000L
        )
        val pcvrLegacyGame = LegacyBaseline(
            baselineId = "steam_import:pcvr:steam:546560",
            platform = DevicePlatform.PCVR,
            packageName = "steam:546560",
            appName = "Half-Life: Alyx",
            category = AppCategory.STREAMING,
            durationMs = 12L * 3_600_000L
        )

        val allSessions = listOf(picoTransportOverlap, picoTransportLobby, picoNative, pcvrGame)
        val allBaselines = listOf(picoTransportBaseline, picoNativeBaseline, pcvrLegacyGame)

        val summary = SessionAggregator.computeSummary(
            sessions = allSessions,
            baselines = allBaselines,
            today = LocalDate.of(2026, 12, 6),
            windowDays = 30
        )
        // Today = 2h Arizona Sunshine 2 + 10m PICO 视频 (BOTH overlapping and lobby PICO 互联 dropped!)
        assertEquals(130 * 60_000L, summary.todayMs)
        // Lifetime = 130m exact + 12h Alyx + 1h Fruit Ninja 2 (22h PICO 互联 completely dropped!)
        assertEquals(130 * 60_000L + 13L * 3_600_000L, summary.totalMs)

        // All-devices top apps exclude PICO 互联 completely
        val apps = SessionAggregator.computeAppStats(sessions = allSessions, baselines = allBaselines)
        assertEquals(
            listOf("Half-Life: Alyx", "Arizona Sunshine 2", "Fruit Ninja VR 2", "PICO 视频"),
            apps.map { it.appName }
        )

        // Filtering to PICO tab AFTER global dedup shows ONLY true native PICO apps (no PICO 互联!)
        val effSessions = SessionAggregator.effectiveSessionsForTotals(allSessions)
        val effBaselines = SessionAggregator.effectiveBaselinesForTotals(effSessions, allBaselines)
        val picoSessions = SessionAggregator.filterSessions(effSessions, com.vrtime.app.model.FilterMode.PICO)
        val picoBaselines = SessionAggregator.filterBaselines(effBaselines, com.vrtime.app.model.FilterMode.PICO)
        val picoApps = SessionAggregator.computeAppStats(picoSessions, picoBaselines)
        assertEquals(listOf("Fruit Ninja VR 2", "PICO 视频"), picoApps.map { it.appName })
        assertEquals(10 * 60_000L, picoSessions.sumOf { it.durationMs })

        // Pure headset-only user (NO PCVR sessions) STILL retains PICO 互联 tracking
        val headsetOnly = SessionAggregator.effectiveSessionsForTotals(listOf(picoTransportOverlap, picoNative))
        assertEquals(2, headsetOnly.size)
    }

    @Test
    fun groupsAndRanksDailySessionsByCanonicalApp() {
        val dayStart = LocalDate.of(2026, 12, 6).atTime(16, 0, 0).atZone(shanghai).toInstant().toEpochMilli()
        val sessions = listOf(
            // Red Matter 2: 10m
            PlaySession(
                sessionId = "pcvr:rm2:1",
                deviceId = "pc",
                deviceName = "PCVR (SteamVR)",
                platform = DevicePlatform.PCVR,
                packageName = "steam:2081470",
                appName = "Red Matter 2",
                category = AppCategory.STREAMING,
                startTimeMs = dayStart + 19 * 60_000L,
                endTimeMs = dayStart + 29 * 60_000L,
                durationMs = 10 * 60_000L,
                localDate = "2026-12-06"
            ),
            // Arizona Sunshine 2: afternoon 2h + evening 55m (split across two sessions!)
            PlaySession(
                sessionId = "pcvr:as2:2",
                deviceId = "pc",
                deviceName = "PCVR (SteamVR)",
                platform = DevicePlatform.PCVR,
                packageName = "steam:1540210",
                appName = "Arizona Sunshine® VR 2",
                category = AppCategory.STREAMING,
                startTimeMs = dayStart + 250 * 60_000L,
                endTimeMs = dayStart + 305 * 60_000L,
                durationMs = 55 * 60_000L,
                localDate = "2026-12-06"
            ),
            PlaySession(
                sessionId = "pcvr:as2:1",
                deviceId = "pc",
                deviceName = "PCVR (SteamVR)",
                platform = DevicePlatform.PCVR,
                packageName = "steam:1540210",
                appName = "Arizona Sunshine® VR 2",
                category = AppCategory.STREAMING,
                startTimeMs = dayStart + 29 * 60_000L,
                endTimeMs = dayStart + 149 * 60_000L,
                durationMs = 120 * 60_000L,
                localDate = "2026-12-06"
            ),
            // VRChat played on BOTH Quest (20m) and PCVR (25m) -> unified 45m, rank #2!
            PlaySession(
                sessionId = "q3:vrchat:1",
                deviceId = "q3",
                deviceName = "Meta Quest 3",
                platform = DevicePlatform.QUEST,
                packageName = "com.vrchat.oculus.quest",
                appName = "VRChat",
                category = AppCategory.STANDALONE,
                startTimeMs = dayStart + 320 * 60_000L,
                endTimeMs = dayStart + 340 * 60_000L,
                durationMs = 20 * 60_000L,
                localDate = "2026-12-06"
            ),
            PlaySession(
                sessionId = "pcvr:vrchat:1",
                deviceId = "pc",
                deviceName = "PCVR (SteamVR)",
                platform = DevicePlatform.PCVR,
                packageName = "steam:438100",
                appName = "VRChat",
                category = AppCategory.STREAMING,
                startTimeMs = dayStart + 350 * 60_000L,
                endTimeMs = dayStart + 375 * 60_000L,
                durationMs = 25 * 60_000L,
                localDate = "2026-12-06"
            )
        )

        val groups = SessionAggregator.groupDaySessions(sessions)
        assertEquals(3, groups.size)
        // Ranked descending by totalMs: Arizona Sunshine 2 (175m) -> VRChat (45m) -> Red Matter 2 (10m)
        assertEquals(listOf("Arizona Sunshine 2", "VRChat", "Red Matter 2"), groups.map { it.appName })
        assertEquals("game:arizona_sunshine_2", groups[0].canonicalId)
        assertEquals(175 * 60_000L, groups[0].totalMs)
        assertEquals(2, groups[0].sessions.size)
        // Inner sessions must be ordered chronologically (startTimeMs ASC)
        assertTrue(groups[0].sessions[0].startTimeMs < groups[0].sessions[1].startTimeMs)
        assertEquals(120 * 60_000L, groups[0].sessions[0].durationMs)
        assertEquals(55 * 60_000L, groups[0].sessions[1].durationMs)

        // VRChat merged cross-platform
        assertEquals(45 * 60_000L, groups[1].totalMs)
        assertEquals(2, groups[1].platformCount)
        assertEquals(20 * 60_000L, groups[1].questMs)
        assertEquals(25 * 60_000L, groups[1].pcvrMs)
    }

    private val config = SyncConfig(deviceId = "q3", deviceName = "Quest 3")
    private val pkg = "com.beatgames.beatsaber"
    private val minute = 60_000L
    private val start = LocalDate.of(2026, 12, 4).atTime(10, 0).atZone(shanghai).toInstant().toEpochMilli()

    private fun play(minutes: Int, offset: Int = 0): PlaySession {
        val at = start + offset * minute
        return PlaySession(
            sessionId = "q3:$pkg:$at",
            deviceId = config.deviceId,
            deviceName = config.deviceName,
            platform = config.platform,
            packageName = pkg,
            appName = "Beat Saber",
            category = AppCategory.STANDALONE,
            startTimeMs = at,
            endTimeMs = at + minutes * minute,
            durationMs = minutes * minute,
            localDate = "2026-12-04"
        )
    }

    @Test
    fun calendarUsesFullCanonicalSessionsAndOnlyDatedPlayInTheYear() {
        val today = LocalDate.parse("2026-12-04")
        val first = "2026-01-01"
        val sessions = (0..12).map { play(1, it * 3) } + listOf(
            play(1, 45).copy(platform = DevicePlatform.PCVR, packageName = "steam:620980",
                category = AppCategory.STREAMING, appName = "PC port"),
            play(4, 50).copy(platform = DevicePlatform.PICO, category = AppCategory.STREAMING,
                packageName = "com.picovr.picostreamassistant", appName = "PICO 互联"),
            play(5, 60).copy(packageName = "other", appName = "Other game"),
            play(8).copy(localDate = first, packageName = "mapped", appName = "Custom title"),
            play(1).copy(localDate = "2025-12-31", packageName = "old", appName = "Old game"),
            play(1).copy(localDate = today.plusDays(1).toString(), packageName = "future", appName = "Future game"),
            play(0).copy(packageName = "zero", appName = "Nothing"),
            play(1).copy(packageName = "deleted", deleted = true)
        )
        val archive = LegacyBaseline("archive", DevicePlatform.QUEST, "archive", "Archive", AppCategory.STANDALONE, 90 * minute)
        val aliases = mapOf("mapped" to GameAlias("mapped", "game:beat_saber", "Beat Saber"))
        val apps = SessionAggregator.computeAppStats(sessions, listOf(archive), aliases)
        val all = SessionAggregator.computeCalendar(apps, today)
        assertEquals(listOf("Beat Saber", "Other game", "Old game"), all.games.values.toList())
        assertEquals(listOf(2026, 2025), all.years)
        assertEquals(mapOf(first to 8 * minute, today.toString() to 19 * minute), all.dailyMs)
        assertEquals(2, all.selectedDayApps.size)
        val game = all.selectGame("game:beat_saber")
        assertEquals(listOf(2026), game.years)
        assertEquals(mapOf(first to 8 * minute, today.toString() to 14 * minute), game.dailyMs)
        val day = game.selectedDayApps.single()
        assertEquals(14, day.sessions.size)
        assertEquals(13 * minute, day.questMs)
        assertEquals(minute, day.pcvrMs)
        assertEquals("game:beat_saber", game.selectDate(first).selectedDayApps.single().canonicalId)
        assertEquals(all.dailyMs, game.selectGame(null).dailyMs)
        assertEquals("Archive", apps.first().appName)
    }

    @Test
    fun calendarNavigatesOnlyPlayedYearsAndFallsBackWhenDataChanges() {
        val today = LocalDate.parse("2026-03-01")
        val older = play(5).copy(localDate = "2022-12-31")
        val leap = play(15).copy(localDate = "2024-02-29")
        val other = play(10).copy(localDate = "2026-01-01", packageName = "another", appName = "Another")
        fun calendar(vararg sessions: PlaySession) =
            SessionAggregator.computeCalendar(SessionAggregator.computeAppStats(sessions.toList()), today)

        val all = calendar(older, leap, other)
        assertEquals(listOf(2026, 2024, 2022), all.years)
        assertEquals(2026, all.year)
        assertEquals(all, all.selectYear(2025))
        assertEquals(all, all.selectDate("2026-03-02"))
        assertEquals(all, all.selectDate("2025-12-31"))
        val game = all.selectGame("game:beat_saber")
        assertEquals(listOf(2024, 2022), game.years)
        assertEquals(2024, game.year)
        assertEquals(mapOf("2024-02-29" to 15 * minute), game.dailyMs)
        val past = game.selectYear(2022)
        assertEquals("2022-12-31", past.selectedDate)
        assertEquals(5 * minute, past.selectedDayApps.single().totalMs)
        assertEquals(2022, past.selectGame(null).year)
        assertEquals(2026, past.selectGame("pkg:another").year)
        val emptyDay = past.selectDate("2022-01-01")
        assertTrue(emptyDay.selectedDayApps.isEmpty())
        assertEquals("2022-01-01", calendar(older, leap).restore(emptyDay, true).selectedDate)
        assertEquals("2024-02-29", calendar(leap, other).restore(emptyDay, true).selectedDate)
        assertEquals(2022, calendar(older).year)
        val empty = calendar(
            older.copy(localDate = "2021-02-29"),
            older.copy(localDate = "2026-12-31"), older.copy(localDate = "0001-01-01")
        ).restore(past, true)
        assertEquals(null, empty.gameId)
        assertTrue(empty.games.isEmpty() && empty.years.isEmpty() && empty.dailyMs.isEmpty())
        assertEquals(today.year, empty.year)
        assertEquals(today.toString(), empty.selectedDate)
    }

    @Test
    fun annualGridCoversEachDayExactlyOnceIncludingLeapYearsWith54Columns() {
        for (year in listOf(2000, 2023, 2024, 2025, 2026)) {
            val weeks = calendarWeeks(year)
            val start = LocalDate.of(year, 1, 1)
            val expected = List(start.lengthOfYear()) { start.plusDays(it.toLong()) }
            assertEquals(expected, weeks.flatMap { it.dates.filterNotNull() })
            assertEquals((1..12).map { "${it}月" }, weeks.map { it.monthLabel }.filter { it.isNotEmpty() })
            assertEquals(if (year == 2000) 54 else 53, weeks.size)
            assertTrue(weeks.all { it.dates.size == 7 })
        }
    }

    @Test
    fun summaryCountsLifetimeActiveDatesAndCrossYearStreaksWhileTodayAndWeekRoll() {
        val today = LocalDate.parse("2026-01-02")
        val sessions = listOf(
            "2023-12-30", "2023-12-31", "2024-01-01", "2024-01-02", "2024-01-02",
            "2025-12-26", "2025-12-27", "2025-12-31", "2026-01-01", "2026-01-01", "2026-01-02",
            "2026-01-03", "2023-02-29", "+02025-12-24"
        ).map { play(1).copy(localDate = it) }
        val summary = SessionAggregator.computeSummary(sessions, today = today)
        assertEquals(9, summary.activeDays)
        assertEquals(4, summary.longestStreak)
        assertEquals(3, summary.currentStreak)
        assertEquals(minute, summary.todayMs)
        assertEquals(5 * minute, summary.last7DaysMs)
        assertEquals(11 * minute, summary.exactWindowMs)
        assertEquals(11 * minute, summary.totalMs)
        val yesterday = SessionAggregator.computeSummary(sessions.filterNot { it.localDate == "2026-01-02" }, today = today)
        assertEquals(2, yesterday.currentStreak)
        assertEquals(4, yesterday.longestStreak)
    }

    @Test
    fun calendarKeepsExplicitEmptyDatesButRetargetsOnGameAndPlatformChanges() {
        val today = LocalDate.parse("2026-12-04")
        val yesterday = today.minusDays(1).toString()
        val earlier = today.minusDays(3).toString()
        val sessions = listOf(
            play(10),
            play(4).copy(platform = DevicePlatform.PICO, localDate = yesterday, packageName = "pico.demo", appName = "A Demo"),
            play(1).copy(localDate = earlier, packageName = "quest.demo", appName = "A-Demo", durationMs = 12_000)
        )
        fun calendar(mode: FilterMode) = SessionAggregator.computeCalendar(
            SessionAggregator.computeAppStats(SessionAggregator.filterSessions(sessions, mode)), today
        )
        val all = calendar(FilterMode.ALL)
        val game = all.selectGame("pkg:pico.demo")
        assertEquals(yesterday, game.selectedDate)
        assertEquals(mapOf(yesterday to 4 * minute, earlier to 12_000L), game.dailyMs)
        assertEquals("pkg:pico.demo", game.selectDate(earlier).selectedDayApps.single().canonicalId)
        val empty = game.selectDate(today.toString())
        assertTrue(empty.selectedDayApps.isEmpty())
        assertEquals(today.toString(), all.restore(empty, sameDevice = true).selectedDate)
        assertEquals(yesterday, calendar(FilterMode.PICO).restore(empty, sameDevice = false).selectedDate)
        val reset = calendar(FilterMode.STREAMING).restore(game, sameDevice = false)
        assertEquals(null, reset.gameId)
        assertEquals(today.toString(), reset.selectedDate)
        assertTrue(reset.games.isEmpty())
        assertTrue(reset.dailyMs.isEmpty())
        assertEquals(null, all.restore(reset, sameDevice = false).gameId)
    }

    @Test
    fun historyUsesFinalSessionThenRecalculatesAndClearsRemainder() {
        val hour = RawAggregateTotal(pkg, 60 * minute, start, start + 60 * minute)
        val scan = SessionAggregator.reconcileHeadsetHistory(
            config, listOf(play(10).copy(synced = true, revision = 8)), emptyList(), listOf(play(30)),
            aggregateTotals = listOf(hour), nowMs = start + 70 * minute
        )
        val exact = scan.sessionsToUpsert.single()
        assertEquals(8L, exact.revision)
        assertEquals(30 * minute, exact.durationMs)
        val baseline = scan.baselinesToUpsert.single()
        assertEquals(30 * minute, baseline.durationMs)
        assertEquals(60 * minute, SessionAggregator.computeSummary(listOf(exact), listOf(baseline)).totalMs)

        val repeat = SessionAggregator.reconcileHeadsetHistory(
            config, listOf(exact.copy(synced = true)), listOf(baseline.copy(synced = true, revision = 11)),
            listOf(play(30)), aggregateTotals = listOf(hour), nowMs = start + 80 * minute
        )
        assertTrue(repeat.sessionsToUpsert.isEmpty())
        assertTrue(repeat.baselinesToUpsert.isEmpty())
        assertTrue(repeat.obsoleteBaselineIds.isEmpty())

        val finished = SessionAggregator.reconcileHeadsetHistory(
            config, listOf(exact), listOf(baseline), listOf(play(60)), nowMs = start + 90 * minute
        )
        assertEquals(listOf(baseline.baselineId), finished.obsoleteBaselineIds)
        assertTrue(finished.baselinesToUpsert.isEmpty())
        assertEquals(60 * minute, finished.sessionsToUpsert.single().durationMs)
    }

    @Test
    fun historyRescanRespectsExplicitRemovalsButRefreshesConsumedBalances() {
        val bucket = RawAggregateTotal(pkg, 60 * minute, start, start + 60 * minute)
        fun scan(baselines: List<LegacyBaseline>) = SessionAggregator.reconcileHeadsetHistory(
            config, emptyList(), baselines, emptyList(), aggregateTotals = listOf(bucket), nowMs = start + 70 * minute
        )
        val baseline = scan(emptyList()).baselinesToUpsert.single()
        val removed = baseline.copy(deleted = true)
        assertTrue(scan(listOf(removed)).baselinesToUpsert.isEmpty())
        assertEquals(baseline, scan(listOf(removed.copy(durationMs = 0))).baselinesToUpsert.single())
    }

    @Test
    fun dailyBalancesShrinkOnlyWhenPriorActivityIsRecovered() {
        val bucket = RawDailyBucket(pkg, "2026-12-04", start, start + 240 * minute, 60 * minute)
        val initial = SessionAggregator.reconcileHeadsetHistory(
            config, emptyList(), emptyList(), emptyList(), dailyBuckets = listOf(bucket)
        ).dailyFallbackSessions.single().copy(synced = true, revision = 12)
        // The daily estimate lives around 13:00–14:00. The activity recovered at 10:00 is still part of it.
        val partial = SessionAggregator.reconcileHeadsetHistory(
            config, listOf(initial), emptyList(), listOf(play(30))
        )
        val balance = partial.sessionsToUpsert.single { it.sessionId == initial.sessionId }
        assertEquals(12L, balance.revision)
        assertEquals(30 * minute, balance.durationMs)
        assertEquals(60 * minute, partial.sessionsToUpsert.sumOf { it.durationMs })

        val rescanned = SessionAggregator.reconcileHeadsetHistory(
            config, partial.sessionsToUpsert, emptyList(), listOf(play(30)), dailyBuckets = listOf(bucket)
        )
        assertTrue(rescanned.sessionsToUpsert.isEmpty())
        assertEquals(30 * minute, rescanned.dailyFallbackSessions.single().durationMs)
        val newer = SessionAggregator.reconcileHeadsetHistory(
            config, partial.sessionsToUpsert, emptyList(), listOf(play(15, 300))
        )
        assertEquals(listOf(play(15, 300)), newer.sessionsToUpsert)
        assertTrue(newer.obsoleteSessionIds.isEmpty())

        val complete = SessionAggregator.reconcileHeadsetHistory(
            config, partial.sessionsToUpsert, emptyList(), listOf(play(60)), dailyBuckets = listOf(bucket)
        )
        assertEquals(listOf(initial.sessionId), complete.obsoleteSessionIds)
        assertTrue(complete.dailyFallbackSessions.isEmpty())
    }

    @Test
    fun repeatedDailyScanKeepsActivityAfterTheLastUsageSnapshot() {
        val bucket = RawDailyBucket(pkg, "2026-12-04", start, start + 240 * minute, 60 * minute)
        val scan = SessionAggregator.reconcileHeadsetHistory(
            config, emptyList(), emptyList(), listOf(play(30), play(15, 300)), dailyBuckets = listOf(bucket)
        )
        assertEquals(30 * minute, scan.dailyFallbackSessions.single().durationMs)
        assertEquals(75 * minute, scan.sessionsToUpsert.sumOf { it.durationMs })
        val repeat = SessionAggregator.reconcileHeadsetHistory(
            config, scan.sessionsToUpsert, emptyList(), listOf(play(30), play(15, 300)), dailyBuckets = listOf(bucket)
        )
        assertTrue(repeat.sessionsToUpsert.isEmpty() && repeat.obsoleteSessionIds.isEmpty())
    }

    @Test
    fun resumedActivityCanStopEvenIfItsEarlierPauseHadNoStop() {
        val sessions = SessionAggregator.buildSessionsFromEvents(
            listOf(
                RawUsageEvent(pkg, start, RawEventType.FOREGROUND, "Game"),
                RawUsageEvent(pkg, start + minute, RawEventType.BACKGROUND, "Game"),
                RawUsageEvent(pkg, start + 2 * minute, RawEventType.FOREGROUND, "Game"),
                RawUsageEvent(pkg, start + 3 * minute, RawEventType.STOPPED, "Game")
            ),
            "q3", "Quest 3", config.platform, { it }, zoneId = shanghai, closeActiveAtMs = start + 60 * minute
        )
        assertEquals(listOf(minute, minute), sessions.map { it.durationMs })
    }

    @Test
    fun partialEarlierSnapshotDoesNotDropTheTailOfAnArchivedYear() {
        val annual = SessionAggregator.reconcileHeadsetHistory(
            config, emptyList(), emptyList(), emptyList(),
            aggregateTotals = listOf(RawAggregateTotal(pkg, 80 * minute, start, start + 240 * minute)),
            nowMs = start + 240 * minute
        )
        val earlier = listOf(RawAggregateTotal(pkg, 20 * minute, start, start + 60 * minute))
        val months = SessionAggregator.reconcileHeadsetHistory(
            config, emptyList(), annual.legacyBaselines, listOf(play(10, 180)),
            aggregateTotals = earlier, nowMs = start + 260 * minute
        )
        assertEquals(70 * minute, months.legacyBaselines.sumOf { it.durationMs })
        val repeat = SessionAggregator.reconcileHeadsetHistory(
            config, months.sessionsToUpsert, months.legacyBaselines, emptyList(),
            aggregateTotals = earlier, nowMs = start + 270 * minute
        )
        assertTrue(repeat.baselinesToUpsert.isEmpty() && repeat.obsoleteBaselineIds.isEmpty())
    }

    @Test
    fun unrelatedYearsCannotMaskNewerMonthlyCoverage() {
        fun total(minutes: Int, from: Int, until: Int) =
            RawAggregateTotal(pkg, minutes * minute, start + from * minute, start + until * minute)
        val prior = total(100, 0, 120)
        val current = total(20, 120, 240)
        val months = listOf(total(25, 120, 180), total(15, 180, 240))
        val later = total(10, 240, 300)
        val selected = SessionAggregator.selectAggregateTotals(months + later, listOf(prior, current))
        assertEquals(listOf(prior) + months + later, selected)
        assertEquals(150 * minute, selected.sumOf { it.totalForegroundMs })
        assertEquals(listOf(prior, current), SessionAggregator.selectAggregateTotals(
            listOf(total(15, 120, 180)), listOf(prior, current)
        ))
    }

    @Test
    fun aggregateWindowsPreserveExpiredHistoryAndIgnoreUnrelatedRecords() {
        val outside = play(20, -60)
        val first = SessionAggregator.reconcileHeadsetHistory(
            config, listOf(outside), emptyList(), listOf(play(30)),
            aggregateTotals = listOf(RawAggregateTotal(pkg, 100 * minute, start, start + 100 * minute)),
            nowMs = start + 120 * minute
        ).legacyBaselines.single()
        assertEquals(70 * minute, first.durationMs)
        val manual = first.copy(baselineId = "manual:quest:test", source = LegacySource.MANUAL)
        val foreign = first.copy(baselineId = "headset:pico:$pkg")
        val roll = SessionAggregator.reconcileHeadsetHistory(
            config, listOf(outside, play(30)), listOf(first, manual, foreign), emptyList(),
            aggregateTotals = listOf(RawAggregateTotal(pkg, 40 * minute, start + 120 * minute, start + 200 * minute)),
            nowMs = start + 210 * minute
        )
        assertEquals(40 * minute, roll.baselinesToUpsert.single().durationMs)
        assertTrue(roll.obsoleteBaselineIds.isEmpty())
        assertEquals(110 * minute, roll.legacyBaselines.sumOf { it.durationMs })
        assertEquals(160 * minute, SessionAggregator.computeSummary(listOf(outside, play(30)), roll.legacyBaselines).totalMs)
    }

    @Test
    fun retainedMonthlyBucketsDoNotEraseEarlierPartOfYear() {
        val annual = SessionAggregator.reconcileHeadsetHistory(
            config, emptyList(), emptyList(), emptyList(),
            aggregateTotals = listOf(RawAggregateTotal(pkg, 80 * minute, start, start + 240 * minute)),
            nowMs = start + 240 * minute
        )
        val months = SessionAggregator.reconcileHeadsetHistory(
            config, emptyList(), annual.legacyBaselines, emptyList(),
            aggregateTotals = listOf(RawAggregateTotal(pkg, 20 * minute, start + 180 * minute, start + 240 * minute)),
            nowMs = start + 260 * minute
        )
        assertEquals(listOf(60 * minute, 20 * minute), months.legacyBaselines.map { it.durationMs })
        val imported = SessionAggregator.reconcileHeadsetHistory(
            config, listOf(play(15)), months.legacyBaselines, emptyList(), recheckBaselines = true
        )
        assertEquals(45 * minute, imported.baselinesToUpsert.single().durationMs)
        assertEquals(65 * minute, imported.legacyBaselines.sumOf { it.durationMs })
    }

    @Test
    fun oldBaselineIsReplacedOnlyWhenItsPackageHasValidCoverage() {
        val old = LegacyBaseline(
            "headset:q3:$pkg", config.platform, pkg, "Beat Saber", AppCategory.STANDALONE,
            30 * minute, LegacySource.HEADSET_USAGE_STATS, updatedAtMs = start + 50 * minute
        )
        val empty = SessionAggregator.reconcileHeadsetHistory(config, emptyList(), listOf(old), emptyList())
        assertTrue(!empty.scanCompleted)
        assertTrue(empty.obsoleteBaselineIds.isEmpty())
        val migrated = SessionAggregator.reconcileHeadsetHistory(
            config, emptyList(), listOf(old), listOf(play(60)),
            aggregateTotals = listOf(RawAggregateTotal(pkg, 60 * minute, start, start + 60 * minute)),
            nowMs = start + 100 * minute
        )
        assertTrue(migrated.scanCompleted)
        assertEquals(listOf(old.baselineId), migrated.obsoleteBaselineIds)
        val archived = SessionAggregator.reconcileHeadsetHistory(
            config, emptyList(), listOf(old), listOf(play(10, 120)),
            aggregateTotals = listOf(RawAggregateTotal(pkg, 20 * minute, start + 120 * minute, start + 180 * minute)),
            nowMs = start + 200 * minute
        )
        assertEquals(40 * minute, archived.legacyBaselines.sumOf { it.durationMs })
    }

    @Test
    fun sharedHeadsetSkipsBucketsThatCrossAccountHandover() {
        val nextAccount = config.copy(collectFromMs = start + 30 * minute)
        val result = SessionAggregator.reconcileHeadsetHistory(
            nextAccount, emptyList(), emptyList(), listOf(play(15), play(5, 40)),
            dailyBuckets = listOf(RawDailyBucket(pkg, "2026-12-04", start, start + 240 * minute, 60 * minute)),
            aggregateTotals = listOf(RawAggregateTotal(pkg, 60 * minute, start, start + 120 * minute))
        )
        assertEquals(listOf(play(5, 40)), result.sessionsToUpsert)
        assertTrue(result.dailyFallbackSessions.isEmpty())
        assertTrue(result.legacyBaselines.isEmpty())
    }

    @Test
    fun reclassificationAndCorrectedStopDoNotAffectOtherDevices() {
        val old = play(30).copy(revision = 4, synced = true)
        val pc = old.copy(sessionId = "log", deviceId = "pc", platform = DevicePlatform.PCVR)
        val other = pc.copy(sessionId = "srum")
        val update = old.copy(platform = DevicePlatform.PICO, category = AppCategory.STREAMING, streamingClient = "Cast")
        val (changed, removed) = SessionAggregator.reconcileWithExisting(listOf(old, pc, other), listOf(update))
        assertEquals(listOf(update.copy(synced = false)), changed)
        assertTrue(removed.isEmpty())
        val corrected = SessionAggregator.reconcileWithExisting(listOf(old), listOf(play(25))).first.single()
        assertEquals(25 * minute, corrected.durationMs)
        assertEquals(4L, corrected.revision)
    }

    @Test
    fun shortMidnightPartsSurviveAndStaySeparateOnRefresh() {
        val midnight = LocalDate.of(2026, 12, 5).atStartOfDay(shanghai).toInstant().toEpochMilli()
        val parts = SessionAggregator.buildSessionsFromEvents(
            listOf(
                RawUsageEvent(pkg, midnight - 7_000L, RawEventType.FOREGROUND),
                RawUsageEvent(pkg, midnight + 7_000L, RawEventType.BACKGROUND)
            ),
            "q3", "Quest 3", config.platform, { it }, zoneId = shanghai
        )
        assertEquals(listOf(7_000L, 7_000L), parts.map { it.durationMs })
        val (added, removed) = SessionAggregator.reconcileWithExisting(parts, parts)
        assertTrue(added.isEmpty() && removed.isEmpty())
    }

    @Test
    fun longerGapWithoutSleepSeparatesSessions() {
        val sessions = SessionAggregator.buildSessionsFromEvents(
            listOf(
                RawUsageEvent(pkg, start, RawEventType.FOREGROUND),
                RawUsageEvent(pkg, start + minute, RawEventType.BACKGROUND),
                RawUsageEvent(pkg, start + 4 * minute, RawEventType.FOREGROUND),
                RawUsageEvent(pkg, start + 5 * minute, RawEventType.BACKGROUND)
            ),
            "q3", "Quest 3", config.platform, { it }, zoneId = shanghai
        )
        assertEquals(2, sessions.size)
    }

    @Test
    fun preprocessedPcvrBalancesAreNotDeductedTwice() {
        val transport = LegacyBaseline("hub", DevicePlatform.PICO, "hub", "PICO", AppCategory.STREAMING, 120 * minute)
        val pcvr = LegacyBaseline("steam", DevicePlatform.PCVR, "steam:438100", "VRChat", AppCategory.STREAMING, 30 * minute)
        val raw = listOf(transport, pcvr)
        val effective = SessionAggregator.effectiveBaselinesForTotals(emptyList(), raw)
        val summary = SessionAggregator.computeSummary(emptyList(), effective, preprocessed = true)
        val apps = SessionAggregator.computeAppStats(emptyList(), effective, preprocessed = true)
        assertEquals(120 * minute, summary.totalMs)
        assertEquals(120 * minute, apps.sumOf { it.totalMs })
        assertEquals(summary, SessionAggregator.computeSummary(emptyList(), raw))
    }

    @Test
    fun steamBackupDeductsOnlyOverlappingPcvrActivityOnce() {
        val baseline = LegacyBaseline(
            "steam", DevicePlatform.PCVR, "steam:438100", "VRChat", AppCategory.STREAMING,
            durationMs = 45 * minute, source = LegacySource.STEAM_IMPORT, cumulativeMs = 60 * minute,
            coveredFromMs = start + 10 * minute, coveredUntilMs = start + 30 * minute
        )
        val pc = play(40).copy(platform = DevicePlatform.PCVR, packageName = baseline.packageName)
        val raw = listOf(pc, pc, pc.copy(sessionId = "deleted", deleted = true), pc.copy(sessionId = "quest", platform = config.platform))
        val result = SessionAggregator.reconcileSteamBaselines(raw, listOf(baseline))
        assertEquals(40 * minute, result.single().durationMs)
        assertEquals(result, SessionAggregator.reconcileSteamBaselines(raw, result))
        val covered = SessionAggregator.reconcileSteamBaselines(raw, listOf(baseline.copy(cumulativeMs = 20 * minute)))
        assertEquals(0L, covered.single().durationMs)
        assertTrue(SessionAggregator.computeAppStats(emptyList(), covered).isEmpty())
    }
}
