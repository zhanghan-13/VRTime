package com.vrtime.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.AppSortMode
import com.vrtime.app.model.AppStat
import com.vrtime.app.ui.VRPulseUiState
import com.vrtime.app.ui.components.DeviceBadge
import com.vrtime.app.ui.components.StreamingBadge
import com.vrtime.app.ui.components.formatClockRange
import com.vrtime.app.ui.components.formatDuration
import com.vrtime.app.ui.theme.VRColors

@Composable
fun AppsScreen(
    state: VRPulseUiState,
    isWideLayout: Boolean,
    onSearchChange: (String) -> Unit,
    onSortChange: (AppSortMode) -> Unit,
    onSelectApp: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val filteredApps = remember(state.allApps, state.searchQuery, state.appSortMode) {
        val q = state.searchQuery.trim().lowercase()
        val matched = if (q.isEmpty()) {
            state.allApps
        } else {
            state.allApps.filter {
                it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q)
            }
        }
        when (state.appSortMode) {
            AppSortMode.DURATION -> matched.sortedByDescending { it.totalMs }
            AppSortMode.SESSIONS -> matched.sortedByDescending { it.sessionCount }
            AppSortMode.RECENT -> matched.sortedByDescending { it.lastDate }
        }
    }

    val selectedApp = filteredApps.firstOrNull { it.packageName == state.selectedAppPkg }
        ?: filteredApps.firstOrNull()

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = VRColors.Surface,
            border = BorderStroke(1.dp, VRColors.Border)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Search + Sort toolbar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = state.searchQuery,
                        onValueChange = onSearchChange,
                        singleLine = true,
                        placeholder = { Text("搜索 VR 应用名称或包名...", fontSize = 12.sp, color = VRColors.TextMuted) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = VRColors.Emerald,
                            unfocusedBorderColor = VRColors.Border,
                            focusedTextColor = VRColors.TextPrimary,
                            unfocusedTextColor = VRColors.TextPrimary,
                            focusedContainerColor = VRColors.SurfaceAlt,
                            unfocusedContainerColor = VRColors.SurfaceAlt
                        ),
                        modifier = Modifier.weight(1f)
                    )

                    Row(
                        modifier = Modifier.padding(start = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AppSortMode.entries.forEach { mode ->
                            val active = mode == state.appSortMode
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 42.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (active) VRColors.SurfaceElevated else VRColors.SurfaceAlt)
                                    .border(
                                        1.dp,
                                        if (active) VRColors.Emerald else VRColors.Border,
                                        RoundedCornerShape(8.dp)
                                    )
                                    .clickable { onSortChange(mode) }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = mode.label,
                                    fontSize = 12.sp,
                                    color = if (active) VRColors.TextPrimary else VRColors.TextSecondary
                                )
                            }
                        }
                    }
                }

                if (isWideLayout) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        AppsListPane(
                            apps = filteredApps,
                            selectedPkg = selectedApp?.packageName,
                            onSelectApp = onSelectApp,
                            modifier = Modifier.weight(7f)
                        )
                        AppDetailPane(
                            app = selectedApp,
                            modifier = Modifier.weight(5f)
                        )
                    }
                } else {
                    AppsListPane(
                        apps = filteredApps,
                        selectedPkg = selectedApp?.packageName,
                        onSelectApp = onSelectApp,
                        modifier = Modifier.fillMaxWidth()
                    )
                    AppDetailPane(
                        app = selectedApp,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun AppsListPane(
    apps: List<AppStat>,
    selectedPkg: String?,
    onSelectApp: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = VRColors.SurfaceAlt,
        border = BorderStroke(1.dp, VRColors.Border)
    ) {
        if (apps.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("没有找到匹配的应用记录", fontSize = 12.sp, color = VRColors.TextMuted)
            }
        } else {
            Column {
                apps.forEachIndexed { idx, app ->
                    val isSelected = app.packageName == selectedPkg
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (isSelected) VRColors.SurfaceElevated else VRColors.SurfaceAlt)
                            .clickable { onSelectApp(app.packageName) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = app.appName,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = VRColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (app.category == AppCategory.STREAMING) {
                                    StreamingBadge()
                                }
                                if (app.legacyMs > 0L) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(VRColors.SurfaceElevated)
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text("含存量", fontSize = 10.sp, color = VRColors.TextSecondary)
                                    }
                                }
                            }
                            Text(
                                text = app.packageName,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = VRColors.TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Column(
                            horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.padding(start = 12.dp)
                        ) {
                            Text(
                                text = formatDuration(app.totalMs),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = VRColors.TextPrimary,
                                style = TextStyle(fontFeatureSettings = "tnum")
                            )
                            Text(
                                text = if (app.sessionCount == 0 && app.legacyMs > 0L) {
                                    "历史存量基线"
                                } else {
                                    "${app.sessionCount} 次 · ${app.lastDate}"
                                },
                                fontSize = 11.sp,
                                color = VRColors.TextSecondary,
                                style = TextStyle(fontFeatureSettings = "tnum")
                            )
                        }
                    }
                    if (idx < apps.lastIndex) {
                        HorizontalDivider(color = VRColors.BorderSubtle)
                    }
                }
            }
        }
    }
}

