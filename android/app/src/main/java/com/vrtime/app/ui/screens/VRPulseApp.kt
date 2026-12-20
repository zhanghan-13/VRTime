package com.vrtime.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vrtime.app.ui.NavTab
import com.vrtime.app.ui.VRPulseUiState
import com.vrtime.app.ui.VRPulseViewModel
import com.vrtime.app.ui.components.FilterSegmentedBar
import com.vrtime.app.ui.components.VRIcons
import com.vrtime.app.ui.theme.VRColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val syncTimeFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.US)

@Composable
fun VRPulseApp(viewModel: VRPulseViewModel) {
    val state by viewModel.uiState.collectAsState()

    if (state.previousHeadsets.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = {},
            containerColor = VRColors.Surface,
            title = { Text("是否在这台头显上重装过 VRTime？", color = VRColors.TextPrimary) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("如果是重装，请选择原设备以免重复累计历史。不同头显请作为新设备同步。", color = VRColors.TextSecondary)
                    for ((id, name) in state.previousHeadsets) {
                        TextButton(onClick = { viewModel.selectHeadset(id) }) {
                            Text("沿用 $name · ${id.takeLast(6)}", color = VRColors.Emerald)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.selectHeadset(state.config.deviceId) }) {
                    Text("作为新设备同步", color = VRColors.Emerald)
                }
            },
            dismissButton = { TextButton(onClick = viewModel::logoutAccount) { Text("退出账号") } }
        )
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(VRColors.Background)
            .systemBarsPadding()
    ) {
        val isWide = maxWidth >= 760.dp

        if (isWide) {
            Row(modifier = Modifier.fillMaxSize()) {
                LeftNavRail(
                    state = state,
                    onSelectTab = viewModel::selectTab,
                    onQuickSync = { viewModel.syncNow(silent = false) }
                )
                MainWorkspace(
                    state = state,
                    isWide = true,
                    viewModel = viewModel,
                    modifier = Modifier.weight(1f)
                )
            }
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                MainWorkspace(
                    state = state,
                    isWide = false,
                    viewModel = viewModel,
                    modifier = Modifier.weight(1f)
                )
                CompactBottomBar(
                    activeTab = state.activeTab,
                    onSelectTab = viewModel::selectTab
                )
            }
        }
    }
}

