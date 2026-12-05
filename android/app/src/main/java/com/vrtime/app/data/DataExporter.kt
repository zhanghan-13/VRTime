package com.vrtime.app.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.LegacyBaseline
import com.vrtime.app.model.LegacySource
import com.vrtime.app.model.PlaySession
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class ExportFormat(val ext: String, val mimeType: String, val label: String) {
    JSON("json", "application/json", "JSON"),
    CSV("csv", "text/csv", "CSV")
}

data class ExportOutcome(
    val fileName: String,
    val displayPath: String,
    val sessionCount: Int,
    val baselineCount: Int,
    val format: ExportFormat
)

data class ImportedBundle(
    val sessions: List<PlaySession>,
    val baselines: List<LegacyBaseline>
)

object DataExporter {

    private val fileTimestampFmt: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)

    private val clockFmt: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

    fun defaultFileName(format: ExportFormat, nowMs: Long = System.currentTimeMillis()): String {
        val stamp = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault()).format(fileTimestampFmt)
        return "vrtime-backup-$stamp.${format.ext}"
    }

    fun formatContent(
        sessions: List<PlaySession>,
        baselines: List<LegacyBaseline> = emptyList(),
        format: ExportFormat,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        return when (format) {
            ExportFormat.JSON -> toJson(sessions, baselines)
            ExportFormat.CSV -> toCsv(sessions, baselines, zoneId)
        }
    }

    fun toJson(
        sessions: List<PlaySession>,
        baselines: List<LegacyBaseline> = emptyList()
    ): String {
        val root = JSONObject().apply {
            put("app", "VR Time")
            put("schemaVersion", 2)
            put("exportedAtMs", System.currentTimeMillis())
            put("sessionCount", sessions.size)
            put("baselineCount", baselines.size)
            put("sessions", JSONArray().apply {
                for (s in sessions.sortedBy { it.startTimeMs }) {
                    put(JSONObject().apply {
                        put("sessionId", s.sessionId)
                        put("localDate", s.localDate)
                        put("appName", s.appName)
                        put("packageName", s.packageName)
                        put("category", s.category.apiValue)
                        put("platform", s.platform.apiValue)
                        put("deviceId", s.deviceId)
                        put("deviceName", s.deviceName)
                        put("startTimeMs", s.startTimeMs)
                        put("endTimeMs", s.endTimeMs)
                        put("durationMs", s.durationMs)
                        put("streamingClient", s.streamingClient)
                    })
                }
            })
            put("baselines", JSONArray().apply {
                for (b in baselines.sortedByDescending { it.durationMs }) {
                    put(JSONObject().apply {
                        put("baselineId", b.baselineId)
                        put("platform", b.platform.apiValue)
                        put("packageName", b.packageName)
                        put("appName", b.appName)
                        put("category", b.category.apiValue)
                        put("durationMs", b.durationMs)
                        put("source", b.source.apiValue)
                        put("note", b.note)
                        put("updatedAtMs", b.updatedAtMs)
                    })
                }
            })
        }
        return root.toString(2)
    }

    fun toCsv(
        sessions: List<PlaySession>,
        baselines: List<LegacyBaseline> = emptyList(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val sb = StringBuilder()
        sb.append('\uFEFF')
        sb.appendLine("记录类型,日期,应用名称,包名,分类,设备平台,设备名称/来源,开始时间,结束时间,时长(分钟),备注/串流客户端")
        for (s in sessions.sortedBy { it.startTimeMs }) {
            val startStr = Instant.ofEpochMilli(s.startTimeMs).atZone(zoneId).format(clockFmt)
            val endStr = Instant.ofEpochMilli(s.endTimeMs).atZone(zoneId).format(clockFmt)
            val mins = String.format(Locale.US, "%.1f", s.durationMs / 60_000.0)
            val row = listOf(
                "精确会话",
                s.localDate,
                s.appName,
                s.packageName,
                s.category.label,
                s.platform.displayName,
                s.deviceName,
                startStr,
                endStr,
                mins,
                s.streamingClient
            ).joinToString(",") { csvEscape(it) }
            sb.appendLine(row)
        }
        for (b in baselines.sortedByDescending { it.durationMs }) {
            val mins = String.format(Locale.US, "%.1f", b.durationMs / 60_000.0)
            val row = listOf(
                "历史存量",
                "",
                b.appName,
                b.packageName,
                b.category.label,
                b.platform.displayName,
                b.source.label,
                "",
                "",
                mins,
                b.note
            ).joinToString(",") { csvEscape(it) }
            sb.appendLine(row)
        }
        return sb.toString()
    }

    fun parseBackupJson(rawJson: String): ImportedBundle {
        val root = JSONObject(rawJson)
        val sessions = mutableListOf<PlaySession>()
        val baselines = mutableListOf<LegacyBaseline>()

        val sessionsArr = root.optJSONArray("sessions") ?: JSONArray()
        for (i in 0 until sessionsArr.length()) {
            val obj = sessionsArr.optJSONObject(i) ?: continue
            val sid = obj.optString("sessionId").trim()
            val pkg = obj.optString("packageName").trim()
            val startMs = obj.optLong("startTimeMs", 0L)
            val durMs = obj.optLong("durationMs", 0L)
            val localDate = obj.optString("localDate").trim()
            if (sid.isEmpty() || pkg.isEmpty() || startMs <= 0L || durMs <= 0L || localDate.length != 10) {
                continue
            }
            val endMs = obj.optLong("endTimeMs", startMs + durMs).coerceAtLeast(startMs + durMs)
            sessions += PlaySession(
                sessionId = sid,
                deviceId = obj.optString("deviceId", "imported").ifBlank { "imported" },
                deviceName = obj.optString("deviceName", "导入记录").ifBlank { "导入记录" },
                platform = DevicePlatform.fromApi(obj.optString("platform", "android")),
                packageName = pkg,
                appName = obj.optString("appName", pkg).ifBlank { pkg },
                category = AppCategory.fromApi(obj.optString("category", "standalone")),
                startTimeMs = startMs,
                endTimeMs = endMs,
                durationMs = durMs,
                localDate = localDate,
                streamingClient = obj.optString("streamingClient", ""),
                synced = false
            )
        }

        val baselinesArr = root.optJSONArray("baselines") ?: JSONArray()
        for (i in 0 until baselinesArr.length()) {
            val obj = baselinesArr.optJSONObject(i) ?: continue
            val bid = obj.optString("baselineId").trim()
            val pkg = obj.optString("packageName").trim()
            val durMs = obj.optLong("durationMs", 0L)
            if (bid.isEmpty() || pkg.isEmpty() || durMs <= 0L) continue
            baselines += LegacyBaseline(
                baselineId = bid,
                platform = DevicePlatform.fromApi(obj.optString("platform", "android")),
                packageName = pkg,
                appName = obj.optString("appName", pkg).ifBlank { pkg },
                category = AppCategory.fromApi(obj.optString("category", "standalone")),
                durationMs = durMs,
                source = LegacySource.fromApi(obj.optString("source", "manual")),
                note = obj.optString("note", ""),
                updatedAtMs = obj.optLong("updatedAtMs", System.currentTimeMillis()),
                synced = false
            )
        }

        return ImportedBundle(sessions = sessions, baselines = baselines)
    }

    fun importFromUri(context: Context, uri: Uri): Result<ImportedBundle> = runCatching {
        val text = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
            it.readText()
        } ?: throw IllegalStateException("无法读取所选文件")
        parseBackupJson(text)
    }

    private fun csvEscape(value: String): String {
        return if (value.contains(',') || value.contains('"') || value.contains('\n')) {
            "\"" + value.replace("\"", "\"\"") + "\""
        } else {
            value
        }
    }

    fun exportToDownloads(
        context: Context,
        sessions: List<PlaySession>,
        baselines: List<LegacyBaseline>,
        format: ExportFormat
    ): Result<ExportOutcome> = runCatching {
        val fileName = defaultFileName(format)
        val content = formatContent(sessions, baselines, format)
        val bytes = content.toByteArray(Charsets.UTF_8)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, format.mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/VRTime")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("无法在下载目录创建导出文件")
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
                ?: throw IllegalStateException("无法写入导出文件")
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)

            ExportOutcome(
                fileName = fileName,
                displayPath = "Download/VRTime/$fileName",
                sessionCount = sessions.size,
                baselineCount = baselines.size,
                format = format
            )
        } else {
            val dir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
                "VRTime"
            ).apply { mkdirs() }
            val outFile = File(dir, fileName)
            outFile.writeBytes(bytes)
            ExportOutcome(
                fileName = fileName,
                displayPath = outFile.absolutePath,
                sessionCount = sessions.size,
                baselineCount = baselines.size,
                format = format
            )
        }
    }

    fun exportToUri(
        context: Context,
        uri: Uri,
        sessions: List<PlaySession>,
        baselines: List<LegacyBaseline>,
        format: ExportFormat
    ): Result<ExportOutcome> = runCatching {
        val content = formatContent(sessions, baselines, format)
        context.contentResolver.openOutputStream(uri)?.use { stream ->
            stream.write(content.toByteArray(Charsets.UTF_8))
        } ?: throw IllegalStateException("无法写入所选路径")
        ExportOutcome(
            fileName = uri.lastPathSegment?.substringAfterLast('/') ?: defaultFileName(format),
            displayPath = uri.lastPathSegment ?: "已保存到所选位置",
            sessionCount = sessions.size,
            baselineCount = baselines.size,
            format = format
        )
    }
}
