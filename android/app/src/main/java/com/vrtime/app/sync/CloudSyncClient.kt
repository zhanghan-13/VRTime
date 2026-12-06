package com.vrtime.app.sync

import com.vrtime.app.BuildConfig
import com.vrtime.app.model.AccountProfile
import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.GameAlias
import com.vrtime.app.model.LegacyBaseline
import com.vrtime.app.model.LegacySource
import com.vrtime.app.model.PairingTicket
import com.vrtime.app.model.PlaySession
import com.vrtime.app.model.SyncConfig
import com.vrtime.app.model.SyncResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class AuthSession(
    val token: String,
    val user: AccountProfile
)

data class PairingPollResult(
    val status: String, // pending | approved | consumed | expired
    val token: String? = null,
    val user: AccountProfile? = null
)

data class SyncPayloadBundle(
    val result: SyncResult,
    val pulledSessions: List<PlaySession>,
    val pulledBaselines: List<LegacyBaseline>,
    val pulledAliases: List<GameAlias>
)

/**
 * Zero-dependency HTTP/JSON client supporting:
 * - Multi-user account auth (register, login, logout)
 * - TV/VR-style 6-digit headset pairing (startPairing -> pollPairing)
 * - Bidirectional sync of sessions, legacy baselines, and custom cross-platform game aliases
 */
class CloudSyncClient {

