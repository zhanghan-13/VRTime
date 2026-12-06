package com.vrtime.app

import com.vrtime.app.data.DataExporter
import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.GameAlias
import com.vrtime.app.model.LegacyBaseline
import com.vrtime.app.model.LegacySource
import com.vrtime.app.model.PlaySession
import com.vrtime.app.tracking.RawAggregateTotal
import com.vrtime.app.tracking.RawDailyBucket
import com.vrtime.app.tracking.RawEventType
import com.vrtime.app.tracking.RawUsageEvent
import com.vrtime.app.tracking.SessionAggregator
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
}
