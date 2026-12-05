package com.vrtime.app.data

import android.content.Context
import com.vrtime.app.BuildConfig
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.StreamingCatalog
import com.vrtime.app.model.SyncConfig
import java.security.SecureRandom
import java.util.UUID

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("vrtime_settings", Context.MODE_PRIVATE)

    fun load(): SyncConfig {
        val deviceId = prefs.getString(KEY_DEVICE_ID, null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString(KEY_DEVICE_ID, it).apply()
        }
        val detected = StreamingCatalog.detectCurrentPlatform()
        val platformApi = prefs.getString(KEY_PLATFORM, detected.apiValue)
        val defaultName = StreamingCatalog.defaultDeviceName()
        val defaultDemo = detected == DevicePlatform.ANDROID
        val syncToken = prefs.getString(KEY_SYNC_TOKEN, null) ?: run {
            val initial = if (defaultDemo || BuildConfig.DEBUG) "vrtime-demo-key" else generateFriendlySyncKey()
            prefs.edit().putString(KEY_SYNC_TOKEN, initial).apply()
            initial
        }

        return SyncConfig(
            serverUrl = BuildConfig.CLOUD_API_BASE_URL,
            syncToken = syncToken,
            deviceId = deviceId,
            deviceName = prefs.getString(KEY_DEVICE_NAME, defaultName) ?: defaultName,
            platform = DevicePlatform.fromApi(platformApi),
            demoMode = prefs.getBoolean(KEY_DEMO_MODE, defaultDemo),
            lastSyncAtMs = prefs.getLong(KEY_LAST_SYNC_AT, 0L),
            lastPullCursorMs = prefs.getLong(KEY_PULL_CURSOR, 0L),
            customStreamingPackages = prefs.getStringSet(KEY_CUSTOM_STREAMING, emptySet())?.toSet() ?: emptySet()
        )
    }

    fun save(config: SyncConfig) {
        prefs.edit()
            .putString(KEY_SYNC_TOKEN, config.syncToken.trim())
            .putString(KEY_DEVICE_ID, config.deviceId)
            .putString(KEY_DEVICE_NAME, config.deviceName.trim().ifBlank { StreamingCatalog.defaultDeviceName() })
            .putString(KEY_PLATFORM, config.platform.apiValue)
            .putBoolean(KEY_DEMO_MODE, config.demoMode)
            .putLong(KEY_LAST_SYNC_AT, config.lastSyncAtMs)
            .putLong(KEY_PULL_CURSOR, config.lastPullCursorMs)
            .putStringSet(KEY_CUSTOM_STREAMING, config.customStreamingPackages)
            .apply()
    }

    companion object {
        private const val KEY_SYNC_TOKEN = "sync_token"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_PLATFORM = "platform"
        private const val KEY_DEMO_MODE = "demo_mode"
        private const val KEY_LAST_SYNC_AT = "last_sync_at"
        private const val KEY_PULL_CURSOR = "pull_cursor"
        private const val KEY_CUSTOM_STREAMING = "custom_streaming_pkgs"

        private val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private val random = SecureRandom()

        fun generateFriendlySyncKey(): String {
            fun block(len: Int) = (1..len).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
            return "VR-${block(4)}-${block(4)}"
        }
    }
}