    suspend fun register(
        serverUrl: String,
        username: String,
        password: String,
        email: String,
        displayName: String,
        deviceId: String,
        deviceName: String,
        cachedLanUrl: String = "",
        onLanServerDiscovered: ((String) -> Unit)? = null
    ): Result<AuthSession> = withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject().apply {
                put("username", username.trim())
                put("password", password)
                put("email", email.trim())
                put("displayName", displayName.trim())
                put("clientType", "headset")
                put("deviceId", deviceId)
                put("deviceName", deviceName)
            }.toString()
            executeWithLanFallback(serverUrl, cachedLanUrl, onLanServerDiscovered) { base ->
                val resp = requestJson("$base/api/v1/auth/register", "POST", "", body)
                parseAuthSession(resp)
            }
        }
    }

    suspend fun login(
        serverUrl: String,
        account: String,
        password: String,
        deviceId: String,
        deviceName: String,
        cachedLanUrl: String = "",
        onLanServerDiscovered: ((String) -> Unit)? = null
    ): Result<AuthSession> = withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject().apply {
                put("account", account.trim())
                put("password", password)
                put("clientType", "headset")
                put("deviceId", deviceId)
                put("deviceName", deviceName)
            }.toString()
            executeWithLanFallback(serverUrl, cachedLanUrl, onLanServerDiscovered) { base ->
                val resp = requestJson("$base/api/v1/auth/login", "POST", "", body)
                parseAuthSession(resp)
            }
        }
    }

    suspend fun logout(
        serverUrl: String,
        token: String,
        cachedLanUrl: String = ""
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (token.isNotBlank()) {
                executeWithLanFallback(serverUrl, cachedLanUrl, null) { base ->
                    requestJson("$base/api/v1/auth/logout", "POST", token, "{}")
                }
            }
            Unit
        }
    }

    suspend fun startPairing(
        serverUrl: String,
        deviceId: String,
        deviceName: String,
        platform: DevicePlatform,
        cachedLanUrl: String = "",
        onLanServerDiscovered: ((String) -> Unit)? = null
    ): Result<PairingTicket> = withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject().apply {
                put("deviceId", deviceId)
                put("deviceName", deviceName)
                put("platform", platform.apiValue)
            }.toString()
            executeWithLanFallback(serverUrl, cachedLanUrl, onLanServerDiscovered) { base ->
                val resp = requestJson("$base/api/v1/auth/pair/start", "POST", "", body)
                PairingTicket(
                    code = resp.getString("code"),
                    formattedCode = resp.optString("formattedCode", resp.getString("code")),
                    pollSecret = resp.getString("pollSecret"),
                    expiresAtMs = resp.optLong("expiresAtMs", System.currentTimeMillis() + 600_000L)
                )
            }
        }
    }

    suspend fun pollPairing(
        serverUrl: String,
        pollSecret: String,
        cachedLanUrl: String = "",
        onLanServerDiscovered: ((String) -> Unit)? = null
    ): Result<PairingPollResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val enc = URLEncoder.encode(pollSecret, "UTF-8")
                executeWithLanFallback(serverUrl, cachedLanUrl, onLanServerDiscovered) { base ->
                    val resp = requestJson("$base/api/v1/auth/pair/poll?secret=$enc", "GET", "", null)
                    val status = resp.optString("status", "expired")
                    val token = resp.optString("token", "").ifBlank { null }
                    val userObj = resp.optJSONObject("user")
                    PairingPollResult(
                        status = status,
                        token = token,
                        user = userObj?.let(::parseUser)
                    )
                }
            }
        }

    suspend fun syncBidirectional(
        config: SyncConfig,
        unsyncedSessions: List<PlaySession>,
        unsyncedBaselines: List<LegacyBaseline>,
        onLanServerDiscovered: ((String) -> Unit)? = null
    ): Result<SyncPayloadBundle> = withContext(Dispatchers.IO) {
        runCatching {
            require(config.syncToken.isNotBlank()) { "请先绑定账号后再进行云端同步" }
            val start = System.currentTimeMillis()

            val realSessions = unsyncedSessions.filterNot { it.sessionId.startsWith("demo:") }
            val realBaselines = unsyncedBaselines.filterNot { it.baselineId.startsWith("demo:") }

            val pushPayload = JSONObject().apply {
                put("device", JSONObject().apply {
                    put("deviceId", config.deviceId)
                    put("deviceName", config.deviceName)
                    put("platform", config.platform.apiValue)
                    put("appVersion", BuildConfig.VERSION_NAME)
                })
                put("sessions", JSONArray().apply {
                    for (s in realSessions) {
                        put(JSONObject().apply {
                            put("sessionId", s.sessionId)
                            put("deviceId", s.deviceId)
                            put("deviceName", s.deviceName)
                            put("platform", s.platform.apiValue)
                            put("packageName", s.packageName)
                            put("appName", s.appName)
                            put("category", s.category.apiValue)
                            put("startTimeMs", s.startTimeMs)
                            put("endTimeMs", s.endTimeMs)
                            put("durationMs", s.durationMs)
                            put("localDate", s.localDate)
                            put("streamingClient", s.streamingClient)
                        })
                    }
                })
                put("baselines", JSONArray().apply {
                    for (b in realBaselines) {
                        put(JSONObject().apply {
                            put("baselineId", b.baselineId)
                            put("platform", b.platform.apiValue)
                            put("packageName", b.packageName)
                            put("appName", b.appName)
                            put("category", b.category.apiValue)
                            put("durationMs", b.durationMs)
                            put("source", b.source.apiValue)
                            put("note", b.note)
                            put("updatedAtMs", b.updatedAtMs)
                        })
                    }
                })
                put("aliases", JSONArray().apply {
                    for (a in config.customGameAliases.values) {
                        put(JSONObject().apply {
                            put("packageName", a.packageName)
                            put("canonicalId", a.canonicalId)
                            put("displayName", a.displayName)
                        })
                    }
                })
            }.toString()

            val encodedDev = URLEncoder.encode(config.deviceId, "UTF-8")

            val (pushResp, pullResp) = executeWithLanFallback(
                primaryUrl = config.serverUrl,
                cachedLanUrl = config.discoveredLanUrl,
                onLanServerDiscovered = onLanServerDiscovered
            ) { baseUrl ->
                val pushR = requestJson(
                    url = "$baseUrl/api/v1/sync/push",
                    method = "POST",
                    token = config.syncToken,
                    body = pushPayload
                )
                val pullUrl = "$baseUrl/api/v1/sync/pull?since=${config.lastPullCursorMs}&exclude_device=$encodedDev"
                val pullR = requestJson(
                    url = pullUrl,
                    method = "GET",
                    token = config.syncToken,
                    body = null
                )
                pushR to pullR
            }
            val accepted = pushResp.optInt("accepted", 0)
            val acceptedBaselines = pushResp.optInt("acceptedBaselines", 0)

            val serverTimeMs = pullResp.optLong("serverTimeMs", System.currentTimeMillis())

            val pulledSessions = mutableListOf<PlaySession>()
            val sessionsArr = pullResp.optJSONArray("sessions") ?: JSONArray()
            for (i in 0 until sessionsArr.length()) {
                val obj = sessionsArr.getJSONObject(i)
                if (obj.optBoolean("deleted", false)) continue
                pulledSessions += PlaySession(
                    sessionId = obj.getString("sessionId"),
                    deviceId = obj.getString("deviceId"),
                    deviceName = obj.optString("deviceName", obj.getString("deviceId")),
                    platform = DevicePlatform.fromApi(obj.optString("platform", "android")),
                    packageName = obj.getString("packageName"),
                    appName = obj.optString("appName", obj.getString("packageName")),
                    category = AppCategory.fromApi(obj.optString("category", "standalone")),
                    startTimeMs = obj.getLong("startTimeMs"),
                    endTimeMs = obj.getLong("endTimeMs"),
                    durationMs = obj.getLong("durationMs"),
                    localDate = obj.getString("localDate"),
                    streamingClient = obj.optString("streamingClient", ""),
                    synced = true
                )
            }

            val pulledBaselines = mutableListOf<LegacyBaseline>()
            val baselinesArr = pullResp.optJSONArray("baselines") ?: JSONArray()
            for (i in 0 until baselinesArr.length()) {
                val obj = baselinesArr.getJSONObject(i)
                if (obj.optBoolean("deleted", false)) continue
                pulledBaselines += LegacyBaseline(
                    baselineId = obj.getString("baselineId"),
                    platform = DevicePlatform.fromApi(obj.optString("platform", "android")),
                    packageName = obj.getString("packageName"),
                    appName = obj.optString("appName", obj.getString("packageName")),
                    category = AppCategory.fromApi(obj.optString("category", "standalone")),
                    durationMs = obj.getLong("durationMs"),
                    source = LegacySource.fromApi(obj.optString("source", "manual")),
                    note = obj.optString("note", ""),
                    updatedAtMs = obj.optLong("updatedAtMs", serverTimeMs),
                    synced = true
                )
            }

            val pulledAliases = mutableListOf<GameAlias>()
            val aliasesArr = pullResp.optJSONArray("aliases") ?: JSONArray()
            for (i in 0 until aliasesArr.length()) {
                val obj = aliasesArr.optJSONObject(i) ?: continue
                val pkg = obj.optString("packageName").trim().lowercase()
                val cid = obj.optString("canonicalId").trim()
                val dname = obj.optString("displayName").trim()
                if (pkg.isNotEmpty() && cid.isNotEmpty() && dname.isNotEmpty()) {
                    pulledAliases += GameAlias(pkg, cid, dname)
                }
            }

            val latency = System.currentTimeMillis() - start
            SyncPayloadBundle(
                result = SyncResult(
                    pushed = accepted,
                    pulled = pulledSessions.size,
                    pushedBaselines = acceptedBaselines,
                    pulledBaselines = pulledBaselines.size,
                    serverTimeMs = serverTimeMs,
                    latencyMs = latency
                ),
                pulledSessions = pulledSessions,
                pulledBaselines = pulledBaselines,
                pulledAliases = pulledAliases
            )
        }
    }

    private fun <T> executeWithLanFallback(
        primaryUrl: String,
        cachedLanUrl: String,
        onLanServerDiscovered: ((String) -> Unit)?,
        block: (String) -> T
    ): T {
        val candidates = linkedSetOf<String>()
        val cleanPrimary = cleanBaseUrl(primaryUrl)
        candidates += cleanPrimary
        val cleanCached = cachedLanUrl.trim().trimEnd('/')
        if (cleanCached.startsWith("http://") || cleanCached.startsWith("https://")) {
            candidates += cleanCached
        }

        var lastNetworkError: IOException? = null
        for (base in candidates) {
            try {
                return block(base)
            } catch (io: IOException) {
                lastNetworkError = io
            }
        }

        // All static/cached URLs failed (e.g. USB unplugged while streaming over Wi-Fi).
        // Auto-discover the PC VRTime server over home Wi-Fi / Hotspot LAN via UDP :8788!
        val discovered = LanDiscovery.discoverServerUrl()
        if (!discovered.isNullOrBlank() && discovered !in candidates) {
            onLanServerDiscovered?.invoke(discovered)
            return block(discovered)
        }
        throw lastNetworkError ?: IOException("无法连接到 VRTime 同步服务，请确认电脑端服务已启动并在同一 Wi-Fi 下")
    }

    private fun cleanBaseUrl(raw: String): String {
        val base = raw.trim().trimEnd('/')
        require(base.startsWith("http://") || base.startsWith("https://")) { "云端同步服务配置异常" }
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

    private fun requestJson(url: String, method: String, token: String, body: String?): JSONObject {
        val isLocal = url.contains("://127.0.0.1") || url.contains("://10.0.2.2") || url.contains("://192.168.")
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = if (isLocal) 2_500 else 8_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/json")
            if (token.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer $token")
            }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (body != null) {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.let {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() }
            }.orEmpty()

            if (code == 401) {
                throw IllegalStateException("登录凭证已失效，请重新绑定账号")
            }
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(text).optString("error") }.getOrDefault("")
                throw IllegalStateException(msg.ifBlank { "请求失败 (HTTP $code)" })
            }
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }
}
