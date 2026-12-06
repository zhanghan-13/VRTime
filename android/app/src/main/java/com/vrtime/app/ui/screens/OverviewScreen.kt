package com.vrtime.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.AppStat
import com.vrtime.app.model.PlaySession
import com.vrtime.app.ui.VRPulseUiState
import com.vrtime.app.ui.components.ContributionHeatmapCard
import com.vrtime.app.ui.components.DeviceBadge
import com.vrtime.app.ui.components.StreamingBadge
import com.vrtime.app.ui.components.TelemetryStrip
import com.vrtime.app.ui.components.formatClockRange
import com.vrtime.app.ui.components.formatDuration
import com.vrtime.app.ui.components.formatHoursDecimal
import com.vrtime.app.ui.theme.VRColors

@Composable
fun OverviewScreen(
    state: VRPulseUiState,
    isWideLayout: Boolean,
    onSelectDate: (String) -> Unit,
    onOpenApp: (String) -> Unit,
    onViewAllApps: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        TelemetryStrip(summary = state.summary)

        ContributionHeatmapCard(
            heatmap = state.heatmap,
            selectedDate = state.selectedDate,
            onSelectDate = onSelectDate
        )

        if (isWideLayout) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.Top
            ) {
                SelectedDayPanel(
                    selectedDate = state.selectedDate,
                    sessions = state.selectedDaySessions,
                    totalSessionCount = state.totalSessionCount,
                    baselineCount = state.baselines.size,
                    legacyMs = state.summary.legacyMs,
                    modifier = Modifier.weight(7f)
                )
                TopAppsPanel(
                    apps = state.allApps.take(5),
                    onOpenApp = onOpenApp,
                    onViewAllApps = onViewAllApps,
                    modifier = Modifier.weight(5f)
                )
            }
        } else {
            SelectedDayPanel(
                selectedDate = state.selectedDate,
                sessions = state.selectedDaySessions,
                totalSessionCount = state.totalSessionCount,
                baselineCount = state.baselines.size,
                legacyMs = state.summary.legacyMs,
                modifier = Modifier.fillMaxWidth()
            )
            TopAppsPanel(
                apps = state.allApps.take(5),
                onOpenApp = onOpenApp,
                onViewAllApps = onViewAllApps,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun SelectedDayPanel(
    selectedDate: String,
    sessions: List<PlaySession>,
    totalSessionCount: Int,
    baselineCount: Int,
    legacyMs: Long,
    modifier: Modifier = Modifier
) {
    val totalMs = sessions.sumOf { it.durationMs }
    val streamMs = sessions.filter { it.category == AppCategory.STREAMING }.sumOf { it.durationMs }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = VRColors.Surface,
        border = BorderStroke(1.dp, VRColors.Border)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "$selectedDate 游玩记录",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = VRColors.TextPrimary
                    )
                    Text(
                        text = if (totalMs > 0L) {
                            "当日共 ${formatDuration(totalMs)} · 原生 ${formatDuration(totalMs - streamMs)} / 串流 ${formatDuration(streamMs)}"
                        } else {
                            "当天没有符合筛选条件的游玩记录"
                        },
                        fontSize = 12.sp,
                        color = VRColors.TextSecondary,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                }
            }

            HorizontalDivider(color = VRColors.Border)

            if (sessions.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (totalSessionCount == 0 && baselineCount > 0 && legacyMs > 0L) {
                            "已自动找回 $baselineCount 项头显历史存量（共 ${formatHoursDecimal(legacyMs)}），此后每次游玩将自动点亮每日热力图"
                        } else {
                            "当天未记录到 VR 会话，点击上方热力图绿色格子可切换日期"
                        },
                        fontSize = 12.sp,
                        color = VRColors.TextMuted
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    sessions.forEach { session ->
                        SessionRow(session = session)
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionRow(session: PlaySession) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(9.dp),
        color = VRColors.SurfaceAlt,
        border = BorderStroke(1.dp, VRColors.BorderSubtle)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = session.appName,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = VRColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (session.category == AppCategory.STREAMING) {
                        StreamingBadge()
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = formatClockRange(session.startTimeMs, session.endTimeMs),
                        fontSize = 11.sp,
                        color = VRColors.TextSecondary,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                    DeviceBadge(platform = session.platform, label = session.deviceName)
                }
            }

            Text(
                text = formatDuration(session.durationMs),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = VRColors.TextPrimary,
                style = TextStyle(fontFeatureSettings = "tnum"),
                modifier = Modifier.padding(start = 12.dp)
            )
        }
    }
}

@Composable
private fun TopAppsPanel(
    apps: List<AppStat>,
    onOpenApp: (String) -> Unit,
    onViewAllApps: () -> Unit,
    modifier: Modifier = Modifier
) {
    val maxMs = apps.firstOrNull()?.totalMs?.coerceAtLeast(1L) ?: 1L

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = VRColors.Surface,
        border = BorderStroke(1.dp, VRColors.Border)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "最常游玩应用",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = VRColors.TextPrimary
                )
                Text(
                    text = "查看全部 →",
                    fontSize = 12.sp,
                    color = VRColors.QuestBlue,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onViewAllApps)
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }

            HorizontalDivider(color = VRColors.Border)

            if (apps.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("暂无应用游玩统计", fontSize = 12.sp, color = VRColors.TextMuted)
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    apps.forEach { app ->
                        val ratio = (app.totalMs.toFloat() / maxMs.toFloat()).coerceIn(0.05f, 1f)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { onOpenApp(app.canonicalId) }
                                .padding(vertical = 2.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = app.appName,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = VRColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (app.platformCount > 1) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(VRColors.EmeraldDimBg)
                                                .padding(horizontal = 5.dp, vertical = 1.dp)
                                        ) {
                                            Text("跨${app.platformCount}端", fontSize = 10.sp, color = VRColors.Emerald)
                                        }
                                    }
                                    if (app.category == AppCategory.STREAMING) {
                                        StreamingBadge()
                                    }
                                }
                                Text(
                                    text = formatDuration(app.totalMs),
                                    fontSize = 12.sp,
                                    color = VRColors.TextSecondary,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    modifier = Modifier.padding(start = 8.dp)
                                )
                            }
                            // Stacked multi-platform bar when played on >1 platform
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(99.dp))
                                    .background(VRColors.Heat0)
                            ) {
                                val totalF = app.totalMs.coerceAtLeast(1L).toFloat()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth(ratio)
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(99.dp))
                                ) {
                                    if (app.questMs > 0L) {
                                        Box(Modifier.weight(app.questMs / totalF).height(6.dp).background(VRColors.QuestBlue))
                                    }
                                    if (app.picoMs > 0L) {
                                        Box(Modifier.weight(app.picoMs / totalF).height(6.dp).background(VRColors.PicoAmber))
                                    }
                                    if (app.pcvrMs > 0L) {
                                        Box(Modifier.weight(app.pcvrMs / totalF).height(6.dp).background(VRColors.StreamBar))
                                    }
                                    if (app.androidMs > 0L || (app.questMs == 0L && app.picoMs == 0L && app.pcvrMs == 0L)) {
                                        val w = (app.androidMs.takeIf { it > 0L } ?: app.totalMs.coerceAtLeast(1L)) / totalF
                                        Box(
                                            Modifier.weight(w).height(6.dp).background(
                                                if (app.category == AppCategory.STREAMING) VRColors.StreamBar else VRColors.Heat3
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
        }
    }
}
