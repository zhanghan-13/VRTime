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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vrtime.app.data.DataExporter
import com.vrtime.app.data.ExportFormat
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.StreamingCatalog
import com.vrtime.app.ui.VRPulseUiState
import com.vrtime.app.ui.components.DeviceBadge
import com.vrtime.app.ui.components.formatDuration
import com.vrtime.app.ui.theme.VRColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SyncSetupScreen(
    state: VRPulseUiState,
    isWideLayout: Boolean,
    onOpenUsageSettings: () -> Unit,
    onCollectNow: () -> Unit,
    onScanHeadsetHistory: () -> Unit,
    onToggleDemoMode: (Boolean) -> Unit,
    onStartPairing: () -> Unit,
    onCancelPairing: () -> Unit,
    onLogin: (String, String) -> Unit,
    onRegister: (String, String, String, String) -> Unit,
    onLogout: () -> Unit,
    onSaveDeviceProfile: (String, DevicePlatform) -> Unit,
    onToggleAutoSync: (Boolean) -> Unit,
    onSyncNow: () -> Unit,
    onExportDownloads: (ExportFormat) -> Unit,
    onExportCustomUri: (Uri, ExportFormat) -> Unit,
    onImportBackupUri: (Uri) -> Unit,
    onAddManualBaseline: (String, String, DevicePlatform, Boolean) -> Unit,
    onDeleteBaseline: (String) -> Unit,
    onAddCustomStreaming: (String) -> Unit,
    onRemoveCustomStreaming: (String) -> Unit,
    onCopiedMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    var deviceName by remember(state.config.deviceName) { mutableStateOf(state.config.deviceName) }
    var platform by remember(state.config.platform) { mutableStateOf(state.config.platform) }
    var showPasswordForm by remember { mutableStateOf(false) }
    var isRegisterMode by remember { mutableStateOf(false) }
    var loginAccount by remember { mutableStateOf("") }
    var loginPassword by remember { mutableStateOf("") }
    var regEmail by remember { mutableStateOf("") }
    var regDisplayName by remember { mutableStateOf("") }
    var customPkgInput by remember { mutableStateOf("") }

    // Manual historical baseline inputs
    var manualName by remember { mutableStateOf("") }
    var manualHours by remember { mutableStateOf("") }
    var manualPlatform by remember { mutableStateOf(DevicePlatform.PICO) }
    var manualStreaming by remember { mutableStateOf(false) }

    val saveJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) onExportCustomUri(uri, ExportFormat.JSON) }

    val saveCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri -> if (uri != null) onExportCustomUri(uri, ExportFormat.CSV) }

    val importJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) onImportBackupUri(uri) }

    val textColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = VRColors.Emerald,
        unfocusedBorderColor = VRColors.Border,
        focusedTextColor = VRColors.TextPrimary,
        unfocusedTextColor = VRColors.TextPrimary,
        focusedContainerColor = VRColors.SurfaceAlt,
        unfocusedContainerColor = VRColors.SurfaceAlt
    )

    val btnPad = PaddingValues(horizontal = 14.dp, vertical = 8.dp)

    val leftColumn: @Composable (Modifier) -> Unit = { mod ->
        Column(
            modifier = mod,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Card 1: Cloud Account & 6-Digit VR Headset Pairing (Scheme A)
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
                            text = "云端账号与多头显绑定",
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

                    if (state.config.isAccountLoggedIn) {
                        // Logged-in account card
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(VRColors.EmeraldDimBg)
                                .border(1.dp, VRColors.EmeraldDimBorder, RoundedCornerShape(10.dp))
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "已绑定账号：${state.config.accountDisplayName.ifBlank { state.config.accountUsername }}",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = VRColors.Emerald
                                    )
                                    Text(
                                        text = "@${state.config.accountUsername} · Meta Quest / PICO / PCVR 自动跨端合并",
                                        fontSize = 11.sp,
                                        color = VRColors.TextSecondary
                                    )
                                }
                                OutlinedButton(
                                    onClick = onLogout,
                                    contentPadding = btnPad,
                                    border = BorderStroke(1.dp, VRColors.Border),
                                    modifier = Modifier.heightIn(min = 38.dp)
                                ) {
                                    Text("退出账号", fontSize = 11.sp, color = VRColors.TextSecondary, maxLines = 1, softWrap = false)
                                }
                            }
                        }

                        // Zero-click auto-sync toggle (Wi-Fi LAN auto-discovery + periodic background sync)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(VRColors.SurfaceAlt)
                                .border(1.dp, VRColors.BorderSubtle, RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier.weight(1f).padding(end = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "串流与后台无感自动同步",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = VRColors.TextPrimary
                                )
                                Text(
                                    text = "免插线、免手动点击：Wi-Fi 自动发现电脑服务，串流中、切回应用与后台每 15 分钟自动收发具体 SteamVR 游戏时长",
                                    fontSize = 11.sp,
                                    color = VRColors.TextSecondary,
                                    lineHeight = 16.sp
                                )
                            }
                            Switch(
                                checked = state.config.autoSyncEnabled,
                                onCheckedChange = onToggleAutoSync,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = VRColors.EmeraldAction
                                )
                            )
                        }
                    } else {
                        Text(
                            text = "绑定你的 VRTime 账号，即可在 Meta Quest、PICO 与 PCVR 间自动合并同一款游戏的游玩时长与热力图。",
                            fontSize = 12.sp,
                            color = VRColors.TextSecondary,
                            lineHeight = 18.sp
                        )

                        // Active 6-digit VR pairing code display
                        val ticket = state.pairingTicket
                        if (ticket != null) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(VRColors.SurfaceAlt)
                                    .border(1.dp, VRColors.EmeraldDimBorder, RoundedCornerShape(10.dp))
                                    .padding(14.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "头显 6 位快捷配对码（10 分钟有效）",
                                    fontSize = 11.sp,
                                    color = VRColors.TextSecondary
                                )
                                Text(
                                    text = ticket.formattedCode,
                                    fontSize = 32.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    letterSpacing = 4.sp,
                                    color = VRColors.Emerald,
                                    textAlign = TextAlign.Center
                                )
                                Text(
                                    text = "在手机或电脑打开 VRTime 网页看板登录账号 → 点击「绑定头显」输入这 6 位码，确认后头显会自动完成绑定并同步。",
                                    fontSize = 11.sp,
                                    color = VRColors.TextSecondary,
                                    textAlign = TextAlign.Center,
                                    lineHeight = 16.sp
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = onStartPairing,
                                        enabled = !state.isStartingPair,
                                        contentPadding = btnPad,
                                        border = BorderStroke(1.dp, VRColors.Border),
                                        modifier = Modifier.heightIn(min = 38.dp)
                                    ) {
                                        Text("重新获取", fontSize = 12.sp, color = VRColors.TextPrimary, maxLines = 1, softWrap = false)
                                    }
                                    OutlinedButton(
                                        onClick = onCancelPairing,
                                        contentPadding = btnPad,
                                        border = BorderStroke(1.dp, VRColors.Border),
                                        modifier = Modifier.heightIn(min = 38.dp)
                                    ) {
                                        Text("取消等待", fontSize = 12.sp, color = VRColors.TextSecondary, maxLines = 1, softWrap = false)
                                    }
                                }
                            }
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = onStartPairing,
                                    enabled = !state.isStartingPair,
                                    contentPadding = btnPad,
                                    colors = ButtonDefaults.buttonColors(containerColor = VRColors.EmeraldAction),
                                    modifier = Modifier.heightIn(min = 44.dp)
                                ) {
                                    Text(
                                        text = if (state.isStartingPair) "正在获取配对码..." else "获取 6 位配对码（推荐·免打字）",
                                        fontSize = 12.sp,
                                        color = Color.White,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                                OutlinedButton(
                                    onClick = { showPasswordForm = !showPasswordForm },
                                    contentPadding = btnPad,
                                    border = BorderStroke(1.dp, VRColors.Border),
                                    modifier = Modifier.heightIn(min = 44.dp)
                                ) {
                                    Text(
                                        text = if (showPasswordForm) "收起账号密码登录" else "账号密码登录 / 注册",
                                        fontSize = 12.sp,
                                        color = VRColors.TextPrimary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }

                        if (showPasswordForm && ticket == null) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(VRColors.SurfaceAlt)
                                    .border(1.dp, VRColors.BorderSubtle, RoundedCornerShape(10.dp))
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf(false to "登录已有账号", true to "注册新账号").forEach { (reg, lbl) ->
                                        val active = isRegisterMode == reg
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(7.dp))
                                                .background(if (active) VRColors.SurfaceElevated else VRColors.Surface)
                                                .border(
                                                    1.dp,
                                                    if (active) VRColors.Emerald else VRColors.Border,
                                                    RoundedCornerShape(7.dp)
                                                )
                                                .clickable { isRegisterMode = reg }
                                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                        ) {
                                            Text(
                                                text = lbl,
                                                fontSize = 12.sp,
                                                color = if (active) VRColors.TextPrimary else VRColors.TextSecondary
                                            )
                                        }
                                    }
                                }
                                OutlinedTextField(
                                    value = loginAccount,
                                    onValueChange = { loginAccount = it },
                                    singleLine = true,
                                    placeholder = {
                                        Text(
                                            if (isRegisterMode) "用户名（2~48 位字母/数字）" else "用户名或邮箱",
                                            fontSize = 12.sp,
                                            color = VRColors.TextMuted
                                        )
                                    },
                                    colors = textColors,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (isRegisterMode) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedTextField(
                                            value = regDisplayName,
                                            onValueChange = { regDisplayName = it },
                                            singleLine = true,
                                            placeholder = { Text("昵称（可选）", fontSize = 12.sp, color = VRColors.TextMuted) },
                                            colors = textColors,
                                            modifier = Modifier.weight(1f)
                                        )
                                        OutlinedTextField(
                                            value = regEmail,
                                            onValueChange = { regEmail = it },
                                            singleLine = true,
                                            placeholder = { Text("邮箱（可选）", fontSize = 12.sp, color = VRColors.TextMuted) },
                                            colors = textColors,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                                OutlinedTextField(
                                    value = loginPassword,
                                    onValueChange = { loginPassword = it },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    placeholder = { Text("密码（至少 6 位）", fontSize = 12.sp, color = VRColors.TextMuted) },
                                    colors = textColors,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Button(
                                    onClick = {
                                        if (isRegisterMode) {
                                            onRegister(loginAccount, loginPassword, regEmail, regDisplayName)
                                        } else {
                                            onLogin(loginAccount, loginPassword)
                                        }
                                    },
                                    enabled = !state.isAuthenticating,
                                    colors = ButtonDefaults.buttonColors(containerColor = VRColors.EmeraldAction),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 42.dp)
                                ) {
                                    Text(
                                        text = when {
                                            state.isAuthenticating -> "请稍候..."
                                            isRegisterMode -> "注册并绑定此头显"
                                            else -> "登录并绑定此头显"
                                        },
                                        fontSize = 12.sp,
                                        color = Color.White
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = VRColors.Border)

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

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onSaveDeviceProfile(deviceName, platform) },
                            border = BorderStroke(1.dp, VRColors.Border),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 46.dp)
                        ) {
                            Text("保存设备名", fontSize = 12.sp, color = VRColors.TextPrimary)
                        }
                        Button(
                            onClick = {
                                onSaveDeviceProfile(deviceName, platform)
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

            // Card 2: Export & Backup Import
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
                            text = "一键导出与备份导入",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = VRColors.TextPrimary
                        )
                        Text(
                            text = "${state.totalSessionCount} 会话 · ${state.baselines.size} 存量",
                            fontSize = 12.sp,
                            color = VRColors.TextSecondary,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                    }

                    Text(
                        text = "默认保存到头显 Download/VRTime/ 文件夹；也支持导入 VRTime 备份或 PC 端抢救工具生成的 JSON（含 SteamVR / VRChat / SRUM / 苹果健康历史）。",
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
                            Text("一键导出 JSON", fontSize = 12.sp, color = Color.White, maxLines = 1, softWrap = false)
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
                                    importJsonLauncher.launch(arrayOf("application/json", "*/*"))
                                }.onFailure {
                                    onCopiedMessage("当前设备不支持文件选择器，可通过 Web 看板导入 JSON 后自动云同步")
                                }
                            },
                            enabled = !state.isExporting,
                            contentPadding = btnPad,
                            border = BorderStroke(1.dp, VRColors.EmeraldDimBorder),
                            modifier = Modifier.heightIn(min = 42.dp)
                        ) {
                            Text("导入 JSON 备份", fontSize = 12.sp, color = VRColors.Emerald, maxLines = 1, softWrap = false)
                        }
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    saveJsonLauncher.launch(DataExporter.defaultFileName(ExportFormat.JSON))
                                }.onFailure { onExportDownloads(ExportFormat.JSON) }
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
                                }.onFailure { onExportDownloads(ExportFormat.CSV) }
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

    val rightColumn: @Composable (Modifier) -> Unit = { mod ->
        Column(
            modifier = mod,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Card 3: Historical Legacy Data Recovery & Manual Baseline
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = VRColors.Surface,
                border = BorderStroke(1.dp, VRColors.Border)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(11.dp)
                ) {
                    Text(
                        text = "历史存量数据抢救与补录",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = VRColors.TextPrimary
                    )
                    Text(
                        text = "一键扫描头显系统缓存：抢救近 10 天逐日明细 + 最多 2 年应用累计存量（自动扣除已有精确记录防重复），不污染每日热力图。",
                        fontSize = 12.sp,
                        color = VRColors.TextSecondary,
                        lineHeight = 18.sp
                    )

                    Button(
                        onClick = onScanHeadsetHistory,
                        enabled = !state.isScanningHistory,
                        colors = ButtonDefaults.buttonColors(containerColor = VRColors.SurfaceElevated),
                        border = BorderStroke(1.dp, VRColors.EmeraldDimBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                    ) {
                        Text(
                            text = if (state.isScanningHistory) "正在扫描头显历史存量..." else "一键扫描头显历史存量（近 2 年）",
                            fontSize = 12.sp,
                            color = VRColors.Emerald
                        )
                    }

                    HorizontalDivider(color = VRColors.Border)

                    Text("手动补录历史存量（旧设备 / 串流老账）", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = VRColors.TextPrimary)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = manualName,
                            onValueChange = { manualName = it },
                            singleLine = true,
                            placeholder = { Text("游戏名或“PICO历史总计”", fontSize = 11.sp, color = VRColors.TextMuted) },
                            colors = textColors,
                            modifier = Modifier.weight(1.4f)
                        )
                        OutlinedTextField(
                            value = manualHours,
                            onValueChange = { manualHours = it },
                            singleLine = true,
                            placeholder = { Text("小时(如180)", fontSize = 11.sp, color = VRColors.TextMuted) },
                            colors = textColors,
                            modifier = Modifier.weight(0.9f)
                        )
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        itemVerticalAlignment = Alignment.CenterVertically
                    ) {
                        listOf(
                            DevicePlatform.PICO to "PICO",
                            DevicePlatform.QUEST to "Quest",
                            DevicePlatform.PCVR to "PCVR"
                        ).forEach { (p, label) ->
                            val sel = manualPlatform == p
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(if (sel) VRColors.SurfaceElevated else VRColors.SurfaceAlt)
                                    .border(1.dp, if (sel) VRColors.Emerald else VRColors.Border, RoundedCornerShape(7.dp))
                                    .clickable {
                                        manualPlatform = p
                                        if (p == DevicePlatform.PCVR) manualStreaming = true
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(label, fontSize = 11.sp, color = if (sel) VRColors.TextPrimary else VRColors.TextSecondary)
                            }
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (manualStreaming) VRColors.StreamBg else VRColors.SurfaceAlt)
                                .border(1.dp, if (manualStreaming) VRColors.StreamBorder else VRColors.Border, RoundedCornerShape(7.dp))
                                .clickable { manualStreaming = !manualStreaming }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = if (manualStreaming) "串流 ✓" else "标记为串流",
                                fontSize = 11.sp,
                                color = if (manualStreaming) VRColors.StreamPurple else VRColors.TextSecondary
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                onAddManualBaseline(manualName, manualHours, manualPlatform, manualStreaming)
                                if (manualName.isNotBlank() && (manualHours.toDoubleOrNull() ?: 0.0) > 0.0) {
                                    manualName = ""
                                    manualHours = ""
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            border = BorderStroke(1.dp, VRColors.EmeraldDimBorder),
                            modifier = Modifier.heightIn(min = 36.dp)
                        ) {
                            Text("添加存量", fontSize = 11.sp, color = VRColors.Emerald)
                        }
                    }

                    if (state.baselines.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            state.baselines.take(6).forEach { b ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(VRColors.SurfaceAlt)
                                        .border(1.dp, VRColors.BorderSubtle, RoundedCornerShape(8.dp))
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        DeviceBadge(platform = b.platform, label = b.platform.displayName)
                                        Text(
                                            text = b.appName,
                                            fontSize = 12.sp,
                                            color = VRColors.TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = formatDuration(b.durationMs),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = VRColors.TextPrimary,
                                            style = TextStyle(fontFeatureSettings = "tnum")
                                        )
                                        if (!b.baselineId.startsWith("demo:")) {
                                            Text(
                                                text = "×",
                                                fontSize = 14.sp,
                                                color = VRColors.TextMuted,
                                                modifier = Modifier
                                                    .clickable { onDeleteBaseline(b.baselineId) }
                                                    .padding(horizontal = 4.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Card 4: System Permission & Streaming Whitelist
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
                                "展示示例热力图与历史存量，关闭后只显示真实采集记录",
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
                        StreamingCatalog.builtInStreamingPackages.values.distinct().forEach { label ->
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
                            placeholder = { Text("自定义串流包名", fontSize = 11.sp, color = VRColors.TextMuted) },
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
                leftColumn(Modifier.weight(1f))
                rightColumn(Modifier.weight(1f))
            }
        } else {
            leftColumn(Modifier.fillMaxWidth())
            rightColumn(Modifier.fillMaxWidth())
        }
    }
}
