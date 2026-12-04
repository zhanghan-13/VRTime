package com.vrtime.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vrtime.app.model.HeatmapDay
import com.vrtime.app.ui.theme.VRColors
import java.time.LocalDate

private fun heatColorForMs(durationMs: Long): Color {
    val minutes = durationMs / 60_000L
    return when {
        minutes <= 0L -> VRColors.Heat0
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
fun ContributionHeatmapCard(
    heatmap: Map<String, HeatmapDay>,
    selectedDate: String,
    onSelectDate: (String) -> Unit,
    today: LocalDate = LocalDate.now(),
    windowDays: Int = 182,
    modifier: Modifier = Modifier
) {
    val cellSize = 16.dp
    val cellGap = 4.dp
    val colPitch = cellSize + cellGap

    val startDate = remember(today, windowDays) { today.minusDays((windowDays - 1).toLong()) }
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
            val monthCandidate = firstOfMonth ?: if (colIndex == 0) firstValid else null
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
    LaunchedEffect(columns.size) {
        scrollState.scrollTo(scrollState.maxValue)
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
            // Header row + 5-step intensity legend
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "VR 活跃热力图（近 26 周）",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = VRColors.TextPrimary
                    )
                    Text(
                        text = "点击任意格子查看当天明细",
                        fontSize = 12.sp,
                        color = VRColors.TextSecondary
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("少", fontSize = 11.sp, color = VRColors.TextSecondary)
                    listOf(
                        VRColors.Heat0,
                        VRColors.Heat1,
                        VRColors.Heat2,
                        VRColors.Heat3,
                        VRColors.Heat4
                    ).forEach { color ->
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(color)
                        )
                    }
                    Text("多", fontSize = 11.sp, color = VRColors.TextSecondary)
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
                                .height(cellSize),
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
                    modifier = Modifier.horizontalScroll(scrollState),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    // Positioned month header strip so two-digit months (10月/11月/12月) never clip
                    val totalGridWidth = colPitch * columns.size + 16.dp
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
                                        Spacer(modifier = Modifier.size(cellSize))
                                    } else {
                                        val iso = date.toString()
                                        val totalMs = heatmap[iso]?.totalMs ?: 0L
                                        val isSelected = iso == selectedDate
                                        Box(
                                            modifier = Modifier
                                                .size(cellSize)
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
