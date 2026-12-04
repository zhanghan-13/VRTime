package com.vrtime.app

import com.vrtime.app.data.DataExporter
import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.DevicePlatform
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

        val summary = SessionAggregator.computeSummary(
            sessions = sessions,
            today = LocalDate.of(2026, 12, 4),
            windowDays = 30
        )
        assertEquals(2, summary.currentStreak)
        assertEquals(100, summary.streamingSharePct)

        val csv = DataExporter.toCsv(sessions, shanghai)
        assertTrue(csv.contains("Virtual Desktop"))
        assertTrue(csv.contains("2026-12-03"))
        assertTrue(csv.contains("2026-12-04"))
        assertTrue(csv.contains("30.0"))
        assertTrue(csv.contains("45.0"))
    }
}
