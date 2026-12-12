package com.vrtime.app.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import com.vrtime.app.sync.ShareCardData

private val sky = 0xFF102D31.toInt()

private fun cardDuration(ms: Long): String {
    if (ms in 1..59_999L) return "< 1 分钟"
    val minutes = (ms + 30_000) / 60_000
    return when {
        minutes < 60 -> "$minutes 分钟"
        minutes % 60 == 0L -> "${minutes / 60} 小时"
        else -> "${minutes / 60} 小时 ${minutes % 60} 分钟"
    }
}

// Match the moonlit landscape of the Web profile without downloading assets or fonts.
private fun Canvas.drawLandscape() {
    drawColor(sky)
    save()
    translate(181f, 0f)
    scale(1.45f, 1.45f)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.shader = RadialGradient(
        438f, 119f, 360f, intArrayOf(0xFF40B798.toInt(), 0xFF1D6263.toInt(), sky),
        floatArrayOf(0f, .48f, 1f), Shader.TileMode.CLAMP
    )
    drawRect(0f, 0f, 620f, 300f, paint)
    paint.shader = null
    for (i in 1..69) {
        val x = (i * 241 % 616).toFloat()
        val y = (i * i * 47 % 138).toFloat()
        paint.color = if (i % 2 == 1) 0xA8B6F8D4.toInt() else 0x70FFFFFF
        drawCircle(x, y, .9f, paint)
        if (i % 11 == 0) {
            drawRect(x - 3, y, x + 4, y + 1, paint)
            drawRect(x, y - 3, x + 1, y + 4, paint)
        }
    }
    paint.color = 0xFFC2FBD9.toInt()
    drawCircle(444f, 117f, 62f, paint)
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 1f
    paint.color = 0x33ADFFE0
    for (radius in listOf(78f, 104f, 137f)) drawCircle(444f, 117f, radius, paint)
    paint.style = Paint.Style.FILL

    fun ridge(color: Int, vararg xy: Int) {
        paint.color = color
        drawPath(Path().apply {
            moveTo(xy[0].toFloat(), xy[1].toFloat())
            for (i in 2 until xy.size step 2) lineTo(xy[i].toFloat(), xy[i + 1].toFloat())
            lineTo(620f, 300f)
            lineTo(0f, 300f)
            close()
        }, paint)
    }
    ridge(0xFF4AAB94.toInt(), 0,170, 185,119, 230,141, 279,99, 298,119, 327,111, 351,138,
        385,121, 413,141, 462,103, 506,137, 546,100, 620,162)
    ridge(0xFF226E66.toInt(), 0,95, 132,120, 204,155, 262,131, 298,152, 346,158, 383,184,
        403,178, 457,145, 476,151, 542,109, 554,118, 620,84)
    ridge(0xFF17494B.toInt(), 0,146, 132,98, 254,148, 287,178, 309,173, 360,197, 427,200,
        481,178, 530,166, 575,134, 620,121)
    paint.color = 0xFF388678.toInt()
    drawRect(250f, 200f, 620f, 300f, paint)
    repeat(46) { i ->
        paint.color = if (i % 3 == 0) 0x80154347.toInt() else 0x80A8EFBB.toInt()
        val x = 381f + (i * 47 % 94)
        val y = 202f + i * 2
        drawRect(x, y, x + 6 + (i * 13 % 38), y + 1.6f, paint)
    }
    ridge(sky, 0,115, 189,136, 243,181, 297,202, 378,223, 287,232, 438,253, 538,300, 620,300)
    ridge(sky, 0,300, 326,300, 474,261, 415,242, 547,216, 501,206, 553,187, 620,168)
    fun pine(x: Float, y: Float, h: Float) {
        repeat(4) { i ->
            val top = y - h + i * h * .19f
            val width = h * (.09f + i * .031f)
            drawPath(Path().apply {
                moveTo(x, top)
                lineTo(x - width, top + h * .44f)
                lineTo(x + width, top + h * .44f)
                close()
            }, paint)
        }
    }
    pine(259f, 198f, 69f)
    pine(285f, 207f, 42f)
    pine(314f, 216f, 31f)
    pine(551f, 212f, 60f)
    pine(571f, 201f, 91f)
    pine(606f, 202f, 73f)
    pine(530f, 209f, 32f)
    paint.shader = LinearGradient(0f, 0f, 335f, 0f, sky, 0x00102D31, Shader.TileMode.CLAMP)
    drawRect(0f, 0f, 335f, 300f, paint)
    restore()
}

