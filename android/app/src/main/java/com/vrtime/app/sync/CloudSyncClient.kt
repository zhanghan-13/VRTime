package com.vrtime.app.sync

import com.vrtime.app.BuildConfig
import com.vrtime.app.model.AccountProfile
import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.GameAlias
import com.vrtime.app.model.LegacyBaseline
import com.vrtime.app.model.LegacySource
import com.vrtime.app.model.PlaySession
import com.vrtime.app.model.SyncConfig
import com.vrtime.app.model.SyncResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Base64

private const val SYNC_VERSION = 2
private const val MAX_BATCH_ROWS = 300
private const val MAX_BATCH_BYTES = 1024 * 1024

data class AuthSession(
    val token: String,
    val user: AccountProfile
)

data class SyncPayloadBundle(
    val result: SyncResult,
    val pulledSessions: List<PlaySession>,
    val pulledBaselines: List<LegacyBaseline>,
    val pulledAliases: List<GameAlias>
)

/** Credentials and play history must only be sent to the configured server. */
class CloudSyncClient {

    suspend fun register(
        serverUrl: String,
        username: String,
        password: String,
        email: String,
        displayName: String,
        deviceId: String,
        deviceName: String
    ): Result<AuthSession> = request {
        val body = JSONObject().apply {
            put("username", username.trim())
            put("password", password)
            put("email", email.trim())
            put("displayName", displayName.trim())
            put("clientType", "headset")
            put("deviceId", deviceId)
            put("deviceName", deviceName)
        }.toString()
        val base = cleanBaseUrl(serverUrl)
        parseAuthSession(requestJson("$base/api/v1/auth/register", "POST", "", body))
    }

    suspend fun login(
        serverUrl: String,
        account: String,
        password: String,
        deviceId: String,
        deviceName: String
    ): Result<AuthSession> = request {
        val body = JSONObject().apply {
            put("account", account.trim())
            put("password", password)
            put("clientType", "headset")
            put("deviceId", deviceId)
            put("deviceName", deviceName)
        }.toString()
        val base = cleanBaseUrl(serverUrl)
        parseAuthSession(requestJson("$base/api/v1/auth/login", "POST", "", body))
    }

    suspend fun logout(
        serverUrl: String,
        token: String
    ): Result<Unit> = request {
        if (token.isNotBlank()) {
            val base = cleanBaseUrl(serverUrl)
            requestJson("$base/api/v1/auth/logout", "POST", token, "{}")
        }
    }

    internal suspend fun getShare(config: SyncConfig): Result<ShareSettings> = request {
        val url = "${cleanBaseUrl(config.serverUrl)}/api/v1/share"
        ShareSettings.parse(requestJson(url, "GET", config.syncToken, null))
    }

