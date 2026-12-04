package com.vrtime.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vrtime.app.data.DataExporter
import com.vrtime.app.data.ExportFormat
import com.vrtime.app.data.SettingsStore
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.StreamingCatalog
import com.vrtime.app.ui.VRPulseUiState
import com.vrtime.app.ui.theme.VRColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SyncSetupScreen(
    state: VRPulseUiState,
    isWideLayout: Boolean,
    onOpenUsageSettings: () -> Unit,
    onCollectNow: () -> Unit,
    onToggleDemoMode: (Boolean) -> Unit,
    onSaveSyncProfile: (String, String, DevicePlatform) -> Unit,
    onSyncNow: () -> Unit,
    onExportDownloads: (ExportFormat) -> Unit,
    onExportCustomUri: (Uri, ExportFormat) -> Unit,
    onAddCustomStreaming: (String) -> Unit,
    onRemoveCustomStreaming: (String) -> Unit,
    onCopiedMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    var syncToken by remember(state.config.syncToken) { mutableStateOf(state.config.syncToken) }
    var deviceName by remember(state.config.deviceName) { mutableStateOf(state.config.deviceName) }
    var platform by remember(state.config.platform) { mutableStateOf(state.config.platform) }
    var customPkgInput by remember { mutableStateOf("") }

    val saveJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) onExportCustomUri(uri, ExportFormat.JSON)
    }

    val saveCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) onExportCustomUri(uri, ExportFormat.CSV)
    }

    val textColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = VRColors.Emerald,
        unfocusedBorderColor = VRColors.Border,
        focusedTextColor = VRColors.TextPrimary,
        unfocusedTextColor = VRColors.TextPrimary,
        focusedContainerColor = VRColors.SurfaceAlt,
        unfocusedContainerColor = VRColors.SurfaceAlt
    )

    val btnPad = PaddingValues(horizontal = 14.dp, vertical = 8.dp)

    val cloudAndExportCard: @Composable (Modifier) -> Unit = { mod ->
        Column(
            modifier = mod,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Card A: User-friendly Cloud Sync (no server URL / infrastructure exposed)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = VRColors.Surface,
                border = BorderStroke(1.dp, VRColors.Border)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "多设备云端同步",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = VRColors.TextPrimary
                        )
                        Text(
                            text = "待同步 ${state.unsyncedCount} 条",
                            fontSize = 12.sp,
                            color = VRColors.TextSecondary,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                    }

                    Text(
                        text = "在你的 Meta Quest 与 PICO 上填入同一个同步口令，即可自动合并两台头显的游玩时长与热力图。",
                        fontSize = 12.sp,
                        color = VRColors.TextSecondary,
                        lineHeight = 18.sp
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("同步口令", fontSize = 11.sp, color = VRColors.TextSecondary)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = syncToken,
                                onValueChange = { syncToken = it },
                                singleLine = true,
                                colors = textColors,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                onClick = {
                                    val generated = SettingsStore.generateFriendlySyncKey()
                                    syncToken = generated
                                    onCopiedMessage("已生成新同步口令，点击保存同步生效")
                                },
                                contentPadding = btnPad,
                                border = BorderStroke(1.dp, VRColors.Border),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text("随机生成", fontSize = 12.sp, color = VRColors.TextPrimary, maxLines = 1, softWrap = false)
                            }
                            OutlinedButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("sync_key", syncToken))
                                    onCopiedMessage("已复制同步口令")
                                },
                                contentPadding = btnPad,
                                border = BorderStroke(1.dp, VRColors.Border),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text("复制", fontSize = 12.sp, color = VRColors.TextSecondary, maxLines = 1, softWrap = false)
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("当前设备名称", fontSize = 11.sp, color = VRColors.TextSecondary)
                        OutlinedTextField(
                            value = deviceName,
                            onValueChange = { deviceName = it },
                            singleLine = true,
                            colors = textColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("设备平台", fontSize = 11.sp, color = VRColors.TextSecondary)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(DevicePlatform.QUEST, DevicePlatform.PICO, DevicePlatform.ANDROID).forEach { p ->
                                val selected = p == platform
                                Box(
                                    modifier = Modifier
                                        .heightIn(min = 40.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (selected) VRColors.SurfaceElevated else VRColors.SurfaceAlt)
                                        .border(
                                            1.dp,
                                            if (selected) VRColors.Emerald else VRColors.Border,
                                            RoundedCornerShape(8.dp)
                                        )
                                        .clickable { platform = p }
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = p.displayName,
                                        fontSize = 12.sp,
                                        color = if (selected) VRColors.TextPrimary else VRColors.TextSecondary
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = VRColors.Border)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onSaveSyncProfile(syncToken, deviceName, platform) },
                            border = BorderStroke(1.dp, VRColors.Border),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 46.dp)
                        ) {
                            Text("仅保存设置", fontSize = 12.sp, color = VRColors.TextPrimary)
                        }
                        Button(
                            onClick = {
                                onSaveSyncProfile(syncToken, deviceName, platform)
                                onSyncNow()
                            },
                            enabled = !state.isSyncing,
                            colors = ButtonDefaults.buttonColors(containerColor = VRColors.EmeraldAction),
                            modifier = Modifier
                                .weight(1.4f)
                                .heightIn(min = 46.dp)
                        ) {
                            Text(
                                text = if (state.isSyncing) "同步中..." else "立即云端同步",
                                fontSize = 13.sp,
                                color = Color.White
                            )
                        }
                    }
                }
            }

            // Card B: One-click Local Data Export
            Surface(
                modifier = Modifier.fillMaxWidth(),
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
                            text = "一键导出我的数据",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = VRColors.TextPrimary
                        )
                        Text(
                            text = "共 ${state.totalSessionCount} 条会话",
                            fontSize = 12.sp,
                            color = VRColors.TextSecondary,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                    }

                    Text(
                        text = "默认直接保存到头显的 Download/VRTime/ 文件夹（可在头显文件管理器或连接电脑时直接拷贝），也可点击「另存为」自选路径。",
                        fontSize = 12.sp,
                        color = VRColors.TextSecondary,
                        lineHeight = 18.sp
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { onExportDownloads(ExportFormat.JSON) },
                            enabled = !state.isExporting,
                            contentPadding = btnPad,
                            colors = ButtonDefaults.buttonColors(containerColor = VRColors.EmeraldAction),
                            modifier = Modifier.heightIn(min = 42.dp)
                        ) {
                            Text(
                                text = if (state.isExporting) "导出中..." else "一键导出 JSON",
                                fontSize = 12.sp,
                                color = Color.White,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        OutlinedButton(
                            onClick = { onExportDownloads(ExportFormat.CSV) },
                            enabled = !state.isExporting,
                            contentPadding = btnPad,
                            border = BorderStroke(1.dp, VRColors.Border),
                            modifier = Modifier.heightIn(min = 42.dp)
                        ) {
                            Text("一键导出 CSV", fontSize = 12.sp, color = VRColors.TextPrimary, maxLines = 1, softWrap = false)
                        }
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    saveJsonLauncher.launch(DataExporter.defaultFileName(ExportFormat.JSON))
                                }.onFailure {
                                    onExportDownloads(ExportFormat.JSON)
                                }
                            },
                            enabled = !state.isExporting,
                            contentPadding = btnPad,
                            border = BorderStroke(1.dp, VRColors.Border),
                            modifier = Modifier.heightIn(min = 42.dp)
                        ) {
                            Text("另存 JSON...", fontSize = 12.sp, color = VRColors.TextSecondary, maxLines = 1, softWrap = false)
                        }
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    saveCsvLauncher.launch(DataExporter.defaultFileName(ExportFormat.CSV))
                                }.onFailure {
                                    onExportDownloads(ExportFormat.CSV)
                                }
                            },
                            enabled = !state.isExporting,
                            contentPadding = btnPad,
                            border = BorderStroke(1.dp, VRColors.Border),
                            modifier = Modifier.heightIn(min = 42.dp)
                        ) {
                            Text("另存 CSV...", fontSize = 12.sp, color = VRColors.TextSecondary, maxLines = 1, softWrap = false)
                        }
                    }

                    state.lastExportPath?.let { path ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(VRColors.EmeraldDimBg)
                                .border(1.dp, VRColors.EmeraldDimBorder, RoundedCornerShape(8.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = "最近导出：$path",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = VRColors.Emerald
                            )
                        }
                    }
                }
            }
        }
    }

    val permissionCard: @Composable (Modifier) -> Unit = { mod ->
        Surface(
            modifier = mod,
            shape = RoundedCornerShape(12.dp),
            color = VRColors.Surface,
            border = BorderStroke(1.dp, VRColors.Border)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "系统时长采集权限（Quest / PICO）",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = VRColors.TextPrimary
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (state.hasUsagePermission) VRColors.EmeraldDimBg else Color(0xFF332011))
                            .border(
                                1.dp,
                                if (state.hasUsagePermission) VRColors.EmeraldDimBorder else Color(0xFF5C3814),
                                RoundedCornerShape(6.dp)
                            )
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = if (state.hasUsagePermission) "已授权" else "未授权",
                            fontSize = 11.sp,
                            color = if (state.hasUsagePermission) VRColors.Emerald else VRColors.WarningAmber
                        )
                    }
                }

                Text(
                    text = "通过 Android UsageStatsManager 读取应用前后台事件。若头显隐藏了系统授权页，首次连接电脑执行一次下方 ADB 命令即可：",
                    fontSize = 12.sp,
                    color = VRColors.TextSecondary,
                    lineHeight = 18.sp
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(VRColors.Background)
                        .border(1.dp, VRColors.Border, RoundedCornerShape(8.dp))
                        .padding(12.dp)
                ) {
                    Text(
                        text = state.adbCommand,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = VRColors.QuestBlue
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("adb", state.adbCommand))
                            onCopiedMessage("已复制 ADB 授权命令到剪贴板")
                        },
                        contentPadding = btnPad,
                        border = BorderStroke(1.dp, VRColors.Border),
                        modifier = Modifier.heightIn(min = 42.dp)
                    ) {
                        Text("复制 ADB 命令", fontSize = 12.sp, color = VRColors.TextPrimary, maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = onOpenUsageSettings,
                        contentPadding = btnPad,
                        border = BorderStroke(1.dp, VRColors.Border),
                        modifier = Modifier.heightIn(min = 42.dp)
                    ) {
                        Text("打开系统授权页", fontSize = 12.sp, color = VRColors.TextSecondary, maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = onCollectNow,
                        enabled = !state.isCollecting,
                        contentPadding = btnPad,
                        border = BorderStroke(1.dp, VRColors.Border),
                        modifier = Modifier.heightIn(min = 42.dp)
                    ) {
                        Text(
                            if (state.isCollecting) "采集中..." else "立即采集",
                            fontSize = 12.sp,
                            color = VRColors.Emerald,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                HorizontalDivider(color = VRColors.Border)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("演示模式（示例数据）", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = VRColors.TextPrimary)
                        Text(
                            "刚安装还没积累记录时可开启查看完整热力图，示例数据不会污染真实云端记录",
                            fontSize = 11.sp,
                            color = VRColors.TextMuted
                        )
                    }
                    Switch(
                        checked = state.config.demoMode,
                        onCheckedChange = onToggleDemoMode,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = VRColors.EmeraldAction
                        )
                    )
                }

                HorizontalDivider(color = VRColors.Border)

                Text("已识别的 PCVR 串流白名单", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = VRColors.TextPrimary)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val builtInLabels = StreamingCatalog.builtInStreamingPackages.values.distinct()
                    builtInLabels.forEach { label ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(VRColors.StreamBg)
                                .border(1.dp, VRColors.StreamBorder, RoundedCornerShape(6.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(label, fontSize = 11.sp, color = VRColors.StreamPurple)
                        }
                    }
                    state.config.customStreamingPackages.forEach { pkg ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(VRColors.SurfaceElevated)
                                .border(1.dp, VRColors.StreamBorder, RoundedCornerShape(6.dp))
                                .clickable { onRemoveCustomStreaming(pkg) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text("$pkg ×", fontSize = 11.sp, color = VRColors.StreamPurple, fontFamily = FontFamily.Monospace)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = customPkgInput,
                        onValueChange = { customPkgInput = it },
                        singleLine = true,
                        placeholder = { Text("自定义串流包名（如 com.example.stream）", fontSize = 11.sp, color = VRColors.TextMuted) },
                        colors = textColors,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = {
                            if (customPkgInput.isNotBlank()) {
                                onAddCustomStreaming(customPkgInput)
                                customPkgInput = ""
                            }
                        },
                        contentPadding = btnPad,
                        border = BorderStroke(1.dp, VRColors.Border),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("添加", fontSize = 12.sp, color = VRColors.TextPrimary)
                    }
                }
            }
        }
    }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (isWideLayout) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.Top
            ) {
                cloudAndExportCard(Modifier.weight(1.05f))
                permissionCard(Modifier.weight(0.95f))
            }
        } else {
            cloudAndExportCard(Modifier.fillMaxWidth())
            permissionCard(Modifier.fillMaxWidth())
        }
    }
}
