package com.vrtime.app.data

import android.content.Context
import android.provider.Settings
import com.vrtime.app.BuildConfig
import com.vrtime.app.model.AccountProfile
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.GameAlias
import com.vrtime.app.model.StreamingCatalog
import com.vrtime.app.model.SyncConfig
import org.json.JSONArray
import java.util.UUID

class SettingsStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("vrtime_settings", Context.MODE_PRIVATE)
    private val server = BuildConfig.CLOUD_API_BASE_URL.trimEnd('/')

    private fun stableId(value: String) = UUID.nameUUIDFromBytes(value.toByteArray()).toString()

    private fun deviceId(): String {
        prefs.getString("device_id", null)?.takeIf { it.isNotBlank() }?.let { return it }
        // Scoped to the app signing key, Android user and device. Never send the raw Android ID.
        val androidId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        val id = if (androidId.isNullOrBlank()) UUID.randomUUID().toString() else stableId("vrtime/$androidId")
        prefs.edit().putString("device_id", id).apply()
        return id
    }

    private fun accountKey(userId: String) = stableId("$server/$userId")

    // Keep the original Room database with its last known owner. Never silently give an
    // unowned pre-upgrade cache that has synced before to the next account that signs in.
    private fun initializeProfiles() {
        if (prefs.getString("server", null) == server) return
        val firstUpgrade = !prefs.contains("server")
        val previous = prefs.getString("account_user_id", "").orEmpty()
        val syncedBefore = prefs.getLong("last_sync_at", 0L) > 0 || prefs.getLong("pull_cursor", 0L) > 0
        val edit = prefs.edit().putString("server", server)
        when {
            firstUpgrade && previous.isNotBlank() -> {
                val owner = accountKey(previous)
                edit.putString("profile_$owner", "local").putBoolean("has_owner", true)
                // An in-place upgrade already knows which device produced the cloud rows.
                val previousId = prefs.getString("device_id", null)
                if (syncedBefore && !previousId.isNullOrBlank()) edit.putString("device_$owner", previousId)
                val previousLan = prefs.getString("discovered_lan_url", null).orEmpty().trimEnd('/')
                if (previousLan.isNotBlank() && previousLan != server) {
                    // The previous endpoint cannot be confirmed. Never replay a LAN login at another host.
                    edit.remove("sync_token").remove("account_user_id").remove("account_username")
                        .remove("account_display_name")
                }
            }
            firstUpgrade && syncedBefore ->
                edit.putBoolean("has_owner", true).putBoolean("legacy_offline", true)
            !firstUpgrade -> {
                edit.remove("sync_token").remove("account_user_id").remove("account_username")
                    .remove("account_display_name").putBoolean("has_owner", true)
                    .remove("legacy_offline")
            }
        }
        edit.remove("discovered_lan_url").apply()
    }

    fun load(): SyncConfig = synchronized(lock) {
        initializeProfiles()
        val user = prefs.getString("account_user_id", "").orEmpty()
        val owner = accountKey(user)
        val profile = when {
            user.isNotBlank() -> prefs.getString("profile_$owner", owner) ?: owner
            prefs.getBoolean("legacy_offline", false) || !prefs.getBoolean("has_owner", false) -> "local"
            else -> "guest"
        }
        val name = prefs.getString("device_name", null) ?: StreamingCatalog.defaultDeviceName()
        val from = when {
            user.isNotBlank() -> prefs.getLong("from_$owner", 0)
            prefs.getBoolean("has_owner", false) -> Long.MAX_VALUE
            else -> 0L
        }
        SyncConfig(
            serverUrl = server,
            syncToken = prefs.getString("sync_token", "").orEmpty().takeIf { user.isNotBlank() }.orEmpty(),
            accountUserId = user,
            accountUsername = prefs.getString("account_username", "").orEmpty(),
            accountDisplayName = prefs.getString("account_display_name", "").orEmpty(),
            profileId = profile,
            collectFromMs = from,
            deviceId = prefs.getString("device_$owner", null)?.takeIf { it.isNotBlank() } ?: deviceId(),
            deviceName = if (name.equals("A921H", true) || name.equals("PICO A921H", true)) "PICO 4 Ultra" else name,
            platform = DevicePlatform.fromApi(prefs.getString("platform", StreamingCatalog.detectCurrentPlatform().apiValue)),
            customStreamingPackages = prefs.getStringSet("custom_streaming_pkgs", emptySet()).orEmpty().toSet()
        )
    }

    fun bind(user: AccountProfile, token: String): SyncConfig = synchronized(lock) {
        initializeProfiles()
        val owner = accountKey(user.userId)
        val firstOwner = !prefs.getBoolean("has_owner", false)
        val currentUser = prefs.getString("account_user_id", null)
        val edit = prefs.edit()
        if (firstOwner) {
            edit.putString("profile_$owner", "local")
        } else if (currentUser != user.userId) {
            // Logout also closes the recording interval. Re-authenticating an active
            // account keeps its boundary, signing in after a guest interval starts anew.
            edit.putLong("from_$owner", System.currentTimeMillis())
            // A secondary account starts with no local history to re-key. The first
            // owner's pending choice must survive logout and a failed initial pull.
            if (prefs.getString("profile_$owner", null) != "local" && !hasChosenDevice(user.userId)) {
                edit.putString("device_$owner", deviceId())
            }
        }
        edit.putBoolean("has_owner", true)
            .remove("legacy_offline")
            .putString("sync_token", token)
            .putString("account_user_id", user.userId)
            .putString("account_username", user.username)
            .putString("account_display_name", user.displayName.ifBlank { user.username })
            .apply()
        load()
    }

    fun hasChosenDevice(userId: String): Boolean = synchronized(lock) {
        userId.isNotBlank() && !prefs.getString("device_" + accountKey(userId), null).isNullOrBlank()
    }

    fun selectDevice(userId: String, deviceId: String): SyncConfig = synchronized(lock) {
        require(deviceId.isNotBlank())
        check(userId.isNotBlank() && load().accountUserId == userId)
        prefs.edit().putString("device_" + accountKey(userId), deviceId).apply()
        load()
    }

    fun logout(): SyncConfig = synchronized(lock) {
        prefs.edit().remove("sync_token").remove("account_user_id").remove("account_username")
            .remove("account_display_name").apply()
        load()
    }

    fun saveDevice(config: SyncConfig) {
        prefs.edit().putString("device_name", config.deviceName)
            .putString("platform", config.platform.apiValue)
            .putStringSet("custom_streaming_pkgs", config.customStreamingPackages)
            .apply()
    }

    fun legacyAliases(): List<GameAlias> {
        val raw = prefs.getString("custom_game_aliases", null) ?: return emptyList()
        return runCatching {
            val rows = JSONArray(raw)
            List(rows.length()) { i ->
                val a = rows.getJSONObject(i)
                GameAlias(a.getString("packageName").lowercase(), a.getString("canonicalId"), a.getString("displayName"))
            }
        }.getOrDefault(emptyList())
    }

    companion object {
        private val lock = Any()
    }
}