    internal suspend fun shareVisibility(
        config: SyncConfig, change: GameVisibility? = null
    ): Result<List<GameVisibility>> = request {
        val url = "${cleanBaseUrl(config.serverUrl)}/api/v1/share/visibility"
        val body = change?.let { JSONObject().put("gameId", it.id).put("hidden", it.hidden).toString() }
        val rows = requestJson(url, if (body == null) "GET" else "POST", config.syncToken, body)
            .getJSONArray("games")
        val games = List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            GameVisibility(row.getString("gameId"), row.getString("appName"), row.getBoolean("hidden"))
        }
        check(change == null || games.any { it.id == change.id && it.hidden == change.hidden })
        games
    }

    internal suspend fun publishShare(
        config: SyncConfig,
        name: String,
        showTimes: Boolean,
        rotate: Boolean = false
    ): Result<ShareSettings> = request {
        val url = "${cleanBaseUrl(config.serverUrl)}/api/v1/share"
        val body = JSONObject().put("displayName", name.trim())
            .put("showTimes", showTimes).put("rotate", rotate)
        ShareSettings.parse(requestJson(url, "POST", config.syncToken, body.toString()))
    }

    internal suspend fun revokeShare(config: SyncConfig): Result<ShareSettings> = request {
        val url = "${cleanBaseUrl(config.serverUrl)}/api/v1/share"
        ShareSettings.parse(requestJson(url, "DELETE", config.syncToken, null)).also {
            check(!it.enabled) { "分享仍在开启" }
        }
    }

    internal suspend fun getShareCard(config: SyncConfig, settings: ShareSettings): Result<ShareCardData> = request {
        val base = cleanBaseUrl(config.serverUrl)
        val profile = requestJson("$base/api/v1/me/profile", "GET", config.syncToken, null)
        val qr = if (settings.enabled) {
            val body = JSONObject().put("origin", settings.origin(base)).put("token", settings.token)
            requestBody("$base/api/v1/share/qr", "POST", config.syncToken, body.toString(), "image/png") {
                ShareCardData.decodeQr(it)
            }
        } else null
        ShareCardData.parse(profile, qr)
    }

    suspend fun syncBidirectional(
        config: SyncConfig,
        unsyncedSessions: List<PlaySession>,
        unsyncedBaselines: List<LegacyBaseline>,
        unsyncedAliases: List<GameAlias>,
        pullOnly: Boolean = false
    ): Result<SyncPayloadBundle> = request {
        require(config.syncToken.isNotBlank()) { "请先绑定账号后再进行云端同步" }
        val start = System.currentTimeMillis()
        val base = cleanBaseUrl(config.serverUrl)

        // A v1 server ignores revisions and can resurrect deleted aliases on the very first push.
        val health = requestJson("$base/api/v1/health", "GET", "", null)
        check(health.optInt("syncVersion", 0) >= SYNC_VERSION) {
            "请先升级 VRTime 服务端，当前版本不支持安全的增量同步"
        }
        val changes = sequence {
            for (session in unsyncedSessions) yield("sessions" to session.toJson())
            for (baseline in unsyncedBaselines) yield("baselines" to baseline.toJson())
            for (alias in unsyncedAliases) yield("aliases" to alias.toJson())
        }
        val ack = if (pullOnly) PushResult(0, 0, 0) else pushChanges(base, config, changes)

        // Read back our own revisions too. A conflict can refer to data older than our cursor.
        val since = if (ack.conflicts > 0) 0L else config.lastPullRevision
        val pull = requestJson("$base/api/v1/sync/pull?sinceRevision=$since", "GET", config.syncToken, null)
        check(pull.getInt("syncVersion") == SYNC_VERSION) { "服务端同步协议不匹配" }
        val revision = pull.getLong("revision")
        // If a database was restored, the server returns a full snapshot at its new revision.
        check(revision >= 0L) { "服务端同步版本异常" }
        val sessions = pull.getJSONArray("sessions").mapRows(revision) { it.toSession() }
        val baselines = pull.getJSONArray("baselines").mapRows(revision) { it.toBaseline() }
        val aliases = pull.getJSONArray("aliases").mapRows(revision) { it.toAlias() }

        SyncPayloadBundle(
            result = SyncResult(
                pushed = ack.sessions,
                pulled = sessions.size,
                pushedBaselines = ack.baselines,
                pulledBaselines = baselines.size,
                serverTimeMs = pull.getLong("serverTimeMs"),
                latencyMs = System.currentTimeMillis() - start,
                revision = revision,
                conflicts = ack.conflicts
            ),
            pulledSessions = sessions,
            pulledBaselines = baselines,
            pulledAliases = aliases
        )
    }

    private data class PushResult(val sessions: Int, val baselines: Int, val conflicts: Int)

    private suspend fun pushChanges(
        base: String,
        config: SyncConfig,
        changes: Sequence<Pair<String, JSONObject>>
    ): PushResult {
        val device = JSONObject().apply {
            put("deviceId", config.deviceId)
            put("deviceName", config.deviceName)
            put("platform", config.platform.apiValue)
            put("appVersion", BuildConfig.VERSION_NAME)
        }
        fun newBatch() = JSONObject().apply {
            put("syncVersion", SYNC_VERSION)
            put("device", device)
            put("sessions", JSONArray())
            put("baselines", JSONArray())
            put("aliases", JSONArray())
        }

        var batch = newBatch()
        val headerBytes = batch.toString().toByteArray().size
        var bytes = headerBytes
        var count = 0
        var sessions = 0
        var baselines = 0
        var conflicts = 0

        suspend fun sendBatch() {
            val ack = requestJson("$base/api/v1/sync/push", "POST", config.syncToken, batch.toString())
            check(ack.getInt("syncVersion") == SYNC_VERSION) { "服务端同步协议不匹配" }
            val acceptedSessions = ack.getInt("accepted")
            val acceptedBaselines = ack.getInt("acceptedBaselines")
            val acceptedAliases = ack.getInt("acceptedAliases")
            val batchConflicts = ack.getInt("conflicts")
            check(
                ack.getInt("rejected") == 0 &&
                    acceptedSessions in 0..batch.getJSONArray("sessions").length() &&
                    acceptedBaselines in 0..batch.getJSONArray("baselines").length() &&
                    acceptedAliases in 0..batch.getJSONArray("aliases").length() &&
                    batchConflicts in 0..count &&
                    acceptedSessions + acceptedBaselines + acceptedAliases + batchConflicts == count
            ) { "同步回执不完整或有记录被拒绝，已保留待同步数据" }
            sessions += acceptedSessions
            baselines += acceptedBaselines
            conflicts += batchConflicts
        }

        for ((key, row) in changes) {
            val rowBytes = row.toString().toByteArray().size + 1 // Include a possible comma.
            require(headerBytes + rowBytes <= MAX_BATCH_BYTES) { "单条记录过大，无法同步" }
            if (count == MAX_BATCH_ROWS || bytes + rowBytes > MAX_BATCH_BYTES) {
                sendBatch()
                batch = newBatch()
                count = 0
                bytes = headerBytes
            }
            batch.getJSONArray(key).put(row)
            bytes += rowBytes
            count++
        }
        // Empty pushes register the device even when it has no local changes.
        sendBatch()
        return PushResult(sessions, baselines, conflicts)
    }

    // Revisions and baseline timestamps are assigned by the server, not part of the edit.
    internal fun fingerprint(row: PlaySession) = digest(row.copy(revision = 0).toJson())
    internal fun fingerprint(row: LegacyBaseline) = digest(row.copy(revision = 0, updatedAtMs = 0).toJson())
    internal fun fingerprint(row: GameAlias) = digest(row.copy(revision = 0).toJson())

    private fun digest(json: JSONObject): String = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(json.toString().toByteArray())
    )

    private fun PlaySession.toJson() = JSONObject().apply {
        put("sessionId", sessionId)
        put("deviceId", deviceId)
        put("deviceName", deviceName)
        put("platform", platform.apiValue)
        put("packageName", packageName)
        put("appName", appName)
        put("category", category.apiValue)
        put("startTimeMs", startTimeMs)
        put("endTimeMs", endTimeMs)
        put("durationMs", durationMs)
        put("localDate", localDate)
        put("streamingClient", streamingClient)
        put("revision", revision)
        put("deleted", deleted)
    }

    private fun LegacyBaseline.toJson() = JSONObject().apply {
        put("baselineId", baselineId)
        put("platform", platform.apiValue)
        put("packageName", packageName)
        put("appName", appName)
        put("category", category.apiValue)
        put("durationMs", durationMs)
        put("source", source.apiValue)
        put("note", note)
        put("updatedAtMs", updatedAtMs)
        put("cumulativeMs", cumulativeMs)
        put("coveredFromMs", coveredFromMs)
        put("coveredUntilMs", coveredUntilMs)
        put("revision", revision)
        put("deleted", deleted)
    }

    private fun GameAlias.toJson() = JSONObject().apply {
        put("packageName", packageName)
        put("canonicalId", canonicalId)
        put("displayName", displayName)
        put("revision", revision)
        put("deleted", deleted)
    }

    private inline fun <T> JSONArray.mapRows(revision: Long, parse: (JSONObject) -> T): List<T> =
        List(length()) { index ->
            val row = getJSONObject(index)
            check(row.getLong("revision") in 1L..revision) { "服务端返回的记录版本异常" }
            parse(row)
        }

    private fun JSONObject.toSession() = PlaySession(
        sessionId = getString("sessionId"),
        deviceId = getString("deviceId"),
        deviceName = optString("deviceName", getString("deviceId")),
        platform = DevicePlatform.fromApi(getString("platform")),
        packageName = getString("packageName"),
        appName = optString("appName", getString("packageName")),
        category = AppCategory.fromApi(getString("category")),
        startTimeMs = getLong("startTimeMs"),
        endTimeMs = getLong("endTimeMs"),
        durationMs = getLong("durationMs"),
        localDate = getString("localDate"),
        streamingClient = optString("streamingClient", ""),
        synced = true,
        revision = getLong("revision"),
        deleted = getBoolean("deleted")
    )

    private fun JSONObject.toBaseline(): LegacyBaseline {
        val source = LegacySource.fromApi(getString("source"))
        val duration = getLong("durationMs")
        val cumulative = optLong("cumulativeMs", 0L)
        // The server hides fully covered Steam snapshots from older clients. Keep the
        // original total for a future recalculation if an overlapping session is corrected.
        val covered = source == LegacySource.STEAM_IMPORT && duration == 0L && cumulative > 0L
        return LegacyBaseline(
            baselineId = getString("baselineId"),
            platform = DevicePlatform.fromApi(getString("platform")),
            packageName = getString("packageName"),
            appName = optString("appName", getString("packageName")),
            category = AppCategory.fromApi(getString("category")),
            durationMs = duration,
            source = source,
            note = optString("note", ""),
            updatedAtMs = getLong("updatedAtMs"),
            synced = true,
            cumulativeMs = cumulative,
            coveredFromMs = optLong("coveredFromMs", 0L),
            coveredUntilMs = optLong("coveredUntilMs", 0L),
            revision = getLong("revision"),
            deleted = getBoolean("deleted") && !covered
        )
    }

    private fun JSONObject.toAlias(): GameAlias {
        val pkg = getString("packageName").trim().lowercase()
        val canonicalId = optString("canonicalId", "").trim()
        val displayName = optString("displayName", "").trim()
        val deleted = getBoolean("deleted")
        check(pkg.isNotBlank() && (deleted || (canonicalId.isNotBlank() && displayName.isNotBlank()))) {
            "服务端游戏别名不完整"
        }
        return GameAlias(pkg, canonicalId, displayName, revision = getLong("revision"), deleted = deleted)
    }

    private suspend fun <T> request(block: suspend () -> T): Result<T> = withContext(Dispatchers.IO) {
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun cleanBaseUrl(raw: String): String {
        val base = raw.trim().trimEnd('/')
        val url = URL(base)
        require(url.host.isNotBlank() && url.userInfo == null && url.query == null && url.ref == null) {
            "云端同步服务地址无效"
        }
        require(url.protocol == "https" || (BuildConfig.DEBUG && url.protocol == "http")) {
            "同步服务必须使用 HTTPS"
        }
        return base
    }

    private fun parseAuthSession(resp: JSONObject): AuthSession {
        val token = resp.getString("token")
        val user = parseUser(resp.getJSONObject("user"))
        return AuthSession(token = token, user = user)
    }

    private fun parseUser(obj: JSONObject): AccountProfile = AccountProfile(
        userId = obj.getString("userId"),
        username = obj.getString("username"),
        email = obj.optString("email", ""),
        displayName = obj.optString("displayName", obj.getString("username")),
        isLegacy = obj.optBoolean("isLegacy", false)
    )

    private suspend fun requestJson(url: String, method: String, token: String, body: String?): JSONObject =
        requestBody(url, method, token, body, "application/json") {
            JSONObject(it.bufferedReader(Charsets.UTF_8).readText())
        }

    private suspend fun <T> requestBody(
        url: String, method: String, token: String, body: String?, accept: String, read: (InputStream) -> T
    ): T {
        currentCoroutineContext().ensureActive()
        val bytes = body?.toByteArray(Charsets.UTF_8)
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 8_000
            readTimeout = 15_000
            setRequestProperty("Accept", accept)
            if (token.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer $token")
            }
            if (bytes != null) {
                doOutput = true
                setFixedLengthStreamingMode(bytes.size)
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (bytes != null) conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            if (code == 401 && token.isNotBlank()) {
                throw IllegalStateException("登录凭证已失效，请重新绑定账号")
            }
            if (code !in 200..299) {
                val text = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                val msg = runCatching { JSONObject(text).optString("error") }.getOrDefault("")
                throw IllegalStateException(msg.ifBlank { "请求失败 (HTTP $code)" })
            }
            return conn.inputStream.use(read)
        } finally {
            conn.disconnect()
        }
    }
}
