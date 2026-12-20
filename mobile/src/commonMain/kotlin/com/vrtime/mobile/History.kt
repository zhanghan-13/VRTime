package com.vrtime.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun Highlight(content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxWidth().clip(Panel)
        .background(Brush.linearGradient(listOf(Color(0xff0c332f), Color(0xff056449))))) {
        Canvas(Modifier.matchParentSize()) {
            val anchor = Offset(size.width, 0f)
            for (r in 1..6) {
                drawCircle(Mint.copy(alpha = 0.14f), size.width * r / 11, anchor, style = Stroke(1.dp.toPx()))
            }
        }
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(7.dp), content = content)
    }
}

@Composable
internal fun CalendarPanel(profile: Profile, state: State) {
    val day = state.day
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Highlight {
            Text(profile.owner, color = Mint, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            Label("累计游玩", color = Color.White)
            Text(duration(profile.total), color = Color.White, fontWeight = FontWeight.Bold,
                fontSize = 32.sp, lineHeight = 40.sp, letterSpacing = (-1).sp)
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Label("近 7 天", color = Mint)
                    Text(duration(profile.week), color = Color.White, fontWeight = FontWeight.SemiBold)
                }
                Column(Modifier.weight(1f)) {
                    Label(if (profile.lifetimeActiveDays != null) "累计活跃" else "近 182 天活跃", color = Mint)
                    Text("${profile.lifetimeActiveDays ?: profile.activeDays} 天", color = Color.White,
                        fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Calendar(profile, state)
        if (day != null) {
            Column(Modifier.fillMaxWidth().background(Color.White, Panel).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(day.date, Modifier.weight(1f), fontWeight = FontWeight.Bold, color = Ink, fontSize = 18.sp)
                    Text(duration(day.total), color = Green, fontWeight = FontWeight.Bold)
                }
                if (day.games.isEmpty()) Label("这天没有游玩记录")
                for (game in day.games) {
                    HorizontalDivider()
                    Row {
                        Text(game.name, Modifier.weight(1f).padding(end = 8.dp), color = Ink, fontWeight = FontWeight.Bold)
                        Text(duration(game.total), color = Green)
                    }
                    for (play in game.sessions) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Label(interval(play, day.offset) + "  ·  " + play.platform, Modifier.weight(1f))
                            Label(duration(play.duration))
                        }
                    }
                    val noTime = game.total - game.sessions.sumOf { it.duration }
                    if (noTime > 0) Label("另有 ${duration(noTime)} 仅记录到当天")
                }
                if (day.games.isNotEmpty()) Label("按服务器时区 ${zone(day.offset)} 显示")
            }
        } else if (state.working) {
            // Keep the calendar in place when the previous day's details were scrolled into view.
            Column(Modifier.fillMaxWidth().heightIn(min = 160.dp).background(Color.White, Panel).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(state.selectedDate, fontWeight = FontWeight.Bold, color = Ink, fontSize = 18.sp)
                Label("正在读取当天记录…")
            }
        } else {
            Label("点选日历可查看当天记录")
        }
        if (profile.legacy > 0) Label("累计时长包含 ${duration(profile.legacy)} 历史存量，这部分没有具体日期。")
    }
}

@Composable
private fun GamePicker(games: List<CalendarGame>, state: State) {
    val current = state.calendarGame
    var expanded by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val menuWidth = maxWidth
        TextButton(
            onClick = { expanded = true }, enabled = !state.working,
            modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.textButtonColors(containerColor = Light),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Text(current?.name ?: "全部游戏", Modifier.weight(1f), maxLines = 1,
                overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            Text("▾", Modifier.padding(start = 8.dp), fontSize = 18.sp)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false },
            modifier = Modifier.width(menuWidth).heightIn(max = 320.dp)) {
            for (game in listOf(null) + games) {
                val selected = game?.id == current?.id
                DropdownMenuItem(
                    text = {
                        Text(game?.name ?: "全部游戏", color = if (selected) Green else Ink,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                    },
                    onClick = {
                        expanded = false
                        if (!selected) state.filterGame(game?.id)
                    }
                )
            }
        }
    }
}

@Composable
private fun YearPicker(year: Int, years: List<Int>, state: State) {
    var expanded by remember { mutableStateOf(false) }
    val index = years.indexOf(year)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { state.selectYear(years[index + 1]) },
            enabled = index in 0 until years.lastIndex && !state.working) { Text("上一年") }
        Box {
            TextButton(onClick = { expanded = true }, enabled = !state.working) {
                Text("$year 年", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Ink)
                Text("▾", Modifier.padding(start = 6.dp), fontSize = 18.sp)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false },
                modifier = Modifier.heightIn(max = 320.dp)) {
                for (item in years) {
                    DropdownMenuItem(
                        text = { Text("$item 年", color = if (item == year) Green else Ink,
                            fontWeight = if (item == year) FontWeight.Bold else FontWeight.Normal) },
                        onClick = {
                            expanded = false
                            if (item != year) state.selectYear(item)
                        }
                    )
                }
            }
        }
        TextButton(onClick = { state.selectYear(years[index - 1]) },
            enabled = index > 0 && !state.working) { Text("下一年") }
    }
}

