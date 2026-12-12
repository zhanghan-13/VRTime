package com.vrtime.mobile

import kotlin.math.abs

internal fun duration(ms: Long): String {
    val minutes = ms / 60_000 + if (ms % 60_000 >= 30_000) 1 else 0
    val hours = minutes / 60
    return when {
        ms <= 0 -> "0 分钟"
        ms < 60_000 -> "不足 1 分钟"
        hours == 0L -> "$minutes 分钟"
        minutes % 60 == 0L -> "$hours 小时"
        else -> "$hours 小时 ${minutes % 60} 分"
    }
}

private fun Int.padded() = toString().padStart(2, '0')
private fun clock(minutes: Int) = (minutes / 60).padded() + ":" + (minutes % 60).padded()

internal fun zone(offset: Int) = "UTC" + (if (offset < 0) "−" else "+") + clock(abs(offset))

internal fun interval(play: Play, offset: Int): String {
    val start = play.start / 60_000 + offset
    val end = play.end / 60_000 + offset
    val days = end.floorDiv(1440) - start.floorDiv(1440)
    val nextDay = if (days > 0) " (+$days 天)" else ""
    return clock(start.mod(1440)) + " – " + clock(end.mod(1440)) + nextDay
}

/** The server already resolved timezone and day boundaries. Keep calendar math date-only. */
internal data class Month(val year: Int, val month: Int) {
    val key = "$year-" + month.padded()
    val days = when (month) {
        2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }
    // Sakamoto's Gregorian weekday calculation, Monday = 0.
    val firstWeekday: Int get() {
        val y = if (month < 3) year - 1 else year
        val shifts = listOf(0, 3, 2, 5, 0, 3, 5, 1, 4, 6, 2, 4)
        return (y + y / 4 - y / 100 + y / 400 + shifts[month - 1]) % 7
    }

    fun date(day: Int) = key + "-" + day.padded()
    fun next() = if (month == 12) Month(year + 1, 1) else Month(year, month + 1)
    fun previous() = if (month == 1) Month(year - 1, 12) else Month(year, month - 1)

    companion object {
        fun of(date: String) = Month(date.take(4).toInt(), date.substring(5, 7).toInt())
    }
}

internal fun recentDays(ending: String, count: Int): List<String> {
    var month = Month.of(ending)
    var day = ending.takeLast(2).toInt()
    return List(count) {
        if (day == 0) {
            month = month.previous()
            day = month.days
        }
        month.date(day--)
    }.asReversed()
}
