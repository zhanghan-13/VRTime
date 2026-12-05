package com.vrtime.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.FilterMode
import com.vrtime.app.model.OverviewSummary
import com.vrtime.app.ui.theme.VRColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val clockFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)

fun formatDuration(durationMs: Long): String {
    val totalMinutes = (durationMs / 60_000L).toInt()
    if (totalMinutes <= 0) {
        val secs = (durationMs / 1000L).toInt()
        return if (secs > 0) "${secs}s" else "0m"
    }
    val hours = totalMinutes / 60
    val mins = totalMinutes % 60
    return when {
        hours == 0 -> "${mins}m"
        mins == 0 -> "${hours}h"
        else -> "${hours}h ${mins}m"
    }
}

fun formatHoursDecimal(durationMs: Long): String {
    val hours = durationMs / 3_600_000.0
    return String.format(Locale.US, "%.1fh", hours)
}

fun formatClockRange(startMs: Long, endMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String {
    val start = Instant.ofEpochMilli(startMs).atZone(zoneId).format(clockFmt)
    val end = Instant.ofEpochMilli(endMs).atZone(zoneId).format(clockFmt)
    return "$start – $end"
}

@Composable
fun FilterSegmentedBar(
    selected: FilterMode,
    onSelect: (FilterMode) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(VRColors.SurfaceAlt)
            .border(1.dp, VRColors.Border, RoundedCornerShape(10.dp))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        FilterMode.entries.forEach { mode ->
            val isSelected = mode == selected
            Box(
                modifier = Modifier
                    .heightIn(min = 38.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (isSelected) Color(0xFF223045) else Color.Transparent)
                    .clickable { onSelect(mode) }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = mode.label,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (isSelected) VRColors.TextPrimary else VRColors.TextSecondary
                )
            }
        }
    }
}

@Composable
fun TelemetryStrip(
    summary: OverviewSummary,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = VRColors.Surface,
        border = BorderStroke(1.dp, VRColors.Border)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
        ) {
            TelemetryCell(
                label = "今日游玩",
                value = formatDuration(summary.todayMs),
                sub = "${summary.todaySessions} 次会话",
                valueColor = VRColors.TextPrimary,
                modifier = Modifier.weight(1f)
            )
            VerticalHairline()
            TelemetryCell(
                label = "近 7 天",
                value = formatDuration(summary.last7DaysMs),
                sub = "日均 ${formatDuration(summary.last7DaysMs / 7)}",
                valueColor = VRColors.TextPrimary,
                subColor = VRColors.Emerald,
                modifier = Modifier.weight(1f)
            )
            VerticalHairline()
            TelemetryCell(
                label = "生涯累计总计",
                value = formatHoursDecimal(summary.totalMs),
                sub = if (summary.legacyMs > 0L) {
                    "活跃 ${summary.activeDays} 天 · 含存量 ${formatHoursDecimal(summary.legacyMs)}"
                } else {
                    "活跃 ${summary.activeDays} 天"
                },
                valueColor = VRColors.TextPrimary,
                modifier = Modifier.weight(1.15f)
            )
            VerticalHairline()
            TelemetryCell(
                label = "当前连续打卡",
                value = "${summary.currentStreak} 天",
                sub = "最长纪录 ${summary.longestStreak} 天",
                valueColor = VRColors.Emerald,
                modifier = Modifier.weight(1f)
            )
            VerticalHairline()
            TelemetryCell(
                label = "PCVR 串流占比",
                value = "${summary.streamingSharePct}%",
                sub = formatDuration(summary.streamingMs),
                valueColor = VRColors.StreamPurple,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun TelemetryCell(
    label: String,
    value: String,
    sub: String,
    valueColor: Color,
    subColor: Color = VRColors.TextMuted,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(text = label, fontSize = 12.sp, color = VRColors.TextSecondary)
        Text(
            text = value,
            fontSize = 21.sp,
            fontWeight = FontWeight.SemiBold,
            color = valueColor,
            style = TextStyle(fontFeatureSettings = "tnum")
        )
        Text(
            text = sub,
            fontSize = 11.sp,
            color = subColor,
            style = TextStyle(fontFeatureSettings = "tnum")
        )
    }
}

@Composable
private fun VerticalHairline() {
    Box(
        modifier = Modifier
            .fillMaxHeight()
            .width(1.dp)
            .background(VRColors.Border)
    )
}

@Composable
fun StreamingBadge() {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(VRColors.StreamBg)
            .border(1.dp, VRColors.StreamBorder, RoundedCornerShape(5.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = "串流",
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            color = VRColors.StreamPurple
        )
    }
}

@Composable
fun DeviceBadge(platform: DevicePlatform, label: String) {
    val (bg, fg) = when (platform) {
        DevicePlatform.QUEST -> VRColors.QuestBg to VRColors.QuestBlue
        DevicePlatform.PICO -> VRColors.PicoBg to VRColors.PicoAmber
        DevicePlatform.PCVR -> VRColors.StreamBg to VRColors.StreamPurple
        DevicePlatform.ANDROID -> VRColors.SurfaceElevated to VRColors.TextSecondary
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = label.ifBlank { platform.displayName },
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            color = fg
        )
    }
}
