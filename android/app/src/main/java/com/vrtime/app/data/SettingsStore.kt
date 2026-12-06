package com.vrtime.app.data

import android.content.Context
import com.vrtime.app.BuildConfig
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.GameAlias
import com.vrtime.app.model.StreamingCatalog
import com.vrtime.app.model.SyncConfig
import org.json.JSONArray
import org.json.JSONObject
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
        val savedDemo = prefs.getBoolean(KEY_DEMO_MODE, defaultDemo)
        val defaultToken = if (savedDemo) "vrtime-demo-key" else ""
        val savedUserId = prefs.getString(KEY_ACCOUNT_USER_ID, "") ?: ""
        val rawToken = prefs.getString(KEY_SYNC_TOKEN, defaultToken) ?: defaultToken
        // Never allow real headsets outside demo mode to accidentally sync against the demo token
        val effectiveToken = if (!savedDemo && savedUserId.isBlank() && rawToken == "vrtime-demo-key") {
            ""
        } else {
            rawToken
        }

        val rawSavedName = prefs.getString(KEY_DEVICE_NAME, defaultName) ?: defaultName
        val normalizedDeviceName = if (
            rawSavedName.equals("PICO A921H", ignoreCase = true) ||
            rawSavedName.equals("A921H", ignoreCase = true)
        ) {
            "PICO 4 Ultra"
        } else {
            rawSavedName
        }

        return SyncConfig(
            serverUrl = BuildConfig.CLOUD_API_BASE_URL,
            discoveredLanUrl = prefs.getString(KEY_DISCOVERED_LAN_URL, "") ?: "",
            autoSyncEnabled = prefs.getBoolean(KEY_AUTO_SYNC_ENABLED, true),
            syncToken = effectiveToken,
            accountUserId = savedUserId,
            accountUsername = prefs.getString(KEY_ACCOUNT_USERNAME, "") ?: "",
            accountDisplayName = prefs.getString(KEY_ACCOUNT_DISPLAY_NAME, "") ?: "",
            deviceId = deviceId,
            deviceName = normalizedDeviceName,
            platform = DevicePlatform.fromApi(platformApi),
            demoMode = savedDemo,
            lastSyncAtMs = prefs.getLong(KEY_LAST_SYNC_AT, 0L),
            lastPullCursorMs = prefs.getLong(KEY_PULL_CURSOR, 0L),
            customStreamingPackages = prefs.getStringSet(KEY_CUSTOM_STREAMING, emptySet())?.toSet() ?: emptySet(),
            customGameAliases = decodeAliases(prefs.getString(KEY_CUSTOM_ALIASES, null))
        )
    }

    fun save(config: SyncConfig) {
        prefs.edit()
            .putString(KEY_DISCOVERED_LAN_URL, config.discoveredLanUrl.trim())
            .putBoolean(KEY_AUTO_SYNC_ENABLED, config.autoSyncEnabled)
            .putString(KEY_SYNC_TOKEN, config.syncToken.trim())
            .putString(KEY_ACCOUNT_USER_ID, config.accountUserId.trim())
            .putString(KEY_ACCOUNT_USERNAME, config.accountUsername.trim())
            .putString(KEY_ACCOUNT_DISPLAY_NAME, config.accountDisplayName.trim())
            .putString(KEY_DEVICE_ID, config.deviceId)
            .putString(KEY_DEVICE_NAME, config.deviceName.trim().ifBlank { StreamingCatalog.defaultDeviceName() })
            .putString(KEY_PLATFORM, config.platform.apiValue)
            .putBoolean(KEY_DEMO_MODE, config.demoMode)
            .putLong(KEY_LAST_SYNC_AT, config.lastSyncAtMs)
            .putLong(KEY_PULL_CURSOR, config.lastPullCursorMs)
            .putStringSet(KEY_CUSTOM_STREAMING, config.customStreamingPackages)
            .putString(KEY_CUSTOM_ALIASES, encodeAliases(config.customGameAliases))
            .apply()
    }

    private fun encodeAliases(map: Map<String, GameAlias>): String {
        val arr = JSONArray()
        for (alias in map.values) {
            arr.put(JSONObject().apply {
                put("packageName", alias.packageName)
                put("canonicalId", alias.canonicalId)
                put("displayName", alias.displayName)
            })
        }
        return arr.toString()
    }

    private fun decodeAliases(raw: String?): Map<String, GameAlias> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val arr = JSONArray(raw)
            buildMap {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val pkg = obj.optString("packageName").trim().lowercase()
                    val cid = obj.optString("canonicalId").trim()
                    val name = obj.optString("displayName").trim()
                    if (pkg.isNotEmpty() && cid.isNotEmpty() && name.isNotEmpty()) {
                        put(pkg, GameAlias(pkg, cid, name))
                    }
                }
            }
        }.getOrDefault(emptyMap())
    }

    companion object {
        private const val KEY_DISCOVERED_LAN_URL = "discovered_lan_url"
        private const val KEY_AUTO_SYNC_ENABLED = "auto_sync_enabled"
        private const val KEY_SYNC_TOKEN = "sync_token"
        private const val KEY_ACCOUNT_USER_ID = "account_user_id"
        private const val KEY_ACCOUNT_USERNAME = "account_username"
        private const val KEY_ACCOUNT_DISPLAY_NAME = "account_display_name"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_PLATFORM = "platform"
        private const val KEY_DEMO_MODE = "demo_mode"
        private const val KEY_LAST_SYNC_AT = "last_sync_at"
        private const val KEY_PULL_CURSOR = "pull_cursor"
        private const val KEY_CUSTOM_STREAMING = "custom_streaming_pkgs"
        private const val KEY_CUSTOM_ALIASES = "custom_game_aliases"
    }
}
