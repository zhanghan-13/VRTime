package com.vrtime.mobile

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.serialization.json.*

internal const val DEFAULT_ORIGIN = "https://vrtime.bugdesigner.cn"

/** The native layer must refuse redirects and never send a header to a second host. */
internal interface Device {
    val allowLoopback: Boolean
    suspend fun send(url: String, method: String, token: String, body: String): Reply
    fun decodeQr(bytes: ByteArray): ImageBitmap
    suspend fun shareCard(image: ImageBitmap)
    fun copyLink(link: String)
    fun readSession(): String
    fun storeSession(value: String): Boolean
}

internal data class Reply(val status: Int, val bytes: ByteArray)
internal class RequestError(val status: Int, message: String) : Exception(message)

internal data class Session(val origin: String, val token: String) {
    fun encode() = buildJsonObject { put("origin", origin); put("token", token) }.toString()

    companion object {
        fun restore(device: Device): Session? = runCatching {
            val saved = Json.parseToJsonElement(device.readSession()).jsonObject
            Session(validOrigin(saved.string("origin"), device.allowLoopback), saved.string("token"))
        }.getOrNull()
    }
}

// Keep the selected origin and the credential inseparable throughout a session.
internal fun validOrigin(input: String, allowLoopback: Boolean): String {
    val value = input.trim().trimEnd('/')
    val parts = Regex("""(https?)://([a-zA-Z0-9.-]+|\[[a-fA-F0-9:]+\])(?::([0-9]{1,5}))?""")
        .matchEntire(value)?.groupValues
    if (parts == null || parts[3].ifEmpty { "443" }.toInt() !in 1..65535 ||
        (parts[1] != "https" && !(allowLoopback && parts[2] in listOf("127.0.0.1", "localhost")))) {
        throw RequestError(0, "请填写 HTTPS 服务根地址，去掉路径和查询参数")
    }
    return value
}

internal data class Profile(
    val owner: String, val today: String, val startDate: String,
    val total: Long, val week: Long, val activeDays: Int, val legacy: Long,
    val heatmap: Map<String, Long>, val games: List<Game>, val calendarGames: List<CalendarGame>,
    val year: Int?, val years: List<Int>, val lifetimeActiveDays: Int?
) {
    val endDate = if (year == null) today else minOf(today, "$year-12-31")
}
internal data class CalendarGame(
    val id: String, val name: String, val dailyMs: Map<String, Long>, val years: List<Int>
)
internal data class Game(
    val name: String, val total: Long, val lastDate: String,
    val platforms: List<Pair<String, Long>>
)
internal data class Day(val date: String, val total: Long, val offset: Int, val games: List<DayGame>) {
    fun forGame(id: String?): Day {
        if (id == null) return this
        val matching = games.filter { it.id == id }
        return copy(total = matching.sumOf { it.total }, games = matching)
    }
}
internal data class DayGame(val id: String?, val name: String, val total: Long, val sessions: List<Play>)
internal data class Play(val start: Long, val end: Long, val duration: Long, val platform: String)
internal data class GameVisibility(val id: String, val name: String, val hidden: Boolean)
internal data class Sharing(val token: String, val nickname: String, val times: Boolean, val origin: String) {
    val link get() = "$origin/p/$token"
}
private val platformLabels = mapOf("pico" to "PICO", "quest" to "Quest", "pcvr" to "PCVR", "android" to "Android")

private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content
private fun JsonObject.long(key: String) = getValue(key).jsonPrimitive.long
private fun JsonObject.objects(key: String) = getValue(key).jsonArray.map { it.jsonObject }
private fun JsonObject.years() = this["years"]?.jsonArray.orEmpty().map { it.jsonPrimitive.int }

internal class Client(private val device: Device, val session: Session) {
    private suspend fun request(path: String, method: String, body: JsonObject?): ByteArray {
        val reply = device.send(session.origin + "/api/v1/" + path, method, session.token, body?.toString().orEmpty())
        if (reply.status !in 200..299) {
            val message = when (reply.status) {
                401 -> "登录已过期，请重新登录"
                404 -> "服务器未提供这个接口，请检查地址或升级服务端"
                409 -> "分享链接已变更，请刷新"
                else -> runCatching {
                    Json.parseToJsonElement(reply.bytes.decodeToString()).jsonObject.string("error").take(160)
                }.getOrDefault("连接失败，请检查服务地址和网络")
            }
            throw RequestError(reply.status, message)
        }
        return reply.bytes
    }

    private suspend fun json(path: String, method: String = "GET", body: JsonObject? = null): JsonObject =
        Json.parseToJsonElement(request(path, method, body).decodeToString()).jsonObject

