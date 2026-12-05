package com.vrtime.app.sync

import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.LegacyBaseline
import com.vrtime.app.model.LegacySource
import com.vrtime.app.model.PlaySession
import com.vrtime.app.model.SyncConfig
import com.vrtime.app.model.SyncResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class SyncPayloadBundle(
    val result: SyncResult,
    val pulledSessions: List<PlaySession>,
    val pulledBaselines: List<LegacyBaseline>
)

/**
 * Lightweight HTTP/JSON client (zero external dependencies) that syncs both
 * exact VR sessions and multi-year historical baselines bidirectionally.
 */
class CloudSyncClient {

    suspend fun syncBidirectional(
        config: SyncConfig,
        unsyncedSessions: List<PlaySession>,
        unsyncedBaselines: List<LegacyBaseline>
    ): Result<SyncPayloadBundle> = withContext(Dispatchers.IO) {
        runCatching {
            val baseUrl = config.serverUrl.trim().trimEnd('/')
            require(baseUrl.startsWith("http://") || baseUrl.startsWith("https://")) {
                "云端同步服务配置异常"
            }
            val start = System.currentTimeMillis()

            val realSessions = unsyncedSessions.filterNot { it.sessionId.startsWith("demo:") }
            val realBaselines = unsyncedBaselines.filterNot { it.baselineId.startsWith("demo:") }

            val pushPayload = JSONObject().apply {
                put("device", JSONObject().apply {
                    put("deviceId", config.deviceId)
                    put("deviceName", config.deviceName)
                    put("platform", config.platform.apiValue)
                    put("appVersion", "1.1.0")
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
            }

            val pushResp = requestJson(
                url = "$baseUrl/api/v1/sync/push",
                method = "POST",
                token = config.syncToken,
                body = pushPayload.toString()
            )
            val accepted = pushResp.optInt("accepted", 0)
            val acceptedBaselines = pushResp.optInt("acceptedBaselines", 0)

            val encodedDev = URLEncoder.encode(config.deviceId, "UTF-8")
            val pullUrl = "$baseUrl/api/v1/sync/pull?since=${config.lastPullCursorMs}&exclude_device=$encodedDev"
            val pullResp = requestJson(
                url = pullUrl,
                method = "GET",
                token = config.syncToken,
                body = null
            )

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
                pulledBaselines = pulledBaselines
            )
        }
    }

    private fun requestJson(url: String, method: String, token: String, body: String?): JSONObject {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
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
                throw IllegalStateException("同步口令不正确，请核对后重试")
            }
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(text).optString("error") }.getOrDefault("")
                throw IllegalStateException(msg.ifBlank { "同步失败 (HTTP $code)" })
            }
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }
}
