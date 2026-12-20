package com.vrtime.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.AppStat
import com.vrtime.app.model.DailyAppGroup
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.ui.VRPulseUiState
import com.vrtime.app.ui.components.ContributionHeatmapCard
import com.vrtime.app.ui.components.DeviceBadge
import com.vrtime.app.ui.components.StreamingBadge
import com.vrtime.app.ui.components.TelemetryStrip
import com.vrtime.app.ui.components.VRIcons
import com.vrtime.app.ui.components.formatClockRange
import com.vrtime.app.ui.components.formatDuration
import com.vrtime.app.ui.components.formatHoursDecimal
import com.vrtime.app.ui.theme.VRColors

@Composable
fun OverviewScreen(
    state: VRPulseUiState,
    isWideLayout: Boolean,
    onSelectDate: (String) -> Unit,
    onSelectGame: (String?) -> Unit,
    onSelectYear: (Int) -> Unit,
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
            calendar = state.calendar,
            onSelectGame = onSelectGame,
            onSelectYear = onSelectYear,
            onSelectDate = onSelectDate
        )

        if (isWideLayout) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.Top
            ) {
                SelectedDayPanel(
                    selectedDate = state.calendar.selectedDate,
                    appGroups = state.calendar.selectedDayApps,
                    totalSessionCount = state.totalSessionCount,
                    baselineCount = state.baselines.size,
                    legacyMs = state.summary.legacyMs,
                    onOpenApp = onOpenApp,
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
                selectedDate = state.calendar.selectedDate,
                appGroups = state.calendar.selectedDayApps,
                totalSessionCount = state.totalSessionCount,
                baselineCount = state.baselines.size,
                legacyMs = state.summary.legacyMs,
                onOpenApp = onOpenApp,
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
    appGroups: List<DailyAppGroup>,
    totalSessionCount: Int,
    baselineCount: Int,
    legacyMs: Long,
    onOpenApp: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val totalMs = appGroups.sumOf { it.totalMs }
    val streamMs = appGroups.sumOf { it.streamingMs }
    val maxGroupMs = appGroups.firstOrNull()?.totalMs?.coerceAtLeast(1L) ?: 1L
    var expandedIds by remember(selectedDate) { mutableStateOf(emptySet<String>()) }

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
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "$selectedDate 游玩记录",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = VRColors.TextPrimary
                    )
                    Text(
                        text = if (totalMs > 0L) {
                            "当日共 ${formatDuration(totalMs)} · ${appGroups.size} 款应用 · 原生 ${formatDuration(totalMs - streamMs)} / 串流 ${formatDuration(streamMs)}"
                        } else {
                            "当天没有符合筛选条件的游玩记录"
                        },
                        fontSize = 12.sp,
                        color = VRColors.TextSecondary,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                }
                if (appGroups.isNotEmpty()) {
                    Text(
                        text = "点击应用展开明细",
                        fontSize = 11.sp,
                        color = VRColors.TextMuted,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
            }

            HorizontalDivider(color = VRColors.Border)

            if (appGroups.isEmpty()) {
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
                    appGroups.forEachIndexed { index, group ->
                        val isExpanded = group.canonicalId in expandedIds
                        DailyAppGroupCard(
                            rank = index + 1,
                            group = group,
                            maxMs = maxGroupMs,
                            isExpanded = isExpanded,
                            onToggle = {
                                expandedIds = if (isExpanded) {
                                    expandedIds - group.canonicalId
                                } else {
                                    expandedIds + group.canonicalId
                                }
                            },
                            onOpenApp = { onOpenApp(group.canonicalId) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DailyAppGroupCard(
    rank: Int,
    group: DailyAppGroup,
    maxMs: Long,
    isExpanded: Boolean,
    onToggle: () -> Unit,
    onOpenApp: () -> Unit
) {
    val ratio = (group.totalMs.toFloat() / maxMs.coerceAtLeast(1L).toFloat()).coerceIn(0.05f, 1f)
    val chevronRotation by animateFloatAsState(
        targetValue = if (isExpanded) 180f else 0f,
        label = "dailyGroupChevron"
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onToggle),
        shape = RoundedCornerShape(10.dp),
        color = if (isExpanded) VRColors.SurfaceElevated else VRColors.SurfaceAlt,
        border = BorderStroke(1.dp, if (isExpanded) VRColors.Border else VRColors.BorderSubtle)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Outer ranked summary: app name, rank, platform & count, total playtime for the day
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (rank == 1) VRColors.EmeraldDimBg else VRColors.Heat0),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "$rank",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (rank == 1) VRColors.Emerald else VRColors.TextSecondary,
                                style = TextStyle(fontFeatureSettings = "tnum")
                            )
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = group.appName,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = VRColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (group.platformCount > 1) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(VRColors.EmeraldDimBg)
                                            .padding(horizontal = 5.dp, vertical = 1.dp)
                                    ) {
                                        Text("跨${group.platformCount}端", fontSize = 10.sp, color = VRColors.Emerald)
                                    }
                                }
                                if (group.category == AppCategory.STREAMING) {
                                    StreamingBadge()
                                }
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                DeviceBadge(
                                    platform = group.primaryPlatform,
                                    label = group.primaryDeviceName
                                )
                                Text(
                                    text = "共 ${group.sessions.size} 次",
                                    fontSize = 11.sp,
                                    color = VRColors.TextMuted,
                                    style = TextStyle(fontFeatureSettings = "tnum")
                                )
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 10.dp)
                    ) {
                        Text(
                            text = formatDuration(group.totalMs),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = VRColors.TextPrimary,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                        Icon(
                            imageVector = VRIcons.ChevronDown,
                            contentDescription = if (isExpanded) "收起时段明细" else "展开时段明细",
                            tint = VRColors.TextSecondary,
                            modifier = Modifier
                                .size(16.dp)
                                .rotate(chevronRotation)
                        )
                    }
                }

                // Subtle proportional duration bar for quick visual ranking
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(99.dp))
                        .background(VRColors.Heat0)
                ) {
                    val totalF = group.totalMs.coerceAtLeast(1L).toFloat()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth(ratio)
                            .height(4.dp)
                            .clip(RoundedCornerShape(99.dp))
                    ) {
                        if (group.questMs > 0L) {
                            Box(Modifier.weight(group.questMs / totalF).height(4.dp).background(VRColors.QuestBlue))
                        }
                        if (group.picoMs > 0L) {
                            Box(Modifier.weight(group.picoMs / totalF).height(4.dp).background(VRColors.PicoAmber))
                        }
                        if (group.pcvrMs > 0L) {
                            Box(Modifier.weight(group.pcvrMs / totalF).height(4.dp).background(VRColors.StreamBar))
                        }
                        if (group.androidMs > 0L || (group.questMs == 0L && group.picoMs == 0L && group.pcvrMs == 0L)) {
                            val w = (group.androidMs.takeIf { it > 0L } ?: group.totalMs.coerceAtLeast(1L)) / totalF
                            Box(
                                Modifier.weight(w).height(4.dp).background(
                                    if (group.category == AppCategory.STREAMING) VRColors.StreamBar else VRColors.Heat3
                                )
                            )
                        }
                    }
                }
            }

            // Expandable per-session time-range breakdown
            AnimatedVisibility(
                visible = isExpanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(color = VRColors.Border)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(VRColors.Background.copy(alpha = 0.45f))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "当日游玩时段明细",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = VRColors.TextSecondary
                            )
                            Text(
                                text = "${group.sessions.size} 段 · 合计 ${formatDuration(group.totalMs)}",
                                fontSize = 11.sp,
                                color = VRColors.TextMuted,
                                style = TextStyle(fontFeatureSettings = "tnum")
                            )
                        }

                        group.sessions.forEach { session ->
                            val barColor = when (session.platform) {
                                DevicePlatform.QUEST -> VRColors.QuestBlue
                                DevicePlatform.PICO -> VRColors.PicoAmber
                                DevicePlatform.PCVR -> VRColors.StreamBar
                                DevicePlatform.ANDROID -> VRColors.Emerald
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(VRColors.SurfaceAlt)
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(3.dp)
                                            .height(14.dp)
                                            .clip(RoundedCornerShape(99.dp))
                                            .background(barColor)
                                    )
                                    Text(
                                        text = formatClockRange(session.startTimeMs, session.endTimeMs),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = VRColors.TextPrimary,
                                        style = TextStyle(fontFeatureSettings = "tnum")
                                    )
                                    DeviceBadge(platform = session.platform, label = session.deviceName)
                                }
                                Text(
                                    text = formatDuration(session.durationMs),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = VRColors.TextSecondary,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    modifier = Modifier.padding(start = 8.dp)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp),
                            horizontalArrangement = Arrangement.End
                        ) {
                            Text(
                                text = "查看该游戏历史汇总 →",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = VRColors.QuestBlue,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable(onClick = onOpenApp)
                                    .padding(horizontal = 6.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }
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
