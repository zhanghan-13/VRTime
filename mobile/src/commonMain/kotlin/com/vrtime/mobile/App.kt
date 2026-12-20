package com.vrtime.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*

internal val Ink = Color(0xff103c34)
internal val Green = Color(0xff006e51)
internal val Mint = Color(0xff96f1bd)
internal val Muted = Color(0xff566e66)
internal val Light = Color(0xffe3f3ed)
internal val Paper = Color(0xfff4f8f6)
internal val Panel = RoundedCornerShape(24.dp)

internal enum class Page(val title: String) {
    Calendar("日历"), Games("游戏排行"), Share("分享卡")
}

@Stable
internal class State(val device: Device, private val scope: CoroutineScope) {
    var client by mutableStateOf(Session.restore(device)?.let { Client(device, it) })
        private set
    var page by mutableStateOf(Page.Calendar)
    var profile by mutableStateOf<Profile?>(null)
        private set
    var calendarGame by mutableStateOf<CalendarGame?>(null)
        private set
    var selectedDate by mutableStateOf("")
        private set
    private var fullDay by mutableStateOf<Day?>(null)
    val day get() = fullDay?.forGame(calendarGame?.id)
    var cardProfile by mutableStateOf<Profile?>(null)
        private set
    var sharing by mutableStateOf<Sharing?>(null)
        private set
    var visibility by mutableStateOf<List<GameVisibility>?>(null)
        private set
    var shareLoaded by mutableStateOf(false)
        private set
    var qr by mutableStateOf<ImageBitmap?>(null)
        private set
    var working by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
    var error by mutableStateOf("")

    private fun clearSession() {
        if (!device.storeSession("")) message = "未能清除设备登录状态，请检查系统存储"
        client = null
        profile = null
        calendarGame = null
        selectedDate = ""
        fullDay = null
        clearShare()
        page = Page.Calendar
    }

    private fun clearShare() {
        cardProfile = null
        sharing = null
        visibility = null
        shareLoaded = false
        qr = null
    }

