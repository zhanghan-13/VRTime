package com.vrtime.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun SharingPanel(state: State) {
    val profile = state.cardProfile
    val share = state.sharing
    val qr = state.qr
    val layer = rememberGraphicsLayer()
    val full = Modifier.fillMaxWidth()
    if (!state.shareLoaded || profile == null) {
        if (!state.working) TextButton({ state.goTo(Page.Share) }) { Text("重试") }
        return
    }
    var nickname by remember(share) { mutableStateOf(share?.nickname.orEmpty()) }
    var times by remember(share) { mutableStateOf(share?.times == true) }
    var confirmation by remember { mutableStateOf("") }
    val ready = !state.working
    val changed = share == null || nickname.trim() != share.nickname || times != share.times
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (share != null) {
            if (share.origin.substringAfter("://").substringBefore(":") in listOf("127.0.0.1", "localhost", "10.0.2.2")) {
                Text("二维码指向本机，其他设备扫码无法打开。请为服务端配置访客可访问的 VRTIME_PUBLIC_URL。", color = MaterialTheme.colorScheme.error)
            }
            val link = share.link
            if (qr != null) {
                Box(full.drawWithContent {
                    layer.record { this@drawWithContent.drawContent() }
                    drawLayer(layer)
                }) {
                    ShareCard(profile, share, qr)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = {
                    state.runTask { state.device.shareCard(layer.toImageBitmap()) }
                }, enabled = ready && qr != null, modifier = Modifier.weight(1f)) { Text("分享图片") }
                OutlinedButton(onClick = {
                    state.device.copyLink(link)
                    state.message = "链接已复制"
                }, enabled = ready, modifier = Modifier.weight(1f)) { Text("复制链接") }
            }
            SelectionContainer { Label(link) }
            HorizontalDivider()
        }
        Text(if (share == null) "创建公开个人页" else "分享设置", color = Ink,
            fontWeight = FontWeight.Bold, fontSize = 22.sp)
        Label("任何拿到链接的人都能看到公开昵称、累计时长和游戏排行。访客主页随同步更新，可按年查看每日记录。累计活跃天数涵盖所有年份，卡片热力图显示近 26 周。")
        OutlinedTextField(value = nickname, onValueChange = { nickname = it },
            modifier = full, label = { Text("公开昵称（1–32 字）") }, enabled = ready, singleLine = true)
        Row(full, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                Text("公开具体时段", color = Ink, fontWeight = FontWeight.SemiBold)
                Label(if (times) "访客可见有准确记录的起止时刻和平台" else "只展示按天汇总的游戏时长")
            }
            Switch(checked = times, onCheckedChange = { times = it }, enabled = ready)
        }
        Button(onClick = { state.save(nickname, times, false) }, modifier = full,
            enabled = ready && changed && nickname.isNotBlank()) {
            Text(if (share == null) "开启分享并生成卡片" else "保存分享设置")
        }
        if (share != null) {
            Row(full, horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { confirmation = "更换链接" }, enabled = ready && !changed) { Text("更换链接") }
                TextButton(onClick = { confirmation = "关闭分享" }, enabled = ready) {
                    Text("关闭分享", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
    if (confirmation.isNotEmpty()) {
        AlertDialog(onDismissRequest = { confirmation = "" }, title = { Text(confirmation) },
            text = { Text("已有二维码和链接将立即失效。已发送的图片仍然可见。") },
            confirmButton = {
                TextButton(onClick = {
                    if (confirmation == "关闭分享") state.revoke() else state.save(nickname, times, true)
                    confirmation = ""
                }) { Text("确认" + confirmation) }
            },
            dismissButton = { TextButton(onClick = { confirmation = "" }) { Text("取消") } })
    }
}

@Composable
private fun ShareCard(profile: Profile, share: Sharing, qr: ImageBitmap) {
    Highlight {
        Wordmark(Color.White, Mint)
        Spacer(Modifier.height(6.dp))
        Text(share.nickname, color = Mint, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Label("累计游玩", color = Color.White)
        Text(duration(profile.total), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 38.sp)
        Label("近 7 天 ${duration(profile.week)}   ·   近 182 天活跃 ${profile.activeDays} 天", color = Mint)
        val days = remember(profile.today) { recentDays(profile.today, 182) }
        Canvas(Modifier.fillMaxWidth().aspectRatio(26f / 7f)) {
            val step = size.width / 26
            days.forEachIndexed { index, date ->
                val color = when (profile.heatmap[date] ?: 0) {
                    0L -> Color.White.copy(alpha = 0.09f)
                    in 1L until 1800_000L -> Color(0xff227760)
                    in 1800_000L until 3600_000L -> Color(0xff25a779)
                    in 3600_000L until 7200_000L -> Color(0xff48cc94)
                    else -> Mint
                }
                drawRoundRect(color, Offset(index / 7 * step, index % 7 * step),
                    Size(step * 0.84f, step * 0.84f), CornerRadius(step * 0.14f))
            }
        }
        for ((index, game) in profile.games.take(3).withIndex()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("0${index + 1}    ${game.name}", Modifier.weight(1f).padding(end = 6.dp), color = Color.White,
                    fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Label(duration(game.total), color = Mint)
            }
        }
        Spacer(Modifier.height(3.dp))
        HorizontalDivider(color = Color.White.copy(alpha = 0.25f))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("扫码看我的 VR 时光", color = Color.White, fontWeight = FontWeight.Bold)
                Label(profile.today, color = Mint)
            }
            Image(qr, "个人页二维码", Modifier.size(112.dp), filterQuality = FilterQuality.None)
        }
    }
}
