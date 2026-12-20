package com.vrtime.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vrtime.app.data.DataExporter
import com.vrtime.app.model.SyncConfig
import com.vrtime.app.sync.CloudSyncClient
import com.vrtime.app.sync.GameVisibility
import com.vrtime.app.sync.ShareCardData
import com.vrtime.app.sync.ShareSettings
import com.vrtime.app.ui.components.renderShareCard
import com.vrtime.app.ui.theme.VRColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ShareEntry(config: SyncConfig) {
    // Dismiss the preview and cancel its requests on any account or host change.
    key(config.serverUrl, config.accountUserId, config.syncToken) {
        var open by remember { mutableStateOf(false) }
        OutlinedButton(
            onClick = { open = true },
            enabled = config.isAccountLoggedIn,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, if (config.isAccountLoggedIn) VRColors.Emerald else VRColors.Border)
        ) {
            Text(
                if (config.isAccountLoggedIn) "分享游玩时长 · 管理访客页" else "登录后可分享游玩时长",
                fontSize = 13.sp
            )
        }
        if (open && config.isAccountLoggedIn) ShareDialog(config) { open = false }
    }
}

private enum class LinkChange { ROTATE, REVOKE }

@Composable
private fun ShareDialog(config: SyncConfig, onClose: () -> Unit) {
    val client = remember { CloudSyncClient() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf<ShareSettings?>(null) }
    var profile by remember { mutableStateOf<ShareCardData?>(null) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var games by remember { mutableStateOf<List<GameVisibility>?>(null) }
    var choosing by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var showTimes by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(true) }
    var changing by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<LinkChange?>(null) }
    var error by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }

    // An update may succeed even if the subsequent card download fails. Keep revocation available.
    suspend fun load(change: Boolean = false, action: suspend () -> ShareSettings) {
        busy = true
        changing = change
        error = ""
        notice = ""
        preview = null
        profile = null
        settings = null
        try {
            val saved = action()
            changing = false
            settings = saved
            name = saved.name
            showTimes = saved.showTimes
            // Older self-hosted servers may still need to revoke an existing link.
            games = client.shareVisibility(config).getOrNull()
            if (games == null) {
                error = "无法确认隐藏设置，请重新读取或检查服务版本。"
            } else {
                profile = client.getShareCard(config, saved).getOrThrow()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val detail = if (e is IllegalStateException) e.message else null
            error = when {
                changing -> "未确认分享状态，请刷新后检查。"
                settings == null -> "无法读取分享设置，请检查网络和服务端版本。"
                else -> "无法生成卡片，请刷新重试。"
            } + detail.orEmpty()
        } finally {
            busy = false
            changing = false
        }
    }

    fun updateVisibility(current: ShareSettings, change: GameVisibility? = null) {
        if (busy) return
        busy = true
        changing = change != null
        notice = ""
        error = ""
        // If the write succeeds but the response is lost, never export the old card.
        preview = null
        profile = null
        scope.launch {
            try {
                games = client.shareVisibility(config, change).getOrNull()
                if (games != null) {
                    profile = client.getShareCard(config, current).getOrNull()
                    if (profile == null) error = "无法生成卡片，请刷新重试。"
                } else {
                    error = "无法确认隐藏设置，请重新读取或检查服务版本。"
                }
            } finally {
                changing = false
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) { load { client.getShare(config).getOrThrow() } }
    val saved = settings
    val enabled = saved?.enabled == true
    val dirty = saved != null && (saved.name != name.trim() || saved.showTimes != showTimes)
    val cardName = if (enabled) saved.name else name.trim().ifBlank { "VR 玩家" }
    LaunchedEffect(profile, cardName) {
        val data = profile ?: return@LaunchedEffect
        if (!enabled) delay(140)
        preview = withContext(Dispatchers.Default) { renderShareCard(data, cardName) }
    }

    val controls: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(
                when {
                    busy -> "正在处理…"
                    saved == null -> "分享状态未知"
                    enabled -> "访客页已开启"
                    else -> "仅自己可见"
                },
                color = if (enabled) VRColors.Emerald else VRColors.TextPrimary,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                "开启后，任何拿到链接的人都能看到公开昵称、累计时长和游戏排行。访客页随同步更新，可按年查看每日记录。累计活跃天数涵盖所有年份，海报热力图显示近 26 周。",
                color = VRColors.TextSecondary, fontSize = 13.sp, lineHeight = 20.sp
            )
            if (saved != null && ShareSettings.localOnly(saved.origin(config.serverUrl))) {
                Text(
                    if (enabled) "当前二维码仅限本机使用。请先配置手机能访问的访客页地址。"
                    else "当前通过本机或模拟器同步。跨设备扫码需要在服务端配置访客页地址。",
                    fontSize = 13.sp, color = VRColors.WarningAmber
                )
            }
            if (error.isNotEmpty()) Text(error, color = VRColors.ErrorRed, fontSize = 13.sp)
            if (notice.isNotEmpty()) Text(notice, color = VRColors.Emerald, fontSize = 13.sp)
            if (saved != null) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { if (it.codePointCount(0, it.length) <= 32) name = it },
                    singleLine = true, enabled = !busy,
                    label = { Text("公开昵称（最多 32 字）") },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 46.dp)
                        .toggleable(showTimes, enabled = !busy, role = Role.Checkbox) { showTimes = it },
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = showTimes, onCheckedChange = null, enabled = !busy)
                    Text("同时公开每次游玩的起止时刻和平台", fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = {
                        choosing = true
                        if (games == null) updateVisibility(saved)
                    },
                    enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp)
                ) {
                    Text(games?.let { "隐藏游戏 · 已隐藏 ${it.count { game -> game.hidden }} 款" } ?: "隐藏游戏 · 重新读取")
                }
                if (!enabled || dirty) {
                    Button(
                        onClick = {
                            scope.launch {
                                load(change = true) { client.publishShare(config, name, showTimes).getOrThrow() }
                            }
                        },
                        enabled = !busy && name.isNotBlank() && profile != null,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp)
                    ) { Text(if (enabled) "保存并更新访客页" else "开启分享并生成二维码") }
                }
                if (enabled) {
                    val link = saved.link(config.serverUrl)
                    Text(link, fontSize = 12.sp, color = VRColors.TextSecondary)
                    val card = preview
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                            enabled = !busy && !dirty && card != null,
                            onClick = {
                                if (card != null) scope.launch {
                                    busy = true
                                    notice = ""
                                    error = ""
                                    try {
                                        val path = withContext(Dispatchers.IO) {
                                            val file = "vrtime-${System.currentTimeMillis()}.png"
                                            DataExporter.writeDownload(context, file, "image/png") {
                                                check(card.compress(Bitmap.CompressFormat.PNG, 100, it))
                                            }
                                        }
                                        notice = "已保存到 $path"
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        error = "保存失败，请检查可用存储空间。"
                                    } finally {
                                        busy = false
                                    }
                                }
                            }
                        ) { Text("保存分享卡") }
                        OutlinedButton(
                            modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                            enabled = !busy && !dirty && games != null,
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("VRTime", link))
                                notice = "已复制访客页链接"
                            }
                        ) { Text("复制链接") }
                    }
                    Row {
                        TextButton(onClick = { pending = LinkChange.ROTATE }, enabled = !busy && !dirty && games != null) {
                            Text("更换链接")
                        }
                        TextButton(onClick = { pending = LinkChange.REVOKE }, enabled = !busy) {
                            Text("关闭分享", color = VRColors.ErrorRed)
                        }
                    }
                }
            }
        }
    }
    Dialog(
        onDismissRequest = { if (!changing) onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.padding(14.dp).widthIn(max = 800.dp).fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = VRColors.Surface, contentColor = VRColors.TextPrimary
        ) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("分享游玩时长", Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    TextButton(
                        enabled = !busy,
                        onClick = { scope.launch { load { client.getShare(config).getOrThrow() } } }
                    ) { Text("刷新") }
                    TextButton(enabled = !changing, onClick = onClose) { Text("关闭") }
                }
                BoxWithConstraints(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    val card = preview
                    val picture: @Composable () -> Unit = {
                        if (card != null) Image(
                            card.asImageBitmap(), "游玩时长分享卡",
                            modifier = Modifier.width(328.dp).aspectRatio(0.8f).clip(RoundedCornerShape(12.dp))
                        )
                    }
                    if (maxWidth >= 680.dp && card != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                            picture()
                            controls()
                        }
                    } else {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            controls()
                            picture()
                        }
                    }
                }
            }
        }
    }

    if (choosing && saved != null) {
        var query by remember { mutableStateOf("") }
        val choices = games?.filter { it.name.contains(query.trim(), ignoreCase = true) }
        AlertDialog(
            onDismissRequest = { if (!busy) choosing = false },
            title = { Text("隐藏游戏") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("勾选后立即保存。只有你能看到这些游戏，访客主页、分享卡和公开榜的时长及明细都会排除它们。")
                    when {
                        choices == null -> if (!busy) {
                            Text(error, color = VRColors.ErrorRed)
                            TextButton(onClick = { updateVisibility(saved) }) { Text("重新读取") }
                        }
                        games.isNullOrEmpty() -> Text("还没有同步的游戏")
                        else -> {
                            OutlinedTextField(query, { query = it }, label = { Text("搜索游戏") },
                                singleLine = true, modifier = Modifier.fillMaxWidth())
                            if (choices.isEmpty()) Text("未找到匹配的游戏")
                            LazyColumn(Modifier.heightIn(max = 264.dp)) {
                                items(choices, key = { it.id }) { game ->
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                            .toggleable(game.hidden, enabled = !busy, role = Role.Checkbox) {
                                                updateVisibility(saved, game.copy(hidden = it))
                                            },
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Checkbox(game.hidden, onCheckedChange = null, enabled = !busy)
                                        Text(game.name)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { choosing = false }, enabled = !busy) {
                    Text(if (busy) "正在处理…" else "完成")
                }
            }
        )
    }

    pending?.let { operation ->
        val revoke = operation == LinkChange.REVOKE
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(if (revoke) "关闭分享？" else "更换访客页链接？") },
            text = { Text("旧链接和旧二维码将立即失效。已保存的图片仍会显示卡片上的内容。") },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    scope.launch {
                        load(change = true) {
                            if (revoke) {
                                client.revokeShare(config).getOrThrow()
                            } else {
                                client.publishShare(config, name, showTimes, rotate = true).getOrThrow()
                            }
                        }
                    }
                }) { Text(if (revoke) "关闭分享" else "更换链接") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("取消") } }
        )
    }
}