    // Only one write, refresh or date change can be in flight. Avoid restoring stale UI after logout.
    fun runTask(block: suspend () -> Unit) {
        if (working) return
        working = true
        message = ""
        error = ""
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: RequestError) {
                if (e.status == 401) clearSession()
                error = e.message.orEmpty()
            } catch (_: Exception) {
                error = "操作失败，请检查网络连接和 VRTime 服务版本后重试"
            } finally {
                working = false
            }
        }
    }

    fun login(address: String, account: String, password: String, register: Boolean) = runTask {
        val connected = Client.login(device, address, account, password, register)
        client = connected
        if (!device.storeSession(connected.session.encode())) message = "无法保存登录状态，本次仍可使用"
        load(connected)
    }

    fun logout() = runTask {
        val active = client
        clearSession()
        try {
            active?.logout()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message = "已退出本机，未能通知服务器撤销登录"
        }
    }

    fun refresh() = runTask { load(checkNotNull(client)) }

    private suspend fun load(active: Client) {
        clearShare()
        if (page == Page.Share) loadShare(active)
        showCalendar(active.calendar(profile?.year), calendarGame?.id)
    }

    private suspend fun showCalendar(initial: Profile, gameId: String?) {
        var data = initial
        var game = data.calendarGames.find { it.id == gameId }
        val years = game?.years ?: data.years
        // A game can first appear in a different year. A refresh can also remove a year's last play.
        if (data.year != null && data.year !in years) {
            val target = years.firstOrNull() ?: data.today.take(4).toInt()
            if (target != data.year) {
                data = checkNotNull(client).calendar(target)
                game = data.calendarGames.find { it.id == gameId }
            }
        }
        val days = game?.dailyMs ?: data.heatmap
        val date = selectedDate.takeIf { it in days } ?: days.keys.maxOrNull() ?: data.endDate
        val refreshDay = data !== profile || fullDay?.date != date
        profile = data
        calendarGame = game
        if (refreshDay) loadDay(date)
    }

    fun selectYear(year: Int) = runTask {
        val data = checkNotNull(profile)
        if (year != data.year && year in (calendarGame?.years ?: data.years)) {
            showCalendar(checkNotNull(client).calendar(year), calendarGame?.id)
        }
    }

    fun filterGame(id: String?) = runTask {
        showCalendar(checkNotNull(profile), id)
    }

    fun select(date: String) = runTask { loadDay(date) }

    private suspend fun loadDay(date: String) {
        selectedDate = date
        fullDay = null
        fullDay = checkNotNull(client).day(date, annual = profile?.year != null)
    }

    fun goTo(next: Page) {
        if (working) return
        page = next
        message = ""
        error = ""
        if (next == Page.Share) runTask {
            clearShare()
            loadShare(checkNotNull(client))
        }
    }

    private suspend fun loadShare(active: Client, name: String? = null, times: Boolean = false, rotate: Boolean = false) {
        cardProfile = null
        val settings = active.sharing(name, times, rotate)
        sharing = settings
        qr = null
        shareLoaded = true
        if (name != null) message = if (rotate) "旧链接已经失效" else "已保存分享设置"
        // Keep link management available even if the server predates game visibility.
        visibility = null
        visibility = active.shareVisibility()
        cardProfile = active.profile()
        if (settings != null) qr = active.qr(settings)
    }

    fun updateVisibility(change: GameVisibility? = null) = runTask {
        val active = checkNotNull(client)
        // A lost response may still mean the server saved the change.
        cardProfile = null
        try {
            visibility = active.shareVisibility(change)
        } catch (e: Exception) {
            visibility = null
            throw e
        }
        cardProfile = active.profile()
        if (qr == null) sharing?.let { qr = active.qr(it) }
    }

    fun save(name: String, times: Boolean, rotate: Boolean) = runTask {
        loadShare(checkNotNull(client), name, times, rotate)
    }

    fun revoke() = runTask {
        checkNotNull(client).revoke()
        sharing = null
        qr = null
        message = "已关闭分享，原来的二维码和链接均已失效"
    }
}

@Composable
internal fun VRTime(device: Device) {
    val scope = rememberCoroutineScope()
    val state = remember(device) { State(device, scope) }
    LaunchedEffect(state) { if (state.client != null) state.refresh() }
    MaterialTheme(colorScheme = lightColorScheme(
        primary = Green, onPrimary = Color.White, surface = Color.White,
        background = Paper, onSurface = Ink, onBackground = Ink, onSurfaceVariant = Muted,
        outline = Color(0xff91aaa0), outlineVariant = Light
    )) {
        Box(Modifier.fillMaxSize().background(Paper).safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 620.dp).fillMaxWidth().fillMaxHeight()) {
                val active = state.client
                if (active == null) {
                    Login(state)
                } else {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Wordmark()
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = state::refresh, enabled = !state.working) { Text("刷新") }
                        TextButton(onClick = state::logout, enabled = !state.working) { Text("退出") }
                    }
                    Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(Light).padding(4.dp)) {
                        Page.entries.forEach { page ->
                            val selected = page == state.page
                            Box(Modifier.weight(1f).clip(RoundedCornerShape(11.dp))
                                .background(if (selected) Color.White else Color.Transparent)
                                .clickable(enabled = !state.working && !selected) { state.goTo(page) }
                                .padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                                Text(page.title, color = if (selected) Green else Muted,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                            }
                        }
                    }
                    Feedback(state)
                    val data = state.profile
                    if (data != null) {
                        key(state.page) {
                            when (state.page) {
                                Page.Calendar -> CalendarPanel(data, state)
                                Page.Games -> GamesPanel(data)
                                Page.Share -> SharingPanel(state)
                            }
                        }
                    } else if (!state.working) {
                        Text("未能载入云端记录，请点刷新重试。", Modifier.padding(24.dp), color = Muted)
                    }
                }
            }
        }
    }
}

