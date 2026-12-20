package com.vrtime.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vrtime.app.model.PlayCalendar
import com.vrtime.app.ui.theme.VRColors
import java.time.LocalDate

private fun heatColorForMs(durationMs: Long): Color {
    val minutes = durationMs / 60_000L
    return when {
        durationMs <= 0L -> VRColors.Heat0
        minutes < 30L -> VRColors.Heat1
        minutes < 60L -> VRColors.Heat2
        minutes < 120L -> VRColors.Heat3
        else -> VRColors.Heat4
    }
}

internal data class HeatmapWeekColumn(
    val index: Int,
    val monthLabel: String,
    val dates: List<LocalDate?>
)

internal fun calendarWeeks(year: Int): List<HeatmapWeekColumn> {
    val start = LocalDate.of(year, 1, 1)
    val end = LocalDate.of(year, 12, 31)
    val firstSunday = start.minusDays(start.dayOfWeek.value % 7L)
    val weeks = ((end.toEpochDay() - firstSunday.toEpochDay()) / 7 + 1).toInt()
    return List(weeks) { index ->
        val sunday = firstSunday.plusWeeks(index.toLong())
        val dates = List(7) { sunday.plusDays(it.toLong()).takeIf { day -> day.year == year } }
        val month = dates.firstOrNull { it?.dayOfMonth == 1 }
        HeatmapWeekColumn(index, if (month == null) "" else "${month.monthValue}月", dates)
    }
}

@Composable
private fun GamePicker(
    calendar: PlayCalendar,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    if (calendar.games.isEmpty()) return
    var expanded by remember(calendar.games) { mutableStateOf(false) }
    val selectedName = calendar.games[calendar.gameId] ?: "全部游戏"
    Box {
        Surface(
            onClick = { expanded = true },
            modifier = modifier,
            color = VRColors.SurfaceAlt,
            shape = RoundedCornerShape(9.dp),
            border = BorderStroke(1.dp, if (calendar.gameId == null) VRColors.Border else VRColors.EmeraldAction)
        ) {
            Row(
                modifier = Modifier.heightIn(min = 44.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    selectedName, modifier = Modifier.weight(1f), fontSize = 13.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, color = VRColors.TextPrimary
                )
                Icon(VRIcons.ChevronDown, "选择游戏", Modifier.size(16.dp), tint = VRColors.TextSecondary)
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.width(268.dp).heightIn(max = 308.dp),
            containerColor = VRColors.SurfaceElevated
        ) {
            @Composable
            fun item(id: String?, name: String) {
                val active = id == calendar.gameId
                DropdownMenuItem(
                    text = { Text(name, color = if (active) VRColors.Emerald else VRColors.TextPrimary) },
                    modifier = Modifier.semantics { selected = active },
                    onClick = {
                        expanded = false
                        onSelect(id)
                    }
                )
            }
            item(null, "全部游戏")
            calendar.games.forEach { (id, name) -> item(id, name) }
        }
    }
}

@Composable
private fun YearPicker(calendar: PlayCalendar, onSelect: (Int) -> Unit) {
    val years = calendar.years
    if (years.size < 2) return
    val index = years.indexOf(calendar.year)
    var expanded by remember(years) { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(9.dp), color = VRColors.SurfaceAlt,
        border = BorderStroke(1.dp, VRColors.Border)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(enabled = index < years.lastIndex, onClick = { onSelect(years[index + 1]) }) {
                Icon(VRIcons.ChevronDown, "上一年", Modifier.size(20.dp).rotate(90f))
            }
            Box {
                Row(
                    Modifier.heightIn(min = 48.dp).clickable { expanded = true }.padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text("${calendar.year} 年", fontSize = 13.sp, color = VRColors.TextPrimary)
                    Icon(VRIcons.ChevronDown, "选择年份", Modifier.size(16.dp), tint = VRColors.TextSecondary)
                }
                DropdownMenu(
                    expanded = expanded, onDismissRequest = { expanded = false },
                    modifier = Modifier.heightIn(max = 308.dp), containerColor = VRColors.SurfaceElevated
                ) {
                    years.forEach { year ->
                        val active = year == calendar.year
                        DropdownMenuItem(
                            text = { Text("$year 年", color = if (active) VRColors.Emerald else VRColors.TextPrimary) },
                            modifier = Modifier.semantics { selected = active },
                            onClick = {
                                expanded = false
                                onSelect(year)
                            }
                        )
                    }
                }
            }
            IconButton(enabled = index > 0, onClick = { onSelect(years[index - 1]) }) {
                Icon(VRIcons.ChevronDown, "下一年", Modifier.size(20.dp).rotate(-90f))
            }
        }
    }
}