@Composable
private fun LeftNavRail(
    state: VRPulseUiState,
    onSelectTab: (NavTab) -> Unit,
    onQuickSync: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(216.dp)
            .fillMaxHeight()
            .background(VRColors.Rail)
            .border(1.dp, VRColors.Border)
            .padding(14.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // Brand mark
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(Color(0xFF16202F))
                        .border(1.dp, Color(0xFF2B374C), RoundedCornerShape(9.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = VRIcons.Headset,
                        contentDescription = "VRTime",
                        tint = VRColors.Emerald,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column {
                    Text(
                        text = "VRTime",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = VRColors.TextPrimary
                    )
                    Text(
                        text = "VR 游玩时长记录",
                        fontSize = 11.sp,
                        color = VRColors.TextSecondary
                    )
                }
            }

            // Navigation items (≥46dp hit target for VR raycast)
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                NavRailItem(
                    icon = VRIcons.OverviewGrid,
                    label = NavTab.OVERVIEW.label,
                    selected = state.activeTab == NavTab.OVERVIEW,
                    onClick = { onSelectTab(NavTab.OVERVIEW) }
                )
                NavRailItem(
                    icon = VRIcons.AppsList,
                    label = NavTab.APPS.label,
                    selected = state.activeTab == NavTab.APPS,
                    onClick = { onSelectTab(NavTab.APPS) }
                )
                NavRailItem(
                    icon = VRIcons.CloudSync,
                    label = NavTab.SYNC.label,
                    selected = state.activeTab == NavTab.SYNC,
                    onClick = { onSelectTab(NavTab.SYNC) }
                )
                NavRailItem(
                    icon = VRIcons.InfoCircle,
                    label = NavTab.ABOUT.label,
                    selected = state.activeTab == NavTab.ABOUT,
                    onClick = { onSelectTab(NavTab.ABOUT) }
                )
            }
        }

        // Device & sync status footer
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HorizontalDivider(color = VRColors.BorderSubtle)
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = VRColors.Surface,
                border = BorderStroke(1.dp, VRColors.Border)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("当前设备", fontSize = 11.sp, color = VRColors.TextSecondary)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (state.hasUsagePermission) VRColors.Emerald
                                        else VRColors.WarningAmber
                                    )
                            )
                            Text(
                                text = if (state.hasUsagePermission) "采集中" else "待授权",
                                fontSize = 11.sp,
                                color = if (state.hasUsagePermission) VRColors.Emerald else VRColors.WarningAmber
                            )
                        }
                    }
                    Text(
                        text = state.config.deviceName,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = VRColors.TextPrimary,
                        maxLines = 1
                    )
                    Text(
                        text = if (state.config.isAccountLoggedIn) {
                            "@${state.config.accountUsername} · 自动同步"
                        } else {
                            "未绑定正式账号"
                        },
                        fontSize = 11.sp,
                        color = if (state.config.isAccountLoggedIn) VRColors.Emerald else VRColors.TextMuted,
                        maxLines = 1
                    )
                    val syncText = if (state.config.lastSyncAtMs > 0L) {
                        "上次同步 " + Instant.ofEpochMilli(state.config.lastSyncAtMs)
                            .atZone(ZoneId.systemDefault())
                            .format(syncTimeFmt)
                    } else {
                        "尚未同步到云端"
                    }
                    Text(text = syncText, fontSize = 11.sp, color = VRColors.TextMuted)
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 42.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(VRColors.SurfaceElevated)
                    .border(1.dp, Color(0xFF2B374C), RoundedCornerShape(9.dp))
                    .clickable(enabled = !state.isSyncing, onClick = onQuickSync)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (state.isSyncing) "正在同步..." else "立即云端同步",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = VRColors.TextPrimary
                )
            }
        }
    }
}

@Composable
private fun NavRailItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) Color(0xFF192334) else Color.Transparent)
            .border(
                1.dp,
                if (selected) Color(0xFF2B3950) else Color.Transparent,
                RoundedCornerShape(9.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) VRColors.Emerald else VRColors.TextSecondary,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = if (selected) VRColors.TextPrimary else VRColors.TextSecondary
        )
    }
}

