package com.vrtime.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object VRColors {
    val Background = Color(0xFF0B0E14)
    val Rail = Color(0xFF0F141D)
    val Surface = Color(0xFF141A24)
    val SurfaceAlt = Color(0xFF10151F)
    val SurfaceElevated = Color(0xFF1A2232)
    val Border = Color(0xFF222B3B)
    val BorderSubtle = Color(0xFF1B2332)

    val TextPrimary = Color(0xFFEDF2F7)
    val TextSecondary = Color(0xFF8E9BB0)
    val TextMuted = Color(0xFF64748B)

    val Emerald = Color(0xFF39D353)
    val EmeraldAction = Color(0xFF238636)
    val EmeraldDimBg = Color(0xFF16291D)
    val EmeraldDimBorder = Color(0xFF23452E)

    val Heat0 = Color(0xFF1A212E)
    val Heat1 = Color(0xFF0E4429)
    val Heat2 = Color(0xFF006D32)
    val Heat3 = Color(0xFF26A641)
    val Heat4 = Color(0xFF39D353)

    val QuestBlue = Color(0xFF60A5FA)
    val QuestBg = Color(0xFF162236)

    val PicoAmber = Color(0xFFFBBF24)
    val PicoBg = Color(0xFF2B2111)

    val StreamPurple = Color(0xFFD8B4FE)
    val StreamBar = Color(0xFFA855F7)
    val StreamBg = Color(0xFF241935)
    val StreamBorder = Color(0xFF3E275E)

    val ErrorRed = Color(0xFFF87171)
    val WarningAmber = Color(0xFFFBBF24)
}

private val VRPulseDarkScheme = darkColorScheme(
    primary = VRColors.Emerald,
    onPrimary = Color(0xFF07150B),
    secondary = VRColors.StreamBar,
    onSecondary = Color.White,
    background = VRColors.Background,
    onBackground = VRColors.TextPrimary,
    surface = VRColors.Surface,
    onSurface = VRColors.TextPrimary,
    surfaceVariant = VRColors.SurfaceAlt,
    onSurfaceVariant = VRColors.TextSecondary,
    outline = VRColors.Border,
    error = VRColors.ErrorRed
)

private val VRPulseTypography = Typography(
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp
    )
)

@Composable
fun VRPulseTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = VRPulseDarkScheme,
        typography = VRPulseTypography,
        content = content
    )
}