@Composable
fun ContributionHeatmapCard(
    calendar: PlayCalendar,
    onSelectDate: (String) -> Unit,
    onSelectGame: (String?) -> Unit,
    onSelectYear: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val cellHeight = 20.dp
    val cellGap = 3.dp

    val today = calendar.today
    val columns = remember(calendar.year) { calendarWeeks(calendar.year) }

    val scrollState = rememberScrollState()
    // Keep hit targets usable on narrow screens and spread weeks across wider headset panels.
    val viewport = scrollState.viewportSize
    val density = LocalDensity.current
    val pitchPx = with(density) {
        val fit = (viewport + cellGap.roundToPx()) / columns.size
        if (fit >= 16.dp.roundToPx()) fit else 24.dp.roundToPx()
    }
    val colPitch = with(density) { pitchPx.toDp() }
    val cellWidth = colPitch - cellGap
    LaunchedEffect(columns, calendar.selectedDate, viewport, pitchPx) {
        val index = columns.indexOfFirst { col -> col.dates.any { it?.toString() == calendar.selectedDate } }
        val left = index * pitchPx
        if (viewport > 0 && (left < scrollState.value || left + pitchPx > scrollState.value + viewport)) {
            scrollState.scrollTo((left - viewport / 2).coerceAtLeast(0))
        }
    }

    val compactLabelStyle = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        platformStyle = PlatformTextStyle(includeFontPadding = false)
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = VRColors.Surface,
        border = BorderStroke(1.dp, VRColors.Border)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val multiYear = calendar.years.size > 1
                val compact = maxWidth < if (multiYear) 740.dp else 550.dp
                val sideBySide = multiYear && maxWidth >= 360.dp
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (multiYear) "VR 活跃热力图" else "${calendar.year} 年 VR 活跃热力图",
                                fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = VRColors.TextPrimary
                            )
                            Text(
                                "活跃 ${calendar.dailyMs.size} 天 · ${formatDuration(calendar.dailyMs.values.sum())}",
                                fontSize = 12.sp, color = VRColors.Emerald
                            )
                        }
                        if (!compact) {
                            GamePicker(calendar, onSelectGame, Modifier.widthIn(max = 228.dp))
                            YearPicker(calendar, onSelectYear)
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("少", fontSize = 11.sp, color = VRColors.TextSecondary)
                            listOf(VRColors.Heat0, VRColors.Heat1, VRColors.Heat2, VRColors.Heat3, VRColors.Heat4).forEach { color ->
                                Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(color))
                            }
                            Text("多", fontSize = 11.sp, color = VRColors.TextSecondary)
                        }
                    }
                    if (compact && sideBySide) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(Modifier.weight(1f)) { GamePicker(calendar, onSelectGame, Modifier.fillMaxWidth()) }
                            YearPicker(calendar, onSelectYear)
                        }
                    } else if (compact) {
                        YearPicker(calendar, onSelectYear)
                        GamePicker(calendar, onSelectGame, Modifier.fillMaxWidth())
                    }
                }
            }

            // Grid with crisp weekday labels on left & scrollable weeks
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier.padding(top = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(cellGap)
                ) {
                    listOf("", "一", "", "三", "", "五", "").forEach { label ->
                        Box(
                            modifier = Modifier
                                .width(16.dp)
                                .height(cellHeight),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (label.isNotEmpty()) {
                                Text(
                                    text = label,
                                    color = VRColors.TextMuted,
                                    style = compactLabelStyle
                                )
                            }
                        }
                    }
                }

                Column(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(scrollState),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    // Positioned month header strip so two-digit months (10月/11月/12月) never clip
                    val totalGridWidth = colPitch * columns.size - cellGap
                    Box(
                        modifier = Modifier
                            .width(totalGridWidth)
                            .height(16.dp)
                    ) {
                        columns.forEach { col ->
                            if (col.monthLabel.isNotEmpty()) {
                                Text(
                                    text = col.monthLabel,
                                    color = VRColors.TextSecondary,
                                    style = compactLabelStyle,
                                    softWrap = false,
                                    maxLines = 1,
                                    modifier = Modifier.offset(x = colPitch * col.index)
                                )
                            }
                        }
                    }

                    // Compose's default 48 dp touch expansion overlaps adjacent dates in a full year.
                    // Let each date include its own share of the gap, never its neighbour's centre.
                    val config = LocalViewConfiguration.current
                    val targets = remember(config, colPitch) {
                        object : ViewConfiguration by config {
                            override val minimumTouchTargetSize = DpSize(colPitch, cellHeight + cellGap)
                        }
                    }
                    CompositionLocalProvider(LocalViewConfiguration provides targets) {
                        Row(horizontalArrangement = Arrangement.spacedBy(cellGap)) {
                            columns.forEach { col ->
                                Column(verticalArrangement = Arrangement.spacedBy(cellGap)) {
                                    col.dates.forEach { date ->
                                        if (date == null) {
                                            Spacer(modifier = Modifier.size(cellWidth, cellHeight))
                                        } else {
                                            val iso = date.toString()
                                            val totalMs = calendar.dailyMs[iso] ?: 0L
                                            val isSelected = iso == calendar.selectedDate
                                            val future = date > today
                                            Box(
                                                modifier = Modifier
                                                    .size(cellWidth, cellHeight)
                                                    .clip(RoundedCornerShape(3.dp))
                                                    .background(if (future) VRColors.Heat0.copy(alpha = .35f) else heatColorForMs(totalMs))
                                                    .then(
                                                        if (isSelected) {
                                                            Modifier.border(
                                                                1.5.dp,
                                                                VRColors.TextPrimary,
                                                                RoundedCornerShape(3.dp)
                                                            )
                                                        } else {
                                                            Modifier
                                                        }
                                                    )
                                                    .semantics {
                                                        contentDescription = if (future) "$iso · 尚未到来" else "$iso · ${formatDuration(totalMs)}"
                                                        selected = isSelected
                                                    }
                                                    .clickable(enabled = !future) { onSelectDate(iso) }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