@Composable
private fun AppDetailPane(
    app: AppStat?,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = VRColors.SurfaceAlt,
        border = BorderStroke(1.dp, VRColors.Border)
    ) {
        if (app == null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("选择左侧任意应用查看统计详情", fontSize = 12.sp, color = VRColors.TextMuted)
            }
        } else {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = app.appName,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = VRColors.TextPrimary
                        )
                        if (app.category == AppCategory.STREAMING) {
                            StreamingBadge()
                        }
                    }
                    Text(
                        text = app.packageName,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = VRColors.TextMuted
                    )
                }

                HorizontalDivider(color = VRColors.Border)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MiniMetric(
                        label = "总时长",
                        value = formatDuration(app.totalMs),
                        modifier = Modifier.weight(0.9f)
                    )
                    MiniMetric(
                        label = if (app.legacyMs > 0L) "精确 / 存量" else "平均单次",
                        value = if (app.legacyMs > 0L) {
                            "精确 ${formatDuration(app.exactMs)}\n存量 ${formatDuration(app.legacyMs)}"
                        } else {
                            formatDuration(app.totalMs / app.sessionCount.coerceAtLeast(1))
                        },
                        maxLines = 2,
                        modifier = Modifier.weight(1.25f)
                    )
                    MiniMetric(
                        label = "多端分布",
                        value = buildString {
                            append("Q ${formatDuration(app.questMs)}\nP ${formatDuration(app.picoMs)}")
                            if (app.pcvrMs > 0L) append(" · PC ${formatDuration(app.pcvrMs)}")
                        },
                        maxLines = 2,
                        modifier = Modifier.weight(1.25f)
                    )
                }

                if (app.baselines.isNotEmpty()) {
                    Text(
                        text = "历史存量来源",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = VRColors.TextSecondary
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        app.baselines.forEach { b ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(VRColors.Surface)
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    DeviceBadge(platform = b.platform, label = b.platform.displayName)
                                    Text(b.source.label, fontSize = 11.sp, color = VRColors.TextSecondary)
                                }
                                Text(
                                    text = formatDuration(b.durationMs),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = VRColors.TextPrimary,
                                    style = TextStyle(fontFeatureSettings = "tnum")
                                )
                            }
                        }
                    }
                }

                Text(
                    text = "最近游玩会话",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = VRColors.TextSecondary
                )

                if (app.recentSessions.isEmpty()) {
                    Text(
                        text = "暂无近 10 天逐次精确会话（此后启动将自动记录）",
                        fontSize = 12.sp,
                        color = VRColors.TextMuted
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        app.recentSessions.take(8).forEach { s ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${s.localDate} ${formatClockRange(s.startTimeMs, s.endTimeMs)}",
                                        fontSize = 12.sp,
                                        color = VRColors.TextSecondary,
                                        style = TextStyle(fontFeatureSettings = "tnum")
                                    )
                                    DeviceBadge(platform = s.platform, label = s.deviceName)
                                }
                                Text(
                                    text = formatDuration(s.durationMs),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = VRColors.TextPrimary,
                                    style = TextStyle(fontFeatureSettings = "tnum")
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniMetric(
    label: String,
    value: String,
    maxLines: Int = 1,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(VRColors.Surface)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(label, fontSize = 11.sp, color = VRColors.TextMuted)
        Text(
            text = value,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = VRColors.TextPrimary,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis
        )
    }
}