    companion object {
        suspend fun login(device: Device, address: String, account: String, password: String, register: Boolean): Client {
            val origin = validOrigin(address, device.allowLoopback)
            val auth = Client(device, Session(origin, ""))
            val result = auth.json(if (register) "auth/register" else "auth/login", "POST", buildJsonObject {
                put(if (register) "username" else "account", account.trim())
                put("password", password)
                put("clientType", "mobile")
            })
            return Client(device, Session(origin, result.string("token")))
        }
    }

    suspend fun logout() { json("auth/logout", "POST", buildJsonObject {}) }

    // Sharing keeps the original rolling window even when viewing a previous year.
    suspend fun profile() = parseProfile(json("me/profile"))

    suspend fun calendar(year: Int? = null) =
        parseProfile(json("me/profile?calendar=annual" + (year?.let { "&year=$it" } ?: "")))

    private fun parseProfile(data: JsonObject): Profile {
        val summary = data.getValue("summary").jsonObject
        val year = data["year"]?.jsonPrimitive?.intOrNull
        val heatmap = data.objects("heatmap").associate { it.string("date") to it.long("totalMs") }
        // Keep games played only in other years. Older servers just return the rolling window.
        val calendarGames = data["calendarGames"]?.jsonArray.orEmpty().mapNotNull { entry ->
            val game = entry.jsonObject
            val days = game.getValue("dailyMs").jsonObject.mapValues { it.value.jsonPrimitive.long }
                .filter { (date, ms) -> date in heatmap && ms > 0 }
            val years = game.years()
            if (days.isEmpty() && years.isEmpty()) null
            else CalendarGame(game.string("id"), game.string("appName"), days, years)
        }
        return Profile(
            data.string("displayName"), data.string("today"), data.string("startDate"),
            summary.long("totalMs"), summary.long("last7DaysMs"), summary.long("activeDays").toInt(),
            summary.long("legacyMs"),
            heatmap,
            data.objects("apps").map { app ->
                Game(app.string("appName"), app.long("totalMs"), app.string("lastDate"),
                    platformLabels.map { (key, label) -> label to app.long(key + "Ms") }
                        .filter { it.second > 0 }.sortedByDescending { it.second })
            }, calendarGames, year, data.years(), summary["lifetimeActiveDays"]?.jsonPrimitive?.intOrNull
        )
    }

    suspend fun day(date: String, annual: Boolean = false): Day {
        val data = json("me/profile/day?" + (if (annual) "calendar=annual&" else "") + "date=$date")
        return Day(data.string("date"), data.long("totalMs"), data.long("tzOffsetMinutes").toInt(),
            data.objects("apps").map { app ->
                DayGame(app["gameId"]?.jsonPrimitive?.contentOrNull, app.string("appName"), app.long("totalMs"), app.objects("sessions").map {
                    Play(it.long("startTimeMs"), it.long("endTimeMs"), it.long("durationMs"),
                        platformLabels[it.string("platform")] ?: "VR")
                })
            })
    }

    suspend fun sharing(nickname: String? = null, times: Boolean = false, rotate: Boolean = false): Sharing? {
        val settings = if (nickname == null) json("share") else json("share", "POST", buildJsonObject {
            put("displayName", nickname.trim())
            put("showTimes", times)
            put("rotate", rotate)
        })
        if (!settings.getValue("enabled").jsonPrimitive.boolean) return null
        val publicUrl = settings["publicUrl"]?.jsonPrimitive?.contentOrNull?.trimEnd('/').orEmpty()
        return Sharing(settings.string("token"), settings.string("displayName"),
            settings.getValue("showTimes").jsonPrimitive.boolean, publicUrl.ifBlank { session.origin })
    }

    suspend fun shareVisibility(change: GameVisibility? = null): List<GameVisibility> {
        val path = "share/visibility"
        val data = if (change == null) json(path) else json(path, "POST", buildJsonObject {
            put("gameId", change.id)
            put("hidden", change.hidden)
        })
        val games = data.objects("games").map {
            GameVisibility(it.string("gameId"), it.string("appName"), it.getValue("hidden").jsonPrimitive.boolean)
        }
        check(change == null || games.any { it.id == change.id && it.hidden == change.hidden })
        return games
    }

    suspend fun qr(share: Sharing): ImageBitmap {
        val png = request("share/qr", "POST", buildJsonObject {
            put("origin", share.origin)
            put("token", share.token)
        })
        return device.decodeQr(png)
    }

    suspend fun revoke() { json("share", "DELETE") }
}
