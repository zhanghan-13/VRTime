package com.vrtime.app

import com.vrtime.app.data.ServerChange
import com.vrtime.app.data.serverChange
import com.vrtime.app.model.SyncConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class ServerChangeTest {
    private val target = "https://vrtime.bugdesigner.cn"
    private val usb = "http://127.0.0.1:8787"

    @Test fun initialStateUsesTheBuiltServerIncludingOverrides() {
        assertEquals(BuildConfig.CLOUD_API_BASE_URL, SyncConfig().serverUrl)
    }

    @Test fun onlyTheSameServerKeepsLogin() {
        assertEquals(ServerChange.UNCHANGED, serverChange(target, target, true, true))
        assertEquals(ServerChange.SIGN_OUT, serverChange(target, usb, true, true))
        assertEquals(ServerChange.SIGN_OUT, serverChange(target, "$target.invalid", true, false))
        assertEquals(ServerChange.SIGN_OUT, serverChange(usb, target, true, true))
    }

    @Test fun changingServersDoesNotQuarantineNeverSyncedLocalHistory() {
        assertEquals(ServerChange.SIGN_OUT, serverChange(target, usb, false, false))
        assertEquals(ServerChange.SIGN_OUT, serverChange(target, null, false, false))
    }

    @Test fun legacyLoginOrSyncHistoryWithUnknownOriginStaysOffline() {
        assertEquals(ServerChange.OFFLINE_ONLY, serverChange(target, null, true, false))
        assertEquals(ServerChange.OFFLINE_ONLY, serverChange(target, null, true, true))
        assertEquals(ServerChange.OFFLINE_ONLY, serverChange(target, null, false, true))
    }
}
