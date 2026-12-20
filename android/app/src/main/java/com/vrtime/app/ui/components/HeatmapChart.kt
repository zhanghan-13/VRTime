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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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

private data class HeatmapWeekColumn(
    val index: Int,
    val monthLabel: String,
    val dates: List<LocalDate?>
)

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
fun ContributionHeatmapCard(
    calendar: PlayCalendar,
    onSelectDate: (String) -> Unit,
    onSelectGame: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val cellHeight = 20.dp
    val cellGap = 4.dp

    val today = calendar.today
    val startDate = today.minusDays(PlayCalendar.DAYS - 1L)
    val columns = remember(startDate, today) {
        val result = mutableListOf<HeatmapWeekColumn>()
        // Sunday = 0 .. Saturday = 6
        val padStart = startDate.dayOfWeek.value % 7
        var cursor = startDate.minusDays(padStart.toLong())
        var lastMonth = -1
        var colIndex = 0
        while (!cursor.isAfter(today)) {
            val weekDates = (0 until 7).map {
                val d = cursor
                cursor = cursor.plusDays(1)
                if (d.isBefore(startDate) || d.isAfter(today)) null else d
            }
            val firstOfMonth = weekDates.firstOrNull { it != null && it.dayOfMonth == 1 }
            val firstValid = weekDates.firstOrNull { it != null }
            val monthCandidate = firstOfMonth ?: firstValid?.takeIf {
                colIndex == 0 && it.month == cursor.plusDays(6).month
            }
            val monthText = if (monthCandidate != null && monthCandidate.monthValue != lastMonth) {
                lastMonth = monthCandidate.monthValue
                "${monthCandidate.monthValue}月"
            } else {
                ""
            }
            result += HeatmapWeekColumn(colIndex, monthText, weekDates)
            colIndex++
        }
        result
    }

    val scrollState = rememberScrollState()
    // Keep hit targets usable on narrow screens and spread weeks across wider headset panels.
    val viewport = scrollState.viewportSize
    val density = LocalDensity.current
    val pitchPx = with(density) {
        maxOf(26.dp.roundToPx(), (viewport + cellGap.roundToPx()) / columns.size)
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
                val compact = maxWidth < 550.dp
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "VR 活跃热力图（近 ${PlayCalendar.DAYS / 7} 周）",
                                fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = VRColors.TextPrimary
                            )
                            Text(
                                "活跃 ${calendar.dailyMs.size} 天 · ${formatDuration(calendar.dailyMs.values.sum())}",
                                fontSize = 12.sp, color = VRColors.Emerald
                            )
                        }
                        if (!compact) GamePicker(calendar, onSelectGame, Modifier.widthIn(max = 228.dp))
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
                    if (compact) GamePicker(calendar, onSelectGame, Modifier.fillMaxWidth())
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
                                        Box(
                                            modifier = Modifier
                                                .size(cellWidth, cellHeight)
                                                .clip(RoundedCornerShape(3.dp))
                                                .background(heatColorForMs(totalMs))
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
                                                    contentDescription = "$iso · ${formatDuration(totalMs)}"
                                                    selected = isSelected
                                                }
                                                .clickable { onSelectDate(iso) }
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
