package com.vrtime.app.data

import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.LegacyBaseline
import com.vrtime.app.model.LegacySource
import com.vrtime.app.model.PlaySession
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random

/**
 * Generates deterministic multi-device VR demo data (Meta Quest 3 + PICO 4 Ultra + PCVR streaming)
 * using real platform-specific package names so cross-platform game unification (e.g. VRChat across
 * Quest + PICO + Steam PCVR) is visible right out of the box.
 */
object DemoDataGenerator {

    private data class DemoApp(
        val questPkg: String,
        val picoPkg: String,
        val name: String,
        val category: AppCategory,
        val platforms: List<DevicePlatform>,
        val streamLabel: String = ""
    )

    private val demoApps = listOf(
        DemoApp("com.beatgames.beatsaber", "com.beatgames.beatsaber", "Beat Saber", AppCategory.STANDALONE, listOf(DevicePlatform.QUEST, DevicePlatform.PICO)),
        DemoApp("com.VirtualDesktop.Android", "com.VirtualDesktop.Android", "Virtual Desktop", AppCategory.STREAMING, listOf(DevicePlatform.QUEST, DevicePlatform.PICO), "Virtual Desktop"),
        DemoApp("com.picovr.picostreamassistant", "com.picovr.picostreamassistant", "PICO 互联", AppCategory.STREAMING, listOf(DevicePlatform.PICO), "PICO 互联"),
        DemoApp("com.valvesoftware.steamlinkvr", "com.valvesoftware.steamlinkvr", "Steam Link", AppCategory.STREAMING, listOf(DevicePlatform.QUEST), "Steam Link"),
        DemoApp("com.vrchat.oculus.quest", "com.vrchat.pico", "VRChat", AppCategory.STANDALONE, listOf(DevicePlatform.QUEST, DevicePlatform.PICO)),
        DemoApp("com.oculus.xrstreamingclient", "com.oculus.xrstreamingclient", "Meta Quest Air Link", AppCategory.STREAMING, listOf(DevicePlatform.QUEST), "Air Link"),
        DemoApp("quest.eleven.forfunlabs", "com.forfunlabs.eleven", "Eleven Table Tennis", AppCategory.STANDALONE, listOf(DevicePlatform.QUEST, DevicePlatform.PICO)),
        DemoApp("com.Sanzaru.Wrath2", "com.Sanzaru.Wrath2", "Asgard's Wrath 2", AppCategory.STANDALONE, listOf(DevicePlatform.QUEST))
    )

    fun generate(
        today: LocalDate = LocalDate.now(),
        days: Int = 182,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<PlaySession> {
        val rng = Random(20261204)
        val result = mutableListOf<PlaySession>()

        for (offset in (days - 1) downTo 0) {
            val date = today.minusDays(offset.toLong())
            val isWeekend = date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY
            val chance = when {
                offset < 8 -> 1.0
                isWeekend -> 0.84
                else -> 0.54
            }
            if (rng.nextDouble() > chance) continue

            val count = if (offset == 0) 3 else rng.nextInt(1, if (isWeekend) 4 else 3)
            var minuteOfDay = if (isWeekend) (14 * 60 + rng.nextInt(0, 180)) else (19 * 60 + rng.nextInt(0, 120))

            for (k in 0 until count) {
                val app = if (offset == 0) demoApps[k] else demoApps[rng.nextInt(demoApps.size)]
                val platform = if (app.platforms.size == 1) {
                    app.platforms.first()
                } else {
                    if (rng.nextDouble() < 0.62) DevicePlatform.QUEST else DevicePlatform.PICO
                }
                val pkg = if (platform == DevicePlatform.QUEST) app.questPkg else app.picoPkg
                val durMinutes = if (offset == 0) {
                    listOf(46, 38, 22)[k]
                } else {
                    rng.nextInt(15, if (app.category == AppCategory.STREAMING) 78 else 56)
                }

                val startHour = (minuteOfDay / 60).coerceAtMost(23)
                val startMinute = minuteOfDay % 60
                val startMs = date.atTime(startHour, startMinute).atZone(zoneId).toInstant().toEpochMilli()
                val durMs = durMinutes * 60_000L
                val endMs = startMs + durMs
                val devId = if (platform == DevicePlatform.QUEST) "demo-quest-3" else "demo-pico-4u"
                val devName = if (platform == DevicePlatform.QUEST) "Meta Quest 3" else "PICO 4 Ultra"

                result += PlaySession(
                    sessionId = "demo:$devId:$pkg:$startMs",
                    deviceId = devId,
                    deviceName = devName,
                    platform = platform,
                    packageName = pkg,
                    appName = app.name,
                    category = app.category,
                    startTimeMs = startMs,
                    endTimeMs = endMs,
                    durationMs = durMs,
                    localDate = date.toString(),
                    streamingClient = app.streamLabel,
                    synced = true
                )
                minuteOfDay += durMinutes + 15
                if (minuteOfDay >= 23 * 60 + 30) break
            }
        }
        return result
    }

    fun generateBaselines(): List<LegacyBaseline> = listOf(
        LegacyBaseline(
            baselineId = "demo:steam:438100",
            platform = DevicePlatform.PCVR,
            packageName = "steam:438100",
            appName = "VRChat",
            category = AppCategory.STREAMING,
            durationMs = 86L * 3_600_000L,
            source = LegacySource.STEAM_IMPORT,
            note = "SteamVR 历史累计时长（与 Quest/PICO 自动合并）",
            synced = true
        ),
        LegacyBaseline(
            baselineId = "demo:steam:546560",
            platform = DevicePlatform.PCVR,
            packageName = "steam:546560",
            appName = "Half-Life: Alyx",
            category = AppCategory.STREAMING,
            durationMs = 42L * 3_600_000L,
            source = LegacySource.STEAM_IMPORT,
            note = "SteamVR 历史累计时长",
            synced = true
        ),
        LegacyBaseline(
            baselineId = "demo:pico:com.beatgames.beatsaber",
            platform = DevicePlatform.PICO,
            packageName = "com.beatgames.beatsaber",
            appName = "Beat Saber",
            category = AppCategory.STANDALONE,
            durationMs = 128L * 3_600_000L,
            source = LegacySource.HEADSET_USAGE_STATS,
            note = "PICO 历史存量基线",
            synced = true
        )
    )
}