@Composable
private fun MainWorkspace(
    state: VRPulseUiState,
    isWide: Boolean,
    viewModel: VRPulseViewModel,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxHeight()
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val heading = when (state.activeTab) {
                NavTab.OVERVIEW -> "游玩总览"
                NavTab.APPS -> "应用时长排行"
                NavTab.SYNC -> "账号与同步"
                NavTab.ABOUT -> "关于 VRTime"
            }
            Text(
                text = heading,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = VRColors.TextPrimary
            )
            if (state.activeTab == NavTab.OVERVIEW || state.activeTab == NavTab.APPS) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isWide && state.hasUsagePermission) {
                        Box(
                            modifier = Modifier
                                .heightIn(min = 38.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(VRColors.SurfaceAlt)
                                .border(1.dp, VRColors.Border, RoundedCornerShape(9.dp))
                                .clickable(enabled = !state.isCollecting) {
                                    viewModel.collectUsageNow(silent = false)
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (state.isCollecting) "采集中..." else "刷新数据",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (state.isCollecting) VRColors.Emerald else VRColors.TextSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    FilterSegmentedBar(
                        selected = state.filterMode,
                        onSelect = viewModel::selectFilter
                    )
                }
            }
        }

        // Inline status feedback banner (non-modal)
        state.statusBanner?.let { msg ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = viewModel::dismissBanner),
                shape = RoundedCornerShape(9.dp),
                color = if (state.isErrorBanner) Color(0xFF2D161A) else VRColors.EmeraldDimBg,
                border = BorderStroke(
                    1.dp,
                    if (state.isErrorBanner) Color(0xFF5E262E) else VRColors.EmeraldDimBorder
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = msg,
                        fontSize = 12.sp,
                        color = if (state.isErrorBanner) VRColors.ErrorRed else VRColors.Emerald,
                        modifier = Modifier.weight(1f)
                    )
                    Text("关闭", fontSize = 11.sp, color = VRColors.TextSecondary)
                }
            }
        }

        // Active tab screen
        when (state.activeTab) {
            NavTab.OVERVIEW -> OverviewScreen(
                state = state,
                isWideLayout = isWide,
                onSelectDate = viewModel::selectDate,
                onSelectGame = viewModel::selectHeatmapGame,
                onSelectYear = viewModel::selectHeatmapYear,
                onOpenApp = { cid -> viewModel.selectApp(cid, switchToAppsTab = true) },
                onViewAllApps = { viewModel.selectTab(NavTab.APPS) },
                modifier = Modifier.weight(1f)
            )
            NavTab.APPS -> AppsScreen(
                state = state,
                isWideLayout = isWide,
                onSearchChange = viewModel::updateSearch,
                onSortChange = viewModel::selectSort,
                onSelectApp = { cid -> viewModel.selectApp(cid, switchToAppsTab = false) },
                onMergeGames = viewModel::mergeGames,
                onUnmergePackage = viewModel::unmergePackage,
                modifier = Modifier.weight(1f)
            )
            NavTab.SYNC -> SyncSetupScreen(
                state = state,
                isWideLayout = isWide,
                onOpenUsageSettings = viewModel::openUsageAccessSettings,
                onCollectNow = { viewModel.collectUsageNow(silent = false) },
                onScanHeadsetHistory = viewModel::scanHeadsetHistoryNow,
                onLogin = viewModel::loginWithPassword,
                onRegister = viewModel::registerAccount,
                onLogout = viewModel::logoutAccount,
                onSaveDeviceProfile = viewModel::updateDeviceProfile,
                onSyncNow = { viewModel.syncNow(silent = false) },
                onExportDownloads = viewModel::exportToDownloads,
                onExportCustomUri = viewModel::exportToCustomUri,
                onImportBackupUri = viewModel::importBackupUri,
                onAddManualBaseline = viewModel::addManualBaseline,
                onDeleteBaseline = viewModel::deleteBaseline,
                onAddCustomStreaming = viewModel::addCustomStreamingPackage,
                onRemoveCustomStreaming = viewModel::removeCustomStreamingPackage,
                onCopiedMessage = { viewModel.showBanner(it) },
                modifier = Modifier.weight(1f)
            )
            NavTab.ABOUT -> AboutScreen(
                onMessage = { msg, err -> viewModel.showBanner(msg, isError = err) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun CompactBottomBar(
    activeTab: NavTab,
    onSelectTab: (NavTab) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(VRColors.Rail)
            .border(1.dp, VRColors.Border)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceAround
    ) {
        val items = listOf(
            Triple(NavTab.OVERVIEW, VRIcons.OverviewGrid, "总览"),
            Triple(NavTab.APPS, VRIcons.AppsList, "应用"),
            Triple(NavTab.SYNC, VRIcons.CloudSync, "同步"),
            Triple(NavTab.ABOUT, VRIcons.InfoCircle, "关于")
        )
        items.forEach { (tab, icon, label) ->
            val selected = tab == activeTab
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onSelectTab(tab) }
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = if (selected) VRColors.Emerald else VRColors.TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = label,
                    fontSize = 11.sp,
                    color = if (selected) VRColors.TextPrimary else VRColors.TextSecondary
                )
            }
        }
    }
}
