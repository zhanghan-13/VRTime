package com.vrtime.app.model

enum class DevicePlatform(val apiValue: String, val displayName: String) {
    QUEST("quest", "Meta Quest"),
    PICO("pico", "PICO"),
    PCVR("pcvr", "PCVR"),
    ANDROID("android", "Android");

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
    val synced: Boolean = false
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
    val synced: Boolean = false
)

data class HeatmapDay(
    val date: String,
    val totalMs: Long,
    val standaloneMs: Long,
    val streamingMs: Long,
    val sessionCount: Int
)

data class AppStat(
    val packageName: String,
    val appName: String,
    val category: AppCategory,
    val exactMs: Long,
    val legacyMs: Long,
    val totalMs: Long,
    val questMs: Long,
    val picoMs: Long,
    val pcvrMs: Long,
    val sessionCount: Int,
    val lastDate: String,
    val recentSessions: List<PlaySession>,
    val baselines: List<LegacyBaseline> = emptyList()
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
    val serverUrl: String = "http://10.0.2.2:8787",
    val syncToken: String = "vrtime-demo-key",
    val deviceId: String = "",
    val deviceName: String = "我的 VR 头显",
    val platform: DevicePlatform = DevicePlatform.QUEST,
    val demoMode: Boolean = false,
    val lastSyncAtMs: Long = 0L,
    val lastPullCursorMs: Long = 0L,
    val customStreamingPackages: Set<String> = emptySet()
)

data class SyncResult(
    val pushed: Int,
    val pulled: Int,
    val pushedBaselines: Int,
    val pulledBaselines: Int,
    val serverTimeMs: Long,
    val latencyMs: Long
)
