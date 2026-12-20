package com.vrtime.app.model

import com.vrtime.app.BuildConfig
import java.time.LocalDate

enum class DevicePlatform(val apiValue: String, val displayName: String) {
    QUEST("quest", "Meta Quest"),
    PICO("pico", "PICO"),
    PCVR("pcvr", "PCVR"),
    ANDROID("android", "其他 VR");

    companion object {
        fun fromApi(value: String?): DevicePlatform =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: ANDROID
    }
}

enum class AppCategory(val apiValue: String, val label: String) {
    STANDALONE("standalone", "一体机原生"),
    STREAMING("streaming", "PCVR 串流");

    companion object {
        fun fromApi(value: String?): AppCategory =
            if (value.equals("streaming", ignoreCase = true)) STREAMING else STANDALONE
    }
}

enum class LegacySource(val apiValue: String, val label: String) {
    HEADSET_USAGE_STATS("headset_usage_stats", "头显历史存量"),
    STEAM_IMPORT("steam_import", "SteamVR 导入"),
    META_ARCHIVE("meta_archive", "Meta 归档"),
    PC_FORENSICS("pc_forensics", "PC 日志抢救"),
    MANUAL("manual", "手动补录");

    companion object {
        fun fromApi(value: String?): LegacySource =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: MANUAL
    }
}

enum class FilterMode(val label: String) {
    ALL("全部设备"),
    QUEST("Meta Quest"),
    PICO("PICO"),
    STREAMING("仅串流")
}

enum class AppSortMode(val label: String) {
    DURATION("按总时长"),
    SESSIONS("按游玩次数"),
    RECENT("按最近游玩")
}

data class GameAlias(
    val packageName: String,
    val canonicalId: String,
    val displayName: String,
    val revision: Long = 0,
    val deleted: Boolean = false
)

data class AccountProfile(
    val userId: String,
    val username: String,
    val email: String = "",
    val displayName: String = username,
    val isLegacy: Boolean = false
)

data class PlaySession(
    val sessionId: String,
    val deviceId: String,
    val deviceName: String,
    val platform: DevicePlatform,
    val packageName: String,
    val appName: String,
    val category: AppCategory,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val durationMs: Long,
    val localDate: String, // YYYY-MM-DD
    val streamingClient: String = "",
    val synced: Boolean = false,
    val revision: Long = 0,
    val deleted: Boolean = false
)

data class LegacyBaseline(
    val baselineId: String,
    val platform: DevicePlatform,
    val packageName: String,
    val appName: String,
    val category: AppCategory,
    val durationMs: Long,
    val source: LegacySource = LegacySource.MANUAL,
    val note: String = "",
    val updatedAtMs: Long = System.currentTimeMillis(),
    val synced: Boolean = false,
    val revision: Long = 0,
    val deleted: Boolean = false,
    val cumulativeMs: Long = 0,
    val coveredFromMs: Long = 0,
    val coveredUntilMs: Long = 0
)

data class HeatmapDay(
    val date: String,
    val totalMs: Long,
    val standaloneMs: Long,
    val streamingMs: Long,
    val sessionCount: Int
)

data class DailyAppGroup(
    val canonicalId: String,
    val appName: String,
    val category: AppCategory,
    val totalMs: Long,
    val streamingMs: Long,
    val questMs: Long,
    val picoMs: Long,
    val pcvrMs: Long,
    val androidMs: Long,
    val platformCount: Int,
    val primaryPlatform: DevicePlatform,
    val primaryDeviceName: String,
    val sessions: List<PlaySession>
)