@Composable
internal fun Wordmark(tint: Color = Ink, accent: Color = Green) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Canvas(Modifier.size(33.dp, 25.dp)) {
            val path = Path().apply {
                moveTo(0.08f, 0.65f)
                cubicTo(0.10f, 0.22f, 0.13f, 0.16f, 0.34f, 0.16f)
                lineTo(0.66f, 0.16f)
                cubicTo(0.87f, 0.16f, 0.90f, 0.22f, 0.92f, 0.65f)
                cubicTo(0.95f, 0.92f, 0.72f, 0.98f, 0.60f, 0.79f)
                cubicTo(0.55f, 0.70f, 0.45f, 0.70f, 0.40f, 0.79f)
                cubicTo(0.28f, 0.98f, 0.05f, 0.92f, 0.08f, 0.65f)
                close()
                transform(Matrix().apply { scale(size.width, size.height) })
            }
            drawPath(path, accent)
            for (x in listOf(0.31f, 0.69f)) {
                drawCircle(if (accent == Green) Color.White else Ink, size.height * 0.09f, Offset(size.width * x, size.height * 0.50f))
            }
        }
        Text("VRTime", color = tint, fontWeight = FontWeight.ExtraBold, fontSize = 22.sp, letterSpacing = (-0.7).sp)
    }
}

@Composable
private fun Feedback(state: State) {
    Box(Modifier.fillMaxWidth().height(8.dp), contentAlignment = Alignment.Center) {
        if (state.working) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
    }
    val feedback = state.error.ifBlank { state.message }
    if (feedback.isNotBlank()) {
        Text(feedback, Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            color = if (state.error.isNotEmpty()) MaterialTheme.colorScheme.error else Green, fontSize = 14.sp)
    }
}

@Composable
private fun Login(state: State) {
    var register by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf(DEFAULT_ORIGIN) }
    var account by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val ready = !state.working && address.isNotBlank() && account.isNotBlank() && password.isNotEmpty()
    val full = Modifier.fillMaxWidth()
    Column(full.verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Wordmark()
        Spacer(Modifier.height(8.dp))
        Text(if (register) "创建账号" else "我的 VR 时光", fontSize = 32.sp,
            fontWeight = FontWeight.Bold, color = Ink)
        Text("登录头显使用的服务器和账号，查看 PICO、Quest 与 SteamVR 同步的记录。", color = Muted)
        OutlinedTextField(address, { address = it }, full, singleLine = true,
            label = { Text("服务地址") }, placeholder = { Text("https://vr.example.com") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), enabled = !state.working)
        if (state.device.allowLoopback) {
            TextButton(onClick = { address = "http://127.0.0.1:18965" }, enabled = !state.working) { Text("USB 调试 · 填入本机地址") }
        }
        OutlinedTextField(account, { account = it }, full, singleLine = true,
            label = { Text(if (register) "用户名" else "用户名或邮箱") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), enabled = !state.working)
        OutlinedTextField(password, { password = it }, full, singleLine = true,
            label = { Text(if (register) "密码（至少 6 位）" else "密码") }, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), enabled = !state.working)
        Feedback(state)
        Button(onClick = { state.login(address, account, password, register) },
            modifier = full.heightIn(min = 54.dp), enabled = ready) {
            Text(if (register) "注册并登录" else "登录", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        TextButton(onClick = { register = !register; state.error = ""; password = "" },
            modifier = full, enabled = !state.working) {
            Text(if (register) "已有账号，返回登录" else "还没有账号？注册")
        }
        Text("仅连接你信任的服务器。VRTime 不读取手机应用的使用记录。", color = Muted, fontSize = 13.sp)
    }
}

@Composable
internal fun Label(text: String, modifier: Modifier = Modifier, color: Color = Muted) {
    Text(text, modifier, color = color, fontSize = 13.sp, lineHeight = 19.sp, overflow = TextOverflow.Ellipsis)
}
