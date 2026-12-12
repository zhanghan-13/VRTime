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
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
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

    // Match VRTimeStore._millis, including room for timezone conversion near year 9999.
    private const val MILLIS_LIMIT = 253_402_214_400_000L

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
        val activeSessions = sessions.filterNot { it.deleted }.sortedBy { it.startTimeMs }
        val activeBaselines = baselines.filter { it.canExport(ExportFormat.JSON) }.sortedByDescending { it.durationMs }
        val root = JSONObject().apply {
            put("app", "VRTime")
            put("schemaVersion", 2)
            put("exportedAtMs", System.currentTimeMillis())
            put("sessionCount", activeSessions.size)
            put("baselineCount", activeBaselines.size)
            put("sessions", JSONArray().apply {
                for (s in activeSessions) {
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
                for (b in activeBaselines) {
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
                        if (b.cumulativeMs > 0) {
                            put("cumulativeMs", b.cumulativeMs)
                            put("coveredFromMs", b.coveredFromMs)
                            put("coveredUntilMs", b.coveredUntilMs)
                        }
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
        for (s in sessions.filterNot { it.deleted }.sortedBy { it.startTimeMs }) {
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
        for (b in baselines.filter { it.canExport(ExportFormat.CSV) }.sortedByDescending { it.durationMs }) {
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

    private fun LegacyBaseline.canExport(format: ExportFormat): Boolean =
        !deleted && (durationMs > 0 || (format == ExportFormat.JSON && source == LegacySource.STEAM_IMPORT &&
            durationMs == 0L && cumulativeMs > 0L && coveredUntilMs > coveredFromMs))

    // optLong silently truncates fractions and substitutes zero for malformed values.
    private fun JSONObject.millis(key: String, default: Long? = null): Long? {
        if (!has(key)) return default
        val value = opt(key)?.toString()?.trim()?.toLongOrNull() ?: return null
        return value.takeIf { it in 0L until MILLIS_LIMIT }
    }

    private fun JSONObject.text(key: String): String = (opt(key) as? String)?.trim().orEmpty()

    private fun JSONObject.deletionFlag(): Boolean? = when (opt("deleted")?.toString()) {
        null, "false", "0" -> false
        "true", "1" -> true
        else -> null
    }

    fun parseBackupJson(rawJson: String): ImportedBundle {
        val root = JSONObject(rawJson)
        val sessions = mutableListOf<PlaySession>()
        val baselines = mutableListOf<LegacyBaseline>()
        val exportedAt = root.millis("exportedAtMs") ?: System.currentTimeMillis()

        val sessionsArr = root.optJSONArray("sessions") ?: JSONArray()
        for (i in 0 until sessionsArr.length()) {
            val obj = sessionsArr.optJSONObject(i) ?: continue
            if (obj.deletionFlag() != false) continue
            val sid = obj.text("sessionId")
            val pkg = obj.text("packageName")
            val startMs = obj.millis("startTimeMs") ?: continue
            val durMs = obj.millis("durationMs") ?: continue
            if (sid.isEmpty() || pkg.isEmpty() || startMs == 0L || durMs == 0L || startMs + durMs >= MILLIS_LIMIT) continue
            val localDate = obj.text("localDate")
            if (localDate.length != 10 || runCatching { LocalDate.parse(localDate).year }.getOrDefault(0) <= 0) continue
            val endMs = obj.millis("endTimeMs", startMs + durMs) ?: continue
            sessions += PlaySession(
                sessionId = sid,
                deviceId = obj.text("deviceId").ifBlank { "imported" },
                deviceName = obj.text("deviceName").ifBlank { "导入记录" },
                platform = DevicePlatform.fromApi(obj.optString("platform", "android")),
                packageName = pkg,
                appName = obj.text("appName").ifBlank { pkg },
                category = AppCategory.fromApi(obj.optString("category", "standalone")),
                startTimeMs = startMs,
                endTimeMs = maxOf(endMs, startMs + durMs),
                durationMs = durMs,
                localDate = localDate,
                streamingClient = obj.text("streamingClient"),
                synced = false
            )
        }

        val baselinesArr = root.optJSONArray("baselines") ?: JSONArray()
        for (i in 0 until baselinesArr.length()) {
            val obj = baselinesArr.optJSONObject(i) ?: continue
            val bid = obj.text("baselineId")
            val pkg = obj.text("packageName")
            if (bid.isEmpty() || pkg.isEmpty()) continue
            val deleted = obj.deletionFlag() ?: continue
            val durMs = obj.millis("durationMs") ?: continue
            val cumulative = obj.millis("cumulativeMs", 0L) ?: continue
            val from = obj.millis("coveredFromMs", 0L) ?: continue
            val until = obj.millis("coveredUntilMs", 0L) ?: continue
            val updatedAt = obj.millis("updatedAtMs", exportedAt) ?: continue
            if (cumulative > 0L && (until <= from || durMs > cumulative)) continue
            val source = LegacySource.fromApi(obj.text("source"))
            // A covered Steam snapshot is hidden in old server responses, but its total
            // remains authoritative. Actual deletions have no cumulative amount.
            val covered = source == LegacySource.STEAM_IMPORT && durMs == 0L && cumulative > 0L
            if ((deleted || durMs == 0L) && !covered) continue
            baselines += LegacyBaseline(
                baselineId = bid,
                platform = DevicePlatform.fromApi(obj.optString("platform", "android")),
                packageName = pkg,
                appName = obj.text("appName").ifBlank { pkg },
                category = AppCategory.fromApi(obj.optString("category", "standalone")),
                durationMs = durMs,
                source = source,
                note = obj.text("note"),
                updatedAtMs = updatedAt,
                cumulativeMs = cumulative,
                coveredFromMs = from,
                coveredUntilMs = until,
                synced = false
            )
        }

        return ImportedBundle(sessions = sessions, baselines = baselines)
    }

    fun importFromUri(context: Context, uri: Uri): Result<ImportedBundle> = runCatching {
        val text = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
            it.readText()
        } ?: throw IllegalStateException("无法读取所选文件")
        parseBackupJson(text).also {
            require(it.sessions.isNotEmpty() || it.baselines.isNotEmpty()) { "备份中没有可恢复的有效记录" }
        }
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
        val path = writeDownload(context, fileName, format.mimeType) { it.write(content.toByteArray(Charsets.UTF_8)) }
        ExportOutcome(
            fileName = fileName,
            displayPath = path,
            sessionCount = sessions.count { !it.deleted },
            baselineCount = baselines.count { it.canExport(format) },
            format = format
        )
    }

    internal fun writeDownload(
        context: Context, fileName: String, mime: String, write: (OutputStream) -> Unit
    ): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/VRTime")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("无法在下载目录创建导出文件")
            try {
                resolver.openOutputStream(uri)?.use(write)
                    ?: throw IllegalStateException("无法写入导出文件")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                check(resolver.update(uri, values, null, null) == 1) { "无法保存导出文件" }
                return "Download/VRTime/$fileName"
            } catch (error: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw error
            }
        } else {
            val dir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
                "VRTime"
            ).apply { mkdirs() }
            val outFile = File(dir, fileName)
            outFile.outputStream().use(write)
            return outFile.absolutePath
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
            sessionCount = sessions.count { !it.deleted },
            baselineCount = baselines.count { it.canExport(format) },
            format = format
        )
    }
}