/** Render the preview and exported PNG from the same pixels, independent of headset screen density. */
internal fun renderShareCard(profile: ShareCardData, name: String): Bitmap {
    val image = Bitmap.createBitmap(1080, 1350, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(image)
    val green = 0xFF82F1BB.toInt()
    val gray = 0xFFAFCFC9.toInt()
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val text = TextPaint(Paint.ANTI_ALIAS_FLAG)

    fun label(
        title: String, x: Float, y: Float, size: Float, color: Int = Color.WHITE,
        bold: Boolean = false, right: Boolean = false, width: Float = 952f
    ) {
        text.color = color
        text.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        text.textAlign = if (right) Paint.Align.RIGHT else Paint.Align.LEFT
        text.textSize = size
        val clipped = TextUtils.ellipsize(title, text, width, TextUtils.TruncateAt.END)
        canvas.drawText(clipped.toString(), x, y, text)
    }

    canvas.drawLandscape()

    // VRTime headset mark.
    paint.color = green
    canvas.drawRoundRect(64f, 75f, 146f, 124f, 14f, 14f, paint)
    paint.color = sky
    canvas.drawCircle(87f, 97f, 5f, paint)
    canvas.drawCircle(123f, 97f, 5f, paint)
    canvas.drawPath(Path().apply {
        moveTo(92f, 126f)
        quadTo(105f, 95f, 118f, 126f)
        close()
    }, paint)
    label("VRTime", 166f, 118f, 51f, bold = true)
    label(name, 64f, 220f, 51f, bold = true, width = 525f)
    label("累计 VR 时长", 64f, 296f, 34f, gray)
    val minutes = (profile.totalMs + 30_000L) / 60_000L
    val total = when {
        minutes >= 60 -> (minutes / 60L).toString()
        profile.totalMs in 1..59_999L -> "<1"
        else -> minutes.toString()
    }
    text.typeface = Typeface.DEFAULT_BOLD
    text.textSize = 138f
    label(total, 56f, 433f, 138f * minOf(1f, 382f / text.measureText(total)), green, bold = true)
    var x = 67f + text.measureText(total)
    label(if (minutes >= 60) "小时" else "分钟", x, 427f, 39f)
    if (minutes >= 60 && minutes % 60 > 0) {
        val remainder = (minutes % 60).toString()
        x += 108f
        label(remainder, x, 432f, 74f, green, bold = true)
        label("分钟", x + text.measureText(remainder) + 12f, 427f, 34f)
    }

    val activeDays = profile.days.values.count { it > 0 }
    label("近 26 周 · 活跃 $activeDays 天", 64f, 524f, 34f, gray)
    label("近 7 天  ${cardDuration(profile.last7DaysMs)}", 1016f, 524f, 34f, gray, right = true)
    val start = profile.today.minusDays(181)
    repeat(182) { i ->
        val ms = profile.days[start.plusDays(i.toLong())] ?: 0L
        paint.color = when {
            ms <= 0 -> 0xFF214146.toInt()
            ms < 30 * 60_000L -> 0xFF285E59.toInt()
            ms < 60 * 60_000L -> 0xFF2A9276.toInt()
            ms < 120 * 60_000L -> 0xFF38C691.toInt()
            else -> green
        }
        val x = 64f + (i / 7) * 36.8f
        val y = 560f + (i % 7) * 36.8f
        canvas.drawRoundRect(x, y, x + 31f, y + 31f, 6f, 6f, paint)
    }

    paint.color = 0xFF36595B.toInt()
    canvas.drawRect(64f, 866f, 1016f, 868f, paint)
    label("最常玩", 64f, 946f, 36f, gray)
    if (profile.topApps.isEmpty()) label("还没有云端记录", 64f, 1050f, 38f, gray)
    profile.topApps.forEachIndexed { i, game ->
        val y = 1038f + i * 87f
        label("0${i + 1}", 64f, y, 32f, green, bold = true)
        val duration = cardDuration(game.totalMs)
        label(duration, 674f, y, 29f, gray, right = true, width = 266f)
        label(game.name, 136f, y, 38f, bold = true, width = 510f - minOf(266f, text.measureText(duration)))
    }
    label("统计至 ${profile.today}", 64f, 1290f, 29f, gray)

    val qr = profile.qr
    paint.color = if (qr == null) 0xFF214146.toInt() else Color.WHITE
    canvas.drawRoundRect(711f, 904f, 1016f, 1209f, 22f, 22f, paint)
    if (qr == null) {
        label("仅自己可见", 778f, 1048f, 34f, green)
        label("开启后生成二维码", 749f, 1105f, 28f, gray)
    } else {
        // Keep the encoder's quiet zone and hard module boundaries.
        paint.isFilterBitmap = false
        canvas.drawBitmap(qr, null, Rect(721, 914, 1006, 1199), paint)
        label("扫码看玩家主页", 752f, 1261f, 32f, green)
    }
    return image
}
