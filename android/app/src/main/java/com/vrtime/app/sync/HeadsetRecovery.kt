package com.vrtime.app.sync

import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.LegacyBaseline
import com.vrtime.app.model.LegacySource
import com.vrtime.app.model.PlaySession
import com.vrtime.app.model.SyncConfig
import java.util.UUID

internal class ChooseHeadset(val devices: Map<String, String>) : Exception()

/** Older installs used a random UUID. A model name alone cannot identify the same headset. */
internal fun previousHeadsets(
    config: SyncConfig,
    sessions: List<PlaySession>,
    baselines: List<LegacyBaseline>
): Map<String, String> {
    if (config.platform == DevicePlatform.PCVR) return emptyMap()
    val devices = linkedMapOf<String, String>()
    val latest = mutableMapOf<String, Long>()
    fun isHeadsetId(id: String): Boolean = id.length == 36 &&
        runCatching { UUID.fromString(id).toString().equals(id, ignoreCase = true) }.getOrDefault(false)

    for (row in sessions) {
        val id = row.deviceId
        if (row.platform != config.platform || !isHeadsetId(id)) continue
        if (!row.sessionId.startsWith("$id:") && !row.sessionId.startsWith("daily-agg:$id:")) continue
        if (id == config.deviceId) return emptyMap()
        if (row.endTimeMs > (latest[id] ?: Long.MIN_VALUE)) {
            latest[id] = row.endTimeMs
            devices[id] = row.deviceName.ifBlank { config.platform.displayName }
        }
    }
    for (row in baselines) {
        if (row.platform != config.platform || row.source != LegacySource.HEADSET_USAGE_STATS ||
            !row.baselineId.startsWith("headset:")) continue
        val id = row.baselineId.removePrefix("headset:").substringBefore(':')
        if (!isHeadsetId(id) || !row.baselineId.startsWith("headset:$id:")) continue
        if (id == config.deviceId) return emptyMap()
        devices.putIfAbsent(id, config.platform.displayName)
    }
    return devices
}