@Composable
private fun Calendar(profile: Profile, state: State) {
    val selected = state.selectedDate
    val month = Month.of(selected)
    val heatmap = state.calendarGame?.dailyMs ?: profile.heatmap
    val years = state.calendarGame?.years ?: profile.years
    fun moveTo(value: Month) {
        val date = heatmap.keys.filter { it.startsWith(value.key) }.maxOrNull()
            ?: minOf(value.date(value.days), profile.endDate)
        state.select(date)
    }
    Column(Modifier.fillMaxWidth().background(Color.White, Panel).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (profile.calendarGames.isNotEmpty()) {
            GamePicker(profile.calendarGames, state)
        }
        if (profile.year != null && years.size > 1) {
            YearPicker(profile.year, years, state)
        }
        if (profile.year != null || profile.calendarGames.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                if (profile.year != null && years.size <= 1) {
                    Text("${profile.year} 年", fontWeight = FontWeight.Bold, color = Ink)
                    Spacer(Modifier.weight(1f))
                }
                val range = if (profile.year == null) "近 182 天" else ""
                Label("${range}活跃 ${heatmap.size} 天 · ${duration(heatmap.values.sum())}", color = Green)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { moveTo(month.previous()) },
                enabled = month.key > profile.startDate.take(7) && !state.working) { Text("上月") }
            Spacer(Modifier.weight(1f))
            val monthLabel = if (profile.year == null) "${month.year} 年 ${month.month} 月" else "${month.month} 月"
            Text(monthLabel, fontWeight = FontWeight.Bold, color = Ink)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { moveTo(month.next()) },
                enabled = month.key < profile.endDate.take(7) && !state.working) { Text("下月") }
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
            for (weekday in "一二三四五六日") {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Label(weekday.toString()) }
            }
        }
        repeat((month.firstWeekday + month.days + 6) / 7) { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (col in 0..6) {
                    val ordinal = row * 7 + col + 1 - month.firstWeekday
                    if (ordinal !in 1..month.days) {
                        Spacer(Modifier.weight(1f))
                        continue
                    }
                    val date = month.date(ordinal)
                    val enabled = date in profile.startDate..profile.endDate
                    val ms = heatmap[date] ?: 0
                    val shape = RoundedCornerShape(9.dp)
                    val color = when {
                        !enabled -> Color.Transparent
                        ms >= 7200_000 -> Green
                        ms >= 3600_000 -> Color(0xff75d4ab)
                        ms > 0 -> Color(0xffc4efdb)
                        else -> Paper
                    }
                    Box(Modifier.weight(1f).heightIn(min = 38.dp).clip(shape).background(color)
                        .then(if (selected == date) Modifier.border(2.dp, Ink, shape) else Modifier)
                        .semantics { contentDescription = if (enabled) "$date ${duration(ms)}" else date }
                        .clickable(enabled = enabled && !state.working) { state.select(date) },
                        contentAlignment = Alignment.Center) {
                        Text(ordinal.toString(), fontSize = 14.sp, fontWeight = FontWeight.Medium,
                            color = when { !enabled -> Color(0xffb4c1ba); color == Green -> Color.White; else -> Ink })
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Label(if (profile.year == null && profile.calendarGames.isEmpty()) "最近 182 天" else "点选日期查看记录",
                Modifier.weight(1f))
            Label("少")
            for (color in listOf(Paper, Color(0xffc4efdb), Color(0xff75d4ab), Green)) {
                Box(Modifier.size(12.dp).background(color, CircleShape))
            }
            Label("多")
        }
    }
}

@Composable
internal fun GamesPanel(profile: Profile) {
    var expanded by remember { mutableStateOf<Int?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text("累计时长", color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Label(if (profile.games.isEmpty()) "还没有游戏记录，请先在头显同步。" else "共 ${profile.games.size} 款应用，点开查看各平台时长")
        }
        itemsIndexed(profile.games) { index, game ->
            Column(Modifier.fillMaxWidth().clip(Panel).background(Color.White)
                .clickable { expanded = if (index == expanded) null else index }
                .padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text((index + 1).toString().padStart(2, '0'), color = Green, fontWeight = FontWeight.Bold)
                    Text(game.name, Modifier.weight(1f).padding(horizontal = 10.dp),
                        color = Ink, fontWeight = FontWeight.SemiBold)
                    Text(duration(game.total), fontSize = 14.sp, color = Green)
                }
                val ratio = game.total.toFloat() / profile.games.first().total.coerceAtLeast(1)
                Box(Modifier.fillMaxWidth().height(5.dp).background(Light, CircleShape)) {
                    Box(Modifier.fillMaxWidth(ratio.coerceIn(0f, 1f)).fillMaxHeight().background(Green, CircleShape))
                }
                if (expanded == index) {
                    game.platforms.forEach { (source, time) ->
                        Row { Label(source, Modifier.weight(1f)); Label(duration(time)) }
                    }
                    Label(when (game.lastDate) {
                        "", "历史存量", "存量" -> "存量"
                        else -> "上次游玩  ${game.lastDate}"
                    })
                }
            }
        }
    }
}
