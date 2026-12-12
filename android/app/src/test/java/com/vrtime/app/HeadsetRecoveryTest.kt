package com.vrtime.app

import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.LegacyBaseline
import com.vrtime.app.model.LegacySource
import com.vrtime.app.model.PlaySession
import com.vrtime.app.model.SyncConfig
import com.vrtime.app.sync.keepOnFirstPull
import com.vrtime.app.sync.previousHeadsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadsetRecoveryTest {
    private val old = "043df9d5-1af7-42a2-aa30-131dbba24978"
    private val current = "80742d91-96a2-45bf-9ab5-2799cb7b9dad"
    private val config = SyncConfig(deviceId = current, platform = DevicePlatform.PICO)
    private val session = PlaySession(
        "$old:game:1000", old, "PICO 4 Ultra", DevicePlatform.PICO, "game", "Game",
        AppCategory.STANDALONE, 1000, 21000, 20000, "1970-01-01"
    )
    private val baseline = LegacyBaseline(
        "headset:$old:game:1000", DevicePlatform.PICO, "game", "Game", AppCategory.STANDALONE,
        20000, LegacySource.HEADSET_USAGE_STATS, updatedAtMs = 21000
    )

    @Test fun recognizeOnlyHeadsetRows() {
        val candidates = listOf(
            session.copy(platform = DevicePlatform.QUEST),
            session.copy(sessionId = "pc:game:123"),
            session.copy(sessionId = "invalid:game:123", deviceId = "invalid")
        )
        assertTrue(previousHeadsets(config, candidates, listOf(baseline.copy(source = LegacySource.MANUAL))).isEmpty())
        assertEquals(mapOf(old to "PICO"), previousHeadsets(config, emptyList(), listOf(baseline)))
    }

    @Test fun reuseLatestDeviceNameAndRecognizeDailySessions() {
        val recent = session.copy(sessionId = "daily-agg:$old:game:1970-01-01", endTimeMs = 23000, deviceName = "Study")
        assertEquals(mapOf(old to "Study"), previousHeadsets(config, listOf(recent, session), listOf(baseline)))
    }

    @Test fun existingIdentityNeedsNoChoiceEvenIfDeleted() {
        val same = session.copy(sessionId = "$current:game:1000", deviceId = current, deleted = true)
        assertTrue(previousHeadsets(config, listOf(session, same), listOf(baseline)).isEmpty())
    }

    @Test fun firstPullDoesNotLoseAnOfflineDeletionOrReviveDeletedHistory() {
        assertTrue(session.copy(deleted = true).keepOnFirstPull(session))
        assertTrue(baseline.copy(deleted = true).keepOnFirstPull(baseline))
        assertFalse(session.keepOnFirstPull(session.copy(deleted = true)))
        assertFalse(baseline.keepOnFirstPull(baseline.copy(deleted = true)))
    }

    @Test fun firstPullKeepsNewerManualEditsAndRestoredSteamCoverage() {
        val manual = baseline.copy(source = LegacySource.MANUAL)
        assertTrue(manual.copy(durationMs = 1000, updatedAtMs = 22000).keepOnFirstPull(manual))
        assertFalse(manual.copy(updatedAtMs = 20000).keepOnFirstPull(manual))
        val steam = baseline.copy(source = LegacySource.STEAM_IMPORT, coveredUntilMs = 30000)
        assertTrue(steam.copy(coveredUntilMs = 40000, durationMs = 0).keepOnFirstPull(steam))
        assertFalse(steam.keepOnFirstPull(steam))
    }
}
