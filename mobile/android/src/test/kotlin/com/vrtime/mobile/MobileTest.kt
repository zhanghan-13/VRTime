package com.vrtime.mobile

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class MobileTest {
    @Test fun dateRangesMatchGregorianCalendar() {
        for (year in listOf(1900, 2000, 2024, 2026, 2100)) {
            for (month in 1..12) {
                val first = LocalDate.of(year, month, 1)
                val m = Month.of(first.toString())
                assertEquals(first.lengthOfMonth(), m.days)
                assertEquals(first.dayOfWeek.value - 1, m.firstWeekday)
                val dates = recentDays(first.toString(), 182)
                assertEquals(first.minusDays(181).toString(), dates.first())
                assertEquals(first.toString(), dates.last())
                assertEquals(182, dates.toSet().size)
            }
        }
    }

    @Test fun timestampsUseServerTimezoneAndKeepMidnightCrossing() {
        val play = Play(57540_000, 57660_000, 120_000, "PICO")
        assertEquals("23:59 – 00:01 (+1 天)", interval(play, 480))
        assertEquals("10:29 – 10:31", interval(play, -330))
        assertEquals("UTC−05:30", zone(-330))
    }

    @Test fun durationRoundsEachTotalOnlyAfterTheFirstMinute() {
        assertEquals("0 分钟", duration(0))
        assertEquals("不足 1 分钟", duration(1))
        assertEquals("不足 1 分钟", duration(59_999))
        assertEquals("1 分钟", duration(60_000))
        assertEquals("1 分钟", duration(89_999))
        assertEquals("2 分钟", duration(90_000))
        assertEquals("59 分钟", duration(3_569_999))
        assertEquals("1 小时", duration(3_570_000))
        assertEquals("1 小时 1 分", duration(3_630_000))
    }

    @Test fun originIsBoundToAccountAndDebugIsLocalOnly() {
        assertEquals("https://vr.example.com", validOrigin(" https://vr.example.com/ ", false))
        assertEquals("http://127.0.0.1:18965", validOrigin("http://127.0.0.1:18965", true))
        assertThrows(RequestError::class.java) { validOrigin("http://127.0.0.1:18965", false) }
        for (bad in listOf("http://vr.example.com", "https://a@b", "https://invalid:99999",
            "https://x/path", "http://localhost.evil", "https://host?token", "https://x#fragment")) {
            assertThrows(RequestError::class.java) { validOrigin(bad, true) }
        }
    }

    private class TestDevice : Device {
        override val allowLoopback = true
        var response = ""
        var responses = mapOf<String, String>()
        var code = 200
        var saved = ""
        var endpoint = ""
        var credential = ""
        var payload = ""
        var methodName = ""
        override suspend fun send(url: String, method: String, token: String, body: String): Reply {
            endpoint = url
            credential = token
            payload = body
            methodName = method
            return Reply(code, (responses[url.substringAfter("/api/v1/")] ?: response).encodeToByteArray())
        }
        override fun storeSession(value: String): Boolean { saved = value; return true }
        override fun readSession() = saved
        override fun decodeQr(bytes: ByteArray): ImageBitmap = error("Not used")
        override suspend fun shareCard(image: ImageBitmap) = error("Not used")
        override fun copyLink(link: String) = error("Not used")
    }

    @Test fun defaultOriginOnlyAppliesToNewLogins() = runBlocking {
        val d = TestDevice()
        val custom = Session("https://own.example.com", "existing-token")
        d.storeSession(custom.encode())
        val old = Client(d, checkNotNull(Session.restore(d)))
        d.response = """{"enabled":false}"""
        old.sharing()
        assertEquals("https://own.example.com/api/v1/share", d.endpoint)
        assertEquals(custom.token, d.credential)

        d.response = """{"token":"new-token"}"""
        val fresh = Client.login(d, DEFAULT_ORIGIN, "owner", "password", false)
        assertEquals("https://vrtime.bugdesigner.cn/api/v1/auth/login", d.endpoint)
        assertEquals("", d.credential)
        assertEquals(Session(DEFAULT_ORIGIN, "new-token"), fresh.session)
    }

    @Test fun publicUrlCannotRedirectLoginOrQrCredentials() = runBlocking {
        val local = "http://127.0.0.1:18965"
        val d = TestDevice()
        d.response = """{"token":"private-login"}"""
        val c = Client.login(d, local, "owner", "password", false)
        assertEquals("$local/api/v1/auth/login", d.endpoint)
        assertEquals("", d.credential)
        d.storeSession(c.session.encode())
        assertFalse(d.saved.contains("password"))
        assertEquals(c.session, Session.restore(d))
        d.response = """{"enabled":true,"token":"guest","displayName":"player","showTimes":false,"publicUrl":"https://visit.example.com"}"""
        val link = checkNotNull(c.sharing("player"))
        assertEquals("https://visit.example.com/p/guest", link.link)
        assertEquals("$local/api/v1/share", d.endpoint)
        assertEquals("private-login", d.credential)
        assertFalse(Json.parseToJsonElement(d.payload).jsonObject.getValue("showTimes").jsonPrimitive.boolean)
        d.response = """{"error":"expired"}"""
        d.code = 409
        val problem = runCatching { c.qr(link) }.exceptionOrNull() as RequestError
        assertEquals(409, problem.status)
        assertEquals("$local/api/v1/share/qr", d.endpoint)
        assertEquals("private-login", d.credential)
        val args = Json.parseToJsonElement(d.payload).jsonObject
        assertEquals("guest", args.getValue("token").jsonPrimitive.content)
        assertEquals("https://visit.example.com", args.getValue("origin").jsonPrimitive.content)
        d.response = """{"enabled":false}"""
        d.code = 200
        c.revoke()
        assertEquals("DELETE", d.methodName)
        assertNull(c.sharing())
        d.response = """{"enabled":true,"token":"new","displayName":"player","showTimes":true}"""
        assertEquals("$local/p/new", c.sharing()?.link)
    }

    @Test fun aggregateDaysHaveTotalsButNoFakeTimes() = runBlocking {
        val d = TestDevice()
        val c = Client(d, Session("https://vr.example.com", "token"))
        d.response = """{"displayName":"Player","today":"2026-12-12","startDate":"2026-06-14",
            "summary":{"totalMs":8400000,"activeDays":1,"last7DaysMs":1200000,"legacyMs":7200000},
            "heatmap":[{"date":"2026-12-12","totalMs":1200000}],
            "apps":[{"appName":"Quest Game","totalMs":8400000,"questMs":1200000,"pcvrMs":7200000,
            "picoMs":0,"androidMs":0,"lastDate":"2026-12-12"}]}"""
        val profile = c.profile()
        assertTrue(profile.calendarGames.isEmpty())
        assertEquals(8400_000, profile.total)
        assertEquals("PCVR", profile.games.single().platforms.first().first)
        d.response = """{"date":"2026-12-12","totalMs":1200000,"tzOffsetMinutes":480,
            "apps":[{"appName":"Quest Game","totalMs":1200000,"sessions":[]}]}"""
        val day = c.day(profile.today)
        assertEquals(profile.week, day.total)
        assertNull(day.games.single().id)
        assertTrue(day.games.single().sessions.isEmpty())
    }

    @Test fun visibilityUpdatesOneGameByIdAndUsesTheLoginOrigin() = runBlocking {
        val device = TestDevice()
        val session = Session("https://server.example.com", "owner-token")
        val client = Client(device, session)
        device.response = """{"games":[{"gameId":"a","appName":"Twin","hidden":false},
            {"gameId":"b","appName":"Twin","hidden":true}]}"""
        val games = client.shareVisibility()
        assertEquals("GET", device.methodName)
        assertEquals(listOf(false, true), games.map { it.hidden })
        device.response = device.response.replace("false", "true")
        assertTrue(client.shareVisibility(games.first().copy(hidden = true)).all { it.hidden })
        assertEquals("https://server.example.com/api/v1/share/visibility", device.endpoint)
        assertEquals(session.token, device.credential)
        assertEquals("POST", device.methodName)
        val posted = Json.parseToJsonElement(device.payload).jsonObject
        assertEquals(setOf("gameId", "hidden"), posted.keys)
        assertEquals("a", posted.getValue("gameId").jsonPrimitive.content)
        assertTrue(posted.getValue("hidden").jsonPrimitive.boolean)
        // A stale response cannot confirm an unhide.
        assertTrue(runCatching { client.shareVisibility(games.first()) }.isFailure)
    }

    @Test fun calendarFiltersByIdentityAndKeepsGlobalTotalsAndUnfilteredDay() {
        val device = TestDevice()
        device.storeSession(Session(DEFAULT_ORIGIN, "token").encode())
        val summary = """{"displayName":"Player","today":"2026-12-12","startDate":"2026-06-14",
            "summary":{"totalMs":9000000,"activeDays":2,"last7DaysMs":600000,"legacyMs":7200000},
            "heatmap":[{"date":"2026-11-08","totalMs":1200000},{"date":"2026-12-12","totalMs":600000}],
            "apps":[],"calendarGames":[
                {"id":"a","appName":"Twin","dailyMs":{"2026-11-08":300000,"2026-12-12":600000}},
                {"id":"b","appName":"Twin","dailyMs":{"2026-11-08":900000}},
                {"id":"old","appName":"Old","dailyMs":{"2024-01-01":1000,"2026-12-12":0}}
            ]}"""
        device.responses = mapOf(
            "me/profile?calendar=annual" to summary,
            "me/profile/day?date=2026-12-12" to """{"date":"2026-12-12","totalMs":600000,"tzOffsetMinutes":480,
                "apps":[{"gameId":"a","appName":"Twin","totalMs":600000,"sessions":[]}]}""",
            "me/profile/day?date=2026-11-08" to """{"date":"2026-11-08","totalMs":1200000,"tzOffsetMinutes":480,
                "apps":[{"gameId":"b","appName":"Twin","totalMs":900000,"sessions":[
                    {"platform":"pico","startTimeMs":300000,"endTimeMs":1200000,"durationMs":900000}]},
                    {"gameId":"a","appName":"Twin","totalMs":300000,"sessions":[]}]}"""
        )
        val state = State(device, CoroutineScope(Dispatchers.Unconfined))
        state.refresh()
        assertEquals("", state.error)
        assertNull(state.profile?.year) // The server ignored calendar=annual and returned 182 days.
        assertEquals("2026-12-12", state.profile?.endDate)
        assertEquals("2026-12-12", state.selectedDate)
        assertEquals(listOf("a", "b"), state.profile?.calendarGames?.map { it.id })
        state.filterGame("b")
        assertEquals("2026-11-08", state.selectedDate)
        assertEquals(mapOf("2026-11-08" to 900_000L), state.calendarGame?.dailyMs)
        assertEquals(900_000L, state.day?.total)
        assertEquals("PICO", state.day?.games?.single()?.sessions?.single()?.platform)
        assertEquals(9_000_000L, state.profile?.total)
        assertEquals(1_800_000L, state.profile?.heatmap?.values?.sum())
        state.filterGame("a")
        assertEquals("2026-11-08", state.selectedDate)
        assertEquals(300_000L, state.day?.total)
        assertTrue(state.day!!.games.single().sessions.isEmpty())
        state.filterGame(null)
        assertEquals(1_200_000L, state.day?.total)
        assertEquals(2, state.day?.games?.size)
        state.filterGame("b")
        state.select("2026-12-12")
        assertEquals("2026-12-12", state.day?.date)
        assertTrue(state.day!!.games.isEmpty())
        assertEquals(0L, state.day?.total)
        state.refresh()
        assertEquals("b", state.calendarGame?.id)
        device.responses = device.responses + ("me/profile?calendar=annual" to summary.replace("\"b\"", "\"c\""))
        state.refresh()
        assertNull(state.calendarGame)
        state.filterGame("a")
        device.code = 401
        state.refresh()
        assertNull(state.profile)
        assertNull(state.calendarGame)
        assertNull(state.day)
        assertEquals("", state.selectedDate)
    }

    private val annualPath = "me/profile?calendar=annual"
    private val dayPath = "me/profile/day?calendar=annual&date="

    private fun annualDevice() = TestDevice().apply {
        storeSession(Session(DEFAULT_ORIGIN, "token").encode())
        val summary = """"displayName":"Player","today":"2026-12-20","apps":[],
            "years":[2026,2024],"summary":{"totalMs":420000,"legacyMs":60000,
                "activeDays":1,"lifetimeActiveDays":2,"last7DaysMs":240000}"""
        val current = """{$summary,"year":2026,"startDate":"2026-01-01",
            "heatmap":[{"date":"2026-12-19","totalMs":240000}],"calendarGames":[
                {"id":"a","appName":"Both","years":[2026,2024],"dailyMs":{"2026-12-19":240000}},
                {"id":"b","appName":"Leap","years":[2024],"dailyMs":{}}
            ]}"""
        responses = mapOf(
            annualPath to current,
            "$annualPath&year=2026" to current,
            "$annualPath&year=2024" to """{$summary,"year":2024,"startDate":"2024-01-01",
                "heatmap":[{"date":"2024-02-29","totalMs":120000}],"calendarGames":[
                    {"id":"a","appName":"Both","years":[2026,2024],"dailyMs":{"2024-02-29":30000}},
                    {"id":"b","appName":"Leap","years":[2024],"dailyMs":{"2024-02-29":90000}}
                ]}""",
            dayPath + "2026-12-19" to """{"date":"2026-12-19","totalMs":240000,"tzOffsetMinutes":480,
                "apps":[{"gameId":"a","appName":"Both","totalMs":240000,"sessions":[]}]}""",
            dayPath + "2024-02-29" to """{"date":"2024-02-29","totalMs":120000,"tzOffsetMinutes":480,
                "apps":[{"gameId":"a","appName":"Both","totalMs":30000,"sessions":[]},
                        {"gameId":"b","appName":"Leap","totalMs":90000,"sessions":[]}]}""",
            "me/profile" to """{"displayName":"Player","today":"2026-12-20","startDate":"2026-06-22","apps":[],
                "summary":{"totalMs":420000,"legacyMs":60000,"activeDays":1,"last7DaysMs":240000},
                "heatmap":[{"date":"2026-12-19","totalMs":240000}]}""",
            "share" to """{"enabled":false}""",
            "share/visibility" to """{"games":[{"gameId":"a","appName":"Both","hidden":false}]}""",
            "auth/logout" to "{}"
        )
    }

    @Test fun hidingBeforePublishingRefreshesOnlyTheCardAndNeverReusesItAfterAFailedWrite() {
        val device = annualDevice()
        val state = State(device, CoroutineScope(Dispatchers.Unconfined))
        state.refresh()
        state.goTo(Page.Share)
        assertNull(state.sharing)
        val visible = state.visibility!!.single()
        assertFalse(visible.hidden)
        val hidden = visible.copy(hidden = true)
        device.responses = device.responses + mapOf(
            "share/visibility" to """{"games":[{"gameId":"a","appName":"Both","hidden":true}]}""",
            "me/profile" to """{"displayName":"Player","today":"2026-12-20","startDate":"2026-06-22","apps":[],
                "summary":{"totalMs":0,"legacyMs":0,"activeDays":0,"last7DaysMs":0},"heatmap":[]}"""
        )
        state.updateVisibility(hidden)
        assertEquals(hidden, state.visibility!!.single())
        assertEquals(0L, state.cardProfile?.total)
        assertTrue(state.cardProfile!!.heatmap.isEmpty())
        assertEquals(420_000L, state.profile?.total)
        assertEquals(240_000L, state.day?.total)
        device.code = 503
        state.updateVisibility(visible)
        assertNull(state.cardProfile)
        assertNull(state.visibility)
        assertTrue(state.error.isNotBlank())
        device.code = 200
        state.updateVisibility()
        assertEquals(hidden, state.visibility!!.single())
        assertEquals(0L, state.cardProfile?.total)
        state.logout()
        assertNull(state.visibility)
    }

    @Test fun missingVisibilityNeverShowsAPosterButStillAllowsRevocation() {
        val device = annualDevice()
        device.responses = device.responses - "share/visibility" + (
            "share" to """{"enabled":true,"token":"guest","displayName":"player","showTimes":false}"""
        )
        val state = State(device, CoroutineScope(Dispatchers.Unconfined))
        state.refresh()
        state.goTo(Page.Share)
        assertTrue(state.shareLoaded)
        assertTrue(state.error.isNotBlank())
        assertNotNull(state.sharing)
        assertNull(state.visibility)
        assertNull(state.cardProfile)
        state.revoke()
        assertEquals("DELETE", device.methodName)
        assertNull(state.sharing)
    }

    @Test fun changingGamesAndYearsSkipsGapsAndKeepsTheShareCardOnItsOwnWindow() {
        val device = annualDevice()
        val state = State(device, CoroutineScope(Dispatchers.Unconfined))
        state.refresh()
        assertEquals("", state.error)
        assertEquals(2026, state.profile?.year)
        assertEquals(listOf(2026, 2024), state.profile?.years)
        assertEquals("2026-12-20", state.profile?.endDate)
        state.selectYear(2025)
        assertEquals(2026, state.profile?.year)
        state.filterGame("b")
        assertEquals(listOf(2024), state.calendarGame?.years)
        assertEquals(2024, state.profile?.year)
        assertEquals(2, state.profile?.lifetimeActiveDays)
        assertEquals(1, state.profile?.activeDays)
        assertEquals("2024-12-31", state.profile?.endDate)
        assertEquals("2024-02-29", state.selectedDate)
        assertEquals(90_000L, state.day?.total)
        state.selectYear(2026)
        assertEquals(2024, state.profile?.year)
        state.goTo(Page.Share)
        assertTrue(state.shareLoaded)
        assertEquals("2026-06-22", state.cardProfile?.startDate)
        assertEquals(mapOf("2026-12-19" to 240_000L), state.cardProfile?.heatmap)
        assertEquals(2024, state.profile?.year)
        state.goTo(Page.Calendar)
        state.filterGame("a")
        assertEquals(30_000L, state.day?.total)
        state.selectYear(2026)
        assertEquals("a", state.calendarGame?.id)
        assertEquals("2026-12-19", state.selectedDate)
        assertEquals(240_000L, state.day?.total)
        state.logout()
        assertNull(state.cardProfile)
        assertNull(state.calendarGame)
        assertNull(state.profile)
    }

    @Test fun failedYearRequestPreservesCurrentViewAndRefreshRecoversWhenAHistoryEntryDisappears() {
        val device = annualDevice()
        val state = State(device, CoroutineScope(Dispatchers.Unconfined))
        state.refresh()
        device.code = 503
        state.filterGame("b")
        assertTrue(state.error.isNotBlank())
        assertEquals(2026, state.profile?.year)
        assertNull(state.calendarGame)
        assertEquals("2026-12-19", state.day?.date)
        device.code = 200
        state.selectYear(2024)
        assertEquals("", state.error)
        assertEquals("2024-02-29", state.day?.date)
        device.responses = device.responses + ("$annualPath&year=2024" to
            """{"displayName":"Player","today":"2026-12-20","startDate":"2024-01-01","apps":[],
                "summary":{"totalMs":300000,"legacyMs":60000,"last7DaysMs":240000,
                    "activeDays":0,"lifetimeActiveDays":1},
                "year":2024,"years":[2026],"heatmap":[],"calendarGames":[]}""")
        state.refresh()
        assertEquals(2026, state.profile?.year)
        assertEquals("2026-12-19", state.day?.date)
    }

    @Test fun withoutDatedRecordsTheAnnualCalendarOpensOnTodayAndOffersNoYears() {
        val device = annualDevice()
        device.responses = mapOf(
            annualPath to """{"displayName":"Player","today":"2026-01-01","startDate":"2026-01-01","apps":[],
                "summary":{"totalMs":60000,"legacyMs":60000,"last7DaysMs":0,"activeDays":0,"lifetimeActiveDays":0},
                "year":2026,"years":[],"heatmap":[],"calendarGames":[]}""",
            dayPath + "2026-01-01" to """{"date":"2026-01-01","totalMs":0,"tzOffsetMinutes":480,"apps":[]}"""
        )
        val state = State(device, CoroutineScope(Dispatchers.Unconfined))
        state.refresh()
        assertEquals("", state.error)
        assertTrue(state.profile!!.years.isEmpty())
        assertEquals("2026-01-01", state.selectedDate)
        assertEquals(state.profile?.startDate, state.profile?.endDate)
        assertEquals(0L, state.day?.total)
    }
}
