package com.vrtime.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.LegacyBaseline
import com.vrtime.app.model.LegacySource

@Entity(
    tableName = "legacy_baselines",
    indices = [
        Index(value = ["packageName"]),
        Index(value = ["synced"])
    ]
)
data class LegacyBaselineEntity(
    @PrimaryKey val baselineId: String,
    val platform: String,
    val packageName: String,
    val appName: String,
    val category: String,
    val durationMs: Long,
    val source: String,
    val note: String,
    val updatedAtMs: Long,
    val synced: Boolean,
    @ColumnInfo(defaultValue = "0") val revision: Long = 0,
    @ColumnInfo(defaultValue = "0") val deleted: Boolean = false,
    @ColumnInfo(defaultValue = "0") val cumulativeMs: Long = 0,
    @ColumnInfo(defaultValue = "0") val coveredFromMs: Long = 0,
    @ColumnInfo(defaultValue = "0") val coveredUntilMs: Long = 0
)

fun LegacyBaselineEntity.toDomain(): LegacyBaseline = LegacyBaseline(
    baselineId = baselineId,
    platform = DevicePlatform.fromApi(platform),
    packageName = packageName,
    appName = appName,
    category = AppCategory.fromApi(category),
    durationMs = durationMs,
    source = LegacySource.fromApi(source),
    note = note,
    updatedAtMs = updatedAtMs,
    synced = synced,
    revision = revision,
    deleted = deleted,
    cumulativeMs = cumulativeMs,
    coveredFromMs = coveredFromMs,
    coveredUntilMs = coveredUntilMs
)

fun LegacyBaseline.toEntity(syncedOverride: Boolean = synced): LegacyBaselineEntity = LegacyBaselineEntity(
    baselineId = baselineId,
    platform = platform.apiValue,
    packageName = packageName,
    appName = appName,
    category = category.apiValue,
    durationMs = durationMs,
    source = source.apiValue,
    note = note,
    updatedAtMs = updatedAtMs,
    synced = syncedOverride,
    revision = revision,
    deleted = deleted,
    cumulativeMs = cumulativeMs,
    coveredFromMs = coveredFromMs,
    coveredUntilMs = coveredUntilMs
)
