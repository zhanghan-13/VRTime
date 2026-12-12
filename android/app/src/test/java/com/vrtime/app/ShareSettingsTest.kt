package com.vrtime.app

import com.vrtime.app.sync.ShareSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareSettingsTest {
    @Test
    fun unpublishedDefaultsDoNotCreateLinksOrExposeTimes() {
        val settings = ShareSettings()
        assertFalse(settings.enabled)
        assertFalse(settings.showTimes)
        assertThrows(IllegalStateException::class.java) { settings.link("https://example.org") }
    }

    @Test
    fun linkMatchesEncodedProfilePath() {
        val token = "A_-B".repeat(8)
        assertEquals(
            "https://example.org:8451/p/$token",
            ShareSettings(token = token).link("https://example.org:8451/")
        )
    }

    @Test
    fun visitorOriginMayBeDifferentFromTheUsbServer() {
        val usb = "http://127.0.0.1:8787"
        val token = "a".repeat(32)
        val share = ShareSettings(token = token, publicUrl = "https://vr.example.org:8080/")
        assertEquals("https://vr.example.org:8080/p/$token", share.link(usb))
        for (invalid in listOf("file:///tmp", "javascript:alert(1)", "https://name:secret@invalid.test",
            "https://invalid.test/path", "https://invalid.test/?private=1", "https://invalid.test:90000")) {
            assertEquals("$usb/p/$token", ShareSettings(token = token, publicUrl = invalid).link(usb))
        }
    }

    @Test
    fun warnWhenScannersCannotReachEmulatorOrLoopback() {
        for (host in listOf("127.0.0.1", "[::1]", "localhost", "10.0.2.2")) {
            assertTrue(ShareSettings.localOnly("http://$host:8787"))
        }
        assertFalse(ShareSettings.localOnly("https://example.org"))
        assertFalse(ShareSettings.localOnly("http://192.168.1.42:8787"))
    }
}
