package com.vrtime.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.PlaySession

@Entity(
    tableName = "play_sessions",
    indices = [
        Index(value = ["localDate"]),
        Index(value = ["packageName"]),
        Index(value = ["synced"])
    ]
)
data class SessionEntity(
    @PrimaryKey val sessionId: String,
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val packageName: String,
    val appName: String,
    val category: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val durationMs: Long,
    val localDate: String,
    val streamingClient: String,
    val synced: Boolean,
    @ColumnInfo(defaultValue = "0") val revision: Long = 0,
    @ColumnInfo(defaultValue = "0") val deleted: Boolean = false
)

fun SessionEntity.toDomain(): PlaySession = PlaySession(
    sessionId = sessionId,
    deviceId = deviceId,
    deviceName = deviceName,
    platform = DevicePlatform.fromApi(platform),
    packageName = packageName,
    appName = appName,
    category = AppCategory.fromApi(category),
    startTimeMs = startTimeMs,
    endTimeMs = endTimeMs,
    durationMs = durationMs,
    localDate = localDate,
    streamingClient = streamingClient,
    synced = synced,
    revision = revision,
    deleted = deleted
)

fun PlaySession.toEntity(syncedOverride: Boolean = synced): SessionEntity = SessionEntity(
    sessionId = sessionId,
    deviceId = deviceId,
    deviceName = deviceName,
    platform = platform.apiValue,
    packageName = packageName,
    appName = appName,
    category = category.apiValue,
    startTimeMs = startTimeMs,
    endTimeMs = endTimeMs,
    durationMs = durationMs,
    localDate = localDate,
    streamingClient = streamingClient,
    synced = syncedOverride,
    revision = revision,
    deleted = deleted
)
