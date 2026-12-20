package com.vrtime.app.sync

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.io.InputStream
import java.net.URI
import java.net.URL
import java.time.LocalDate

// The public name is intentionally independent of account username, display name and device name.
internal class ShareSettings(
    val name: String = "VR 玩家",
    val showTimes: Boolean = false,
    val token: String = "",
    publicUrl: String = ""
) {
    val enabled get() = token.isNotBlank()

    // A public URL affects visitor links only. All authenticated requests stay at the sync server.
    private val visitorOrigin = publicUrl.trim().trimEnd('/').takeIf { raw ->
        val uri = runCatching { URI(raw) }.getOrNull() ?: return@takeIf false
        uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.userInfo == null &&
            uri.rawPath.isNullOrEmpty() && uri.query == null && uri.fragment == null &&
            (uri.port == -1 || uri.port in 1..65535) && !raw.endsWith(':')
    }

    fun origin(server: String) = visitorOrigin ?: server.trim().trimEnd('/')

    fun link(server: String): String {
        check(enabled)
        return "${origin(server)}/p/$token"
    }

    companion object {
        fun parse(obj: JSONObject): ShareSettings {
            val publicUrl = obj.optString("publicUrl")
            if (!obj.getBoolean("enabled")) return ShareSettings(publicUrl = publicUrl)
            val token = obj.getString("token")
            check(token.matches(Regex("[A-Za-z0-9_-]{32}"))) { "服务端返回的分享链接无效" }
            return ShareSettings(obj.getString("displayName"), obj.getBoolean("showTimes"), token, publicUrl)
        }

        fun localOnly(server: String): Boolean {
            val host = runCatching { URL(server).host.lowercase().trim('[', ']', '.') }.getOrNull()
                ?: return true
            return host == "localhost" || host.startsWith("127.") || host == "::1" ||
                host == "0.0.0.0" || host == "10.0.2.2"
        }
    }
}

internal data class RankedApp(val name: String, val totalMs: Long)
internal data class GameVisibility(val id: String, val name: String, val hidden: Boolean)

internal class ShareCardData(
    val today: LocalDate,
    val totalMs: Long,
    val last7DaysMs: Long,
    val days: Map<LocalDate, Long>,
    val topApps: List<RankedApp>,
    val qr: Bitmap?
) {
    companion object {
        fun parse(profile: JSONObject, qr: Bitmap?): ShareCardData {
            val summary = profile.getJSONObject("summary")
            val heatmap = profile.getJSONArray("heatmap")
            val apps = profile.getJSONArray("apps")
            return ShareCardData(
                LocalDate.parse(profile.getString("today")),
                summary.getLong("totalMs"),
                summary.getLong("last7DaysMs"),
                buildMap {
                    repeat(heatmap.length()) { i ->
                        val day = heatmap.getJSONObject(i)
                        put(LocalDate.parse(day.getString("date")), day.getLong("totalMs"))
                    }
                },
                List(minOf(3, apps.length())) { i ->
                    val app = apps.getJSONObject(i)
                    RankedApp(app.getString("appName"), app.getLong("totalMs"))
                },
                qr
            )
        }

        fun decodeQr(stream: InputStream): Bitmap {
            val input = stream.buffered()
            input.mark(64 * 1024)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeStream(input, null, bounds)
            check(bounds.outMimeType == "image/png" && bounds.outWidth in 1..2048 &&
                bounds.outWidth == bounds.outHeight) { "二维码格式无效" }
            input.reset()
            return checkNotNull(BitmapFactory.decodeStream(input)) { "二维码读取失败" }
        }
    }
}
