package com.vrtime.app.sync

import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.DevicePlatform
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

/**
 * Lightweight HTTP/JSON client (zero external dependencies) that syncs VR sessions
 * bidirectionally with the self-hosted Aliyun VRPulse backend.
 */
class CloudSyncClient {

    suspend fun checkHealth(serverUrl: String): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val start = System.currentTimeMillis()
            val url = "${serverUrl.trim().trimEnd('/')}/api/v1/health"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 6_000
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("服务器返回状态码 $code")
                }
                System.currentTimeMillis() - start
            } finally {
                conn.disconnect()
            }
        }
    }

    suspend fun syncBidirectional(
        config: SyncConfig,
        unsyncedSessions: List<PlaySession>
    ): Result<Pair<SyncResult, List<PlaySession>>> = withContext(Dispatchers.IO) {
        runCatching {
            val baseUrl = config.serverUrl.trim().trimEnd('/')
            require(baseUrl.startsWith("http://") || baseUrl.startsWith("https://")) {
                "服务器地址需以 http:// 或 https:// 开头"
            }
            val start = System.currentTimeMillis()

            // 1. Push local sessions (filter out demo sessions so real cloud stays clean)
            val realToPush = unsyncedSessions.filterNot { it.sessionId.startsWith("demo:") }
            val pushPayload = JSONObject().apply {
                put("device", JSONObject().apply {
                    put("deviceId", config.deviceId)
                    put("deviceName", config.deviceName)
                    put("platform", config.platform.apiValue)
                    put("appVersion", "1.0.0")
                })
                put("sessions", JSONArray().apply {
                    for (s in realToPush) {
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
            }

            val pushResp = requestJson(
                url = "$baseUrl/api/v1/sync/push",
                method = "POST",
                token = config.syncToken,
                body = pushPayload.toString()
            )
            val accepted = pushResp.optInt("accepted", 0)

            // 2. Pull sessions from all devices updated since last cursor
            val encodedDev = URLEncoder.encode(config.deviceId, "UTF-8")
            val pullUrl = "$baseUrl/api/v1/sync/pull?since=${config.lastPullCursorMs}&exclude_device=$encodedDev"
            val pullResp = requestJson(
                url = pullUrl,
                method = "GET",
                token = config.syncToken,
                body = null
            )

            val serverTimeMs = pullResp.optLong("serverTimeMs", System.currentTimeMillis())
            val pulledArray = pullResp.optJSONArray("sessions") ?: JSONArray()
            val pulledSessions = mutableListOf<PlaySession>()
            for (i in 0 until pulledArray.length()) {
                val obj = pulledArray.getJSONObject(i)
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

            val latency = System.currentTimeMillis() - start
            Pair(
                SyncResult(
                    pushed = accepted,
                    pulled = pulledSessions.size,
                    serverTimeMs = serverTimeMs,
                    latencyMs = latency
                ),
                pulledSessions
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
                throw IllegalStateException("同步密钥 (Token) 验证失败，请检查配置")
            }
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(text).optString("error") }.getOrDefault("")
                throw IllegalStateException(msg.ifBlank { "同步请求失败 (HTTP $code)" })
            }
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }
}
