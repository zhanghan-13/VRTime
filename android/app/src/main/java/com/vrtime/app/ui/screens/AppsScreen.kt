package com.vrtime.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Color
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
    onMergeGames: (AppStat, AppStat) -> Unit,
    onUnmergePackage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val filteredApps = remember(state.allApps, state.searchQuery, state.appSortMode) {
        val q = state.searchQuery.trim().lowercase()
        val matched = if (q.isEmpty()) {
            state.allApps
        } else {
            state.allApps.filter { app ->
                app.appName.lowercase().contains(q) ||
                    app.packages.any { it.lowercase().contains(q) }
            }
        }
        when (state.appSortMode) {
            AppSortMode.DURATION -> matched.sortedByDescending { it.totalMs }
            AppSortMode.SESSIONS -> matched.sortedByDescending { it.sessionCount }
            AppSortMode.RECENT -> matched.sortedByDescending { it.lastDate }
        }
    }

    val selectedApp = filteredApps.firstOrNull { it.canonicalId == state.selectedAppId }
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
                        placeholder = { Text("搜索 VR 游戏名称或包名...", fontSize = 12.sp, color = VRColors.TextMuted) },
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
                            selectedId = selectedApp?.canonicalId,
                            onSelectApp = onSelectApp,
                            modifier = Modifier.weight(6.5f)
                        )
                        AppDetailPane(
                            app = selectedApp,
                            allApps = state.allApps,
                            customAliasKeys = state.config.customGameAliases.keys,
                            onMergeGames = onMergeGames,
                            onUnmergePackage = onUnmergePackage,
                            modifier = Modifier.weight(5.5f)
                        )
                    }
                } else {
                    AppsListPane(
                        apps = filteredApps,
                        selectedId = selectedApp?.canonicalId,
                        onSelectApp = onSelectApp,
                        modifier = Modifier.fillMaxWidth()
                    )
                    AppDetailPane(
                        app = selectedApp,
                        allApps = state.allApps,
                        customAliasKeys = state.config.customGameAliases.keys,
                        onMergeGames = onMergeGames,
                        onUnmergePackage = onUnmergePackage,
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
    selectedId: String?,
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
                    val isSelected = app.canonicalId == selectedId
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (isSelected) VRColors.SurfaceElevated else VRColors.SurfaceAlt)
                            .clickable { onSelectApp(app.canonicalId) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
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
                                if (app.platformCount > 1) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(VRColors.EmeraldDimBg)
                                            .border(1.dp, VRColors.EmeraldDimBorder, RoundedCornerShape(5.dp))
                                            .padding(horizontal = 5.dp, vertical = 1.dp)
                                    ) {
                                        Text("跨${app.platformCount}端", fontSize = 10.sp, color = VRColors.Emerald)
                                    }
                                }
                                if (app.category == AppCategory.STREAMING) {
                                    StreamingBadge()
                                }
                                if (app.legacyMs > 0L) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(VRColors.Surface)
                                            .padding(horizontal = 5.dp, vertical = 1.dp)
                                    ) {
                                        Text("含存量", fontSize = 10.sp, color = VRColors.TextSecondary)
                                    }
                                }
                            }
                            val platSummary = buildList {
                                if (app.questMs > 0L) add("Quest ${formatDuration(app.questMs)}")
                                if (app.picoMs > 0L) add("PICO ${formatDuration(app.picoMs)}")
                                if (app.pcvrMs > 0L) add("PCVR ${formatDuration(app.pcvrMs)}")
                            }.joinToString(" · ")
                            Text(
                                text = platSummary.ifBlank { app.packageName },
                                fontSize = 11.sp,
                                color = VRColors.TextMuted,
                                style = TextStyle(fontFeatureSettings = "tnum"),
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppDetailPane(
    app: AppStat?,
    allApps: List<AppStat>,
    customAliasKeys: Set<String>,
    onMergeGames: (AppStat, AppStat) -> Unit,
    onUnmergePackage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var showMergePicker by remember(app?.canonicalId) { mutableStateOf(false) }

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
                Text("选择左侧任意游戏查看各平台时长拆解", fontSize = 12.sp, color = VRColors.TextMuted)
            }
        } else {
            val mergeTargets = remember(allApps, app.canonicalId) {
                allApps.filter { it.canonicalId != app.canonicalId }.take(12)
            }

            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = app.appName,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = VRColors.TextPrimary
                            )
                            if (app.platformCount > 1) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(VRColors.EmeraldDimBg)
                                        .border(1.dp, VRColors.EmeraldDimBorder, RoundedCornerShape(5.dp))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text("跨 ${app.platformCount} 端合并", fontSize = 10.sp, color = VRColors.Emerald)
                                }
                            }
                            if (app.category == AppCategory.STREAMING) {
                                StreamingBadge()
                            }
                        }
                        Text(
                            text = if (app.packages.size > 1) {
                                "已合并 ${app.packages.size} 个跨平台包名"
                            } else {
                                app.packageName
                            },
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = VRColors.TextMuted
                        )
                    }

                    if (mergeTargets.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { showMergePicker = !showMergePicker },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            border = BorderStroke(1.dp, VRColors.Border),
                            modifier = Modifier.heightIn(min = 34.dp)
                        ) {
                            Text(
                                text = if (showMergePicker) "取消合并" else "合并到其他游戏",
                                fontSize = 11.sp,
                                color = VRColors.TextSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                // Optional inline manual merge picker
                if (showMergePicker && mergeTargets.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(VRColors.Surface)
                            .border(1.dp, VRColors.EmeraldDimBorder, RoundedCornerShape(8.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "选择目标游戏（将「${app.appName}」合并进去）：",
                            fontSize = 11.sp,
                            color = VRColors.Emerald
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            mergeTargets.forEach { target ->
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(VRColors.SurfaceAlt)
                                        .border(1.dp, VRColors.Border, RoundedCornerShape(7.dp))
                                        .clickable {
                                            showMergePicker = false
                                            onMergeGames(app, target)
                                        }
                                        .padding(horizontal = 9.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = "${target.appName} (${formatDuration(target.totalMs)})",
                                        fontSize = 11.sp,
                                        color = VRColors.TextPrimary
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = VRColors.Border)

                // Top metric pair
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MiniMetric(
                        label = "跨平台总时长",
                        value = formatDuration(app.totalMs),
                        modifier = Modifier.weight(1f)
                    )
                    MiniMetric(
                        label = if (app.legacyMs > 0L) "精确 / 历史存量" else "平均单次",
                        value = if (app.legacyMs > 0L) {
                            "精确 ${formatDuration(app.exactMs)} · 存量 ${formatDuration(app.legacyMs)}"
                        } else {
                            formatDuration(app.totalMs / app.sessionCount.coerceAtLeast(1))
                        },
                        maxLines = 2,
                        modifier = Modifier.weight(1.4f)
                    )
                }

                // Per-platform breakdown bars (Quest / PICO / PCVR / Android)
                val platformRows = buildList {
                    if (app.questMs > 0L) add(Triple("Meta Quest", app.questMs, VRColors.QuestBlue))
                    if (app.picoMs > 0L) add(Triple("PICO", app.picoMs, VRColors.PicoAmber))
                    if (app.pcvrMs > 0L) add(Triple("PCVR / Steam 串流", app.pcvrMs, VRColors.StreamBar))
                    if (app.androidMs > 0L) add(Triple("Android / 其他", app.androidMs, VRColors.Emerald))
                }
                if (platformRows.isNotEmpty()) {
                    Text(
                        text = "各平台游玩时长分布",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = VRColors.TextSecondary
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        val denom = app.totalMs.coerceAtLeast(1L).toFloat()
                        platformRows.forEach { (platLabel, ms, color) ->
                            val pct = ((ms / denom) * 100f).toInt().coerceIn(0, 100)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(VRColors.Surface)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(color)
                                        )
                                        Text(platLabel, fontSize = 12.sp, color = VRColors.TextPrimary)
                                    }
                                    Text(
                                        text = "${formatDuration(ms)} ($pct%)",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = VRColors.TextPrimary,
                                        style = TextStyle(fontFeatureSettings = "tnum")
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(99.dp))
                                        .background(VRColors.Heat0)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth((ms / denom).coerceIn(0.04f, 1f))
                                            .height(5.dp)
                                            .clip(RoundedCornerShape(99.dp))
                                            .background(color)
                                    )
                                }
                            }
                        }
                    }
                }

                // Associated packages (with quick unmerge for user-defined aliases)
                if (app.packages.size > 1 || app.isCustomMerged) {
                    Text(
                        text = "关联平台包名",
                        fontSize = 11.sp,
                        color = VRColors.TextSecondary
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        app.packages.forEach { pkg ->
                            val isCustom = customAliasKeys.contains(pkg.lowercase())
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(VRColors.Surface)
                                    .border(1.dp, VRColors.BorderSubtle, RoundedCornerShape(6.dp))
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = pkg,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = VRColors.TextSecondary
                                )
                                if (isCustom) {
                                    Text(
                                        text = "解除",
                                        fontSize = 10.sp,
                                        color = VRColors.ErrorRed,
                                        modifier = Modifier.clickable { onUnmergePackage(pkg) }
                                    )
                                }
                            }
                        }
                    }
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
