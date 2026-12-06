package com.vrtime.app.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

object VRIcons {
    val Headset: ImageVector by lazy {
        ImageVector.Builder(
            name = "Headset",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(5f, 7f)
                lineTo(19f, 7f)
                arcToRelative(3f, 3f, 0f, false, true, 3f, 3f)
                lineTo(22f, 14f)
                arcToRelative(3f, 3f, 0f, false, true, -3f, 3f)
                lineTo(14.6f, 17f)
                lineTo(13.2f, 14.4f)
                arcToRelative(1.3f, 1.3f, 0f, false, false, -2.4f, 0f)
                lineTo(9.4f, 17f)
                lineTo(5f, 17f)
                arcToRelative(3f, 3f, 0f, false, true, -3f, -3f)
                lineTo(2f, 10f)
                arcToRelative(3f, 3f, 0f, false, true, 3f, -3f)
                close()
            }
            path(fill = SolidColor(Color.White)) {
                moveTo(8f, 12f)
                moveToRelative(-1.3f, 0f)
                arcToRelative(1.3f, 1.3f, 0f, true, true, 2.6f, 0f)
                arcToRelative(1.3f, 1.3f, 0f, true, true, -2.6f, 0f)
            }
            path(fill = SolidColor(Color.White)) {
                moveTo(16f, 12f)
                moveToRelative(-1.3f, 0f)
                arcToRelative(1.3f, 1.3f, 0f, true, true, 2.6f, 0f)
                arcToRelative(1.3f, 1.3f, 0f, true, true, -2.6f, 0f)
            }
        }.build()
    }

    val OverviewGrid: ImageVector by lazy {
        ImageVector.Builder(
            name = "OverviewGrid",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            val rects = listOf(3f to 3f, 14f to 3f, 3f to 14f, 14f to 14f)
            for ((x, y) in rects) {
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.9f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round
                ) {
                    moveTo(x + 1.5f, y)
                    lineTo(x + 5.5f, y)
                    arcToRelative(1.5f, 1.5f, 0f, false, true, 1.5f, 1.5f)
                    lineTo(x + 7f, y + 5.5f)
                    arcToRelative(1.5f, 1.5f, 0f, false, true, -1.5f, 1.5f)
                    lineTo(x + 1.5f, y + 7f)
                    arcToRelative(1.5f, 1.5f, 0f, false, true, -1.5f, -1.5f)
                    lineTo(x, y + 1.5f)
                    arcToRelative(1.5f, 1.5f, 0f, false, true, 1.5f, -1.5f)
                    close()
                }
            }
        }.build()
    }

    val AppsList: ImageVector by lazy {
        ImageVector.Builder(
            name = "AppsList",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round
            ) {
                moveTo(4f, 6f)
                lineTo(20f, 6f)
                moveTo(4f, 12f)
                lineTo(20f, 12f)
                moveTo(4f, 18f)
                lineTo(14f, 18f)
            }
        }.build()
    }

    val CloudSync: ImageVector by lazy {
        ImageVector.Builder(
            name = "CloudSync",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(21f, 12f)
                arcToRelative(9f, 9f, 0f, false, true, -15.4f, 6.4f)
                lineTo(3f, 16f)
                moveTo(3f, 12f)
                arcToRelative(9f, 9f, 0f, false, true, 15.4f, -6.4f)
                lineTo(21f, 8f)
                moveTo(21f, 3f)
                lineTo(21f, 8f)
                lineTo(16f, 8f)
                moveTo(3f, 21f)
                lineTo(3f, 16f)
                lineTo(8f, 16f)
            }
        }.build()
    }

    val InfoCircle: ImageVector by lazy {
        ImageVector.Builder(
            name = "InfoCircle",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 2.5f)
                arcToRelative(9.5f, 9.5f, 0f, true, true, 0f, 19f)
                arcToRelative(9.5f, 9.5f, 0f, true, true, 0f, -19f)
                close()
                moveTo(12f, 16f)
                lineTo(12f, 11.5f)
            }
            path(fill = SolidColor(Color.White)) {
                moveTo(12f, 8.2f)
                moveToRelative(-1.1f, 0f)
                arcToRelative(1.1f, 1.1f, 0f, true, true, 2.2f, 0f)
                arcToRelative(1.1f, 1.1f, 0f, true, true, -2.2f, 0f)
            }
        }.build()
    }

    val ExternalLink: ImageVector by lazy {
        ImageVector.Builder(
            name = "ExternalLink",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(15f, 3f)
                lineTo(21f, 3f)
                lineTo(21f, 9f)
                moveTo(10f, 14f)
                lineTo(21f, 3f)
                moveTo(18f, 13f)
                lineTo(18f, 19f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, 2f)
                lineTo(5f, 21f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, -2f)
                lineTo(3f, 8f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, -2f)
                lineTo(11f, 6f)
            }
        }.build()
    }

    val ChevronDown: ImageVector by lazy {
        ImageVector.Builder(
            name = "ChevronDown",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(6f, 9f)
                lineTo(12f, 15f)
                lineTo(18f, 9f)
            }
        }.build()
    }
}