/** Games span the whole history. Only the selected game's played years can be navigated. */
data class PlayCalendar(
    val today: LocalDate = LocalDate.now(),
    val games: Map<String, String> = emptyMap(),
    private val groupsByYear: Map<Int, Map<String, List<DailyAppGroup>>> = emptyMap(),
    val gameId: String? = null,
    private val preferredYear: Int? = null,
    private val preferredDate: String? = null,
    private val allowEmpty: Boolean = false
) {
    private fun matches(group: DailyAppGroup) = gameId == null || gameId == group.canonicalId

    val years = groupsByYear.filterValues { dates ->
        gameId == null || dates.values.any { it.any(::matches) }
    }.keys.sortedDescending()
    val year = preferredYear?.takeIf { it in years } ?: years.firstOrNull() ?: today.year
    private val groups = groupsByYear[year].orEmpty()
    val dailyMs = groups.mapValues { (_, apps) ->
        apps.sumOf { if (matches(it)) it.totalMs else 0L }
    }.filterValues { it > 0 }
    val selectedDate = preferredDate?.takeIf { allowEmpty || it in dailyMs }
        ?: dailyMs.keys.maxOrNull() ?: today.toString()
    val selectedDayApps = groups[selectedDate].orEmpty().filter(::matches)

    fun selectDate(date: String): PlayCalendar {
        val day = runCatching { LocalDate.parse(date) }.getOrNull() ?: return this
        if (day.year != year || day > today) return this
        return copy(preferredYear = year, preferredDate = date, allowEmpty = true)
    }

    fun selectYear(value: Int): PlayCalendar {
        if (value == year || value !in years) return this
        return copy(preferredYear = value, preferredDate = null, allowEmpty = false)
    }

    fun selectGame(id: String?) =
        copy(gameId = id?.takeIf { it in games }, preferredYear = year, preferredDate = selectedDate, allowEmpty = false)

    fun restore(previous: PlayCalendar, sameDevice: Boolean): PlayCalendar {
        val id = previous.gameId?.takeIf { it in games }
        val next = copy(gameId = id, preferredYear = previous.year, preferredDate = previous.selectedDate)
        return if (sameDevice && previous.allowEmpty && previous.gameId == id && today == previous.today) {
            next.selectDate(previous.selectedDate)
        } else next
    }
}

data class AppStat(
    val canonicalId: String,
    val packageName: String,
    val packages: List<String>,
    val appName: String,
    val category: AppCategory,
    val exactMs: Long,
    val legacyMs: Long,
    val totalMs: Long,
    val questMs: Long,
    val picoMs: Long,
    val pcvrMs: Long,
    val androidMs: Long = 0L,
    val platformCount: Int = 1,
    val sessionCount: Int,
    val lastDate: String,
    val sessions: List<PlaySession>,
    val baselines: List<LegacyBaseline> = emptyList(),
    val isCustomMerged: Boolean = false
)

data class OverviewSummary(
    val todayMs: Long,
    val todaySessions: Int,
    val last7DaysMs: Long,
    val exactWindowMs: Long,
    val legacyMs: Long,
    val totalMs: Long,
    val streamingMs: Long,
    val streamingSharePct: Int,
    val activeDays: Int,
    val currentStreak: Int,
    val longestStreak: Int
)

data class SyncConfig(
    val serverUrl: String = BuildConfig.CLOUD_API_BASE_URL,
    val syncToken: String = "",
    val accountUserId: String = "",
    val accountUsername: String = "",
    val accountDisplayName: String = "",
    val deviceId: String = "",
    val deviceName: String = "我的 VR 头显",
    val platform: DevicePlatform = DevicePlatform.QUEST,
    val lastSyncAtMs: Long = 0L,
    val lastPullRevision: Long = 0L,
    val collectFromMs: Long = 0L,
    val profileId: String = "guest",
    val customStreamingPackages: Set<String> = emptySet(),
    val customGameAliases: Map<String, GameAlias> = emptyMap()
) {
    val isAccountLoggedIn: Boolean
        get() = accountUserId.isNotBlank() && syncToken.startsWith("vrt_")
}

data class SyncResult(
    val pushed: Int,
    val pulled: Int,
    val pushedBaselines: Int,
    val pulledBaselines: Int,
    val serverTimeMs: Long,
    val latencyMs: Long,
    val revision: Long,
    val conflicts: Int = 0
)
