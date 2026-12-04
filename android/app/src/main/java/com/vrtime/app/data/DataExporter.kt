package com.vrtime.app.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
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
    val count: Int,
    val format: ExportFormat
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
        format: ExportFormat,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        return when (format) {
            ExportFormat.JSON -> toJson(sessions)
            ExportFormat.CSV -> toCsv(sessions, zoneId)
        }
    }

    fun toJson(sessions: List<PlaySession>): String {
        val root = JSONObject().apply {
            put("app", "VR Time")
            put("schemaVersion", 1)
            put("exportedAtMs", System.currentTimeMillis())
            put("sessionCount", sessions.size)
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
        }
        return root.toString(2)
    }

    fun toCsv(sessions: List<PlaySession>, zoneId: ZoneId = ZoneId.systemDefault()): String {
        val sb = StringBuilder()
        // UTF-8 BOM so Excel on Windows opens Chinese characters without garbled text
        sb.append('\uFEFF')
        sb.appendLine("日期,应用名称,包名,类型,设备平台,设备名称,开始时间,结束时间,时长(分钟),串流客户端")
        for (s in sessions.sortedBy { it.startTimeMs }) {
            val startStr = Instant.ofEpochMilli(s.startTimeMs).atZone(zoneId).format(clockFmt)
            val endStr = Instant.ofEpochMilli(s.endTimeMs).atZone(zoneId).format(clockFmt)
            val mins = String.format(Locale.US, "%.1f", s.durationMs / 60_000.0)
            val row = listOf(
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
        return sb.toString()
    }

    private fun csvEscape(value: String): String {
        return if (value.contains(',') || value.contains('"') || value.contains('\n')) {
            "\"" + value.replace("\"", "\"\"") + "\""
        } else {
            value
        }
    }

    /**
     * One-click save directly into Download/VRTime/ (works on Quest, PICO, and Android 10+
     * with zero storage runtime permissions via MediaStore.Downloads).
     */
    fun exportToDownloads(
        context: Context,
        sessions: List<PlaySession>,
        format: ExportFormat
    ): Result<ExportOutcome> = runCatching {
        val fileName = defaultFileName(format)
        val content = formatContent(sessions, format)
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
                count = sessions.size,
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
                count = sessions.size,
                format = format
            )
        }
    }

    /** Writes exported data to a user-picked SAF document URI ("另存为..."). */
    fun exportToUri(
        context: Context,
        uri: Uri,
        sessions: List<PlaySession>,
        format: ExportFormat
    ): Result<ExportOutcome> = runCatching {
        val content = formatContent(sessions, format)
        context.contentResolver.openOutputStream(uri)?.use { stream ->
            stream.write(content.toByteArray(Charsets.UTF_8))
        } ?: throw IllegalStateException("无法写入所选路径")
        ExportOutcome(
            fileName = uri.lastPathSegment?.substringAfterLast('/') ?: defaultFileName(format),
            displayPath = uri.lastPathSegment ?: "已保存到所选位置",
            count = sessions.size,
            format = format
        )
    }
}
