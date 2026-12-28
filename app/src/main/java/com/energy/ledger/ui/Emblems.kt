package com.energy.ledger.ui

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.core.graphics.PathParser
import kotlin.math.*

/** All marks use a 24-unit grid so the same outlines work on a phone and on a full-size sharing card. */
internal enum class Mark(commands: String) {
    Bolt("M14 2 4 14 H11 L10 22 20 10 H13 Z"),
    Book("M12 6 Q8 3 2 5 V19 Q8 17 12 20 Q16 17 22 19 V5 Q16 3 12 6 V20 M5 9 L8 9 M16 9 L19 9"),
    Code("M7 6 2 12 7 18 M17 6 22 12 17 18 M14 4 10 20"),
    Pulse("M2 12 H6 L9 4 14 20 17 12 H22"),
    Moon("M20 15 A9 9 0 0 1 9 3 A9.3 9.3 0 1 0 20 15 Z M17 3 V9 M14 6 H20"),
    Steps("M7 3 C4 3 2 8 4 13 H9 C9 9 11 3 7 3 Z M5 16 Q7 20 9 16 Z M17 7 Q21 7 20 16 H15 Q13 7 17 7 Z M15 19 Q17 23 19 19 Z"),
    Cup("M3 9 H17 V14 Q17 19 12 19 H8 Q3 19 3 14 Z M17 10 H19 C23 10 22 15 17 15 M3 22 H18 M7 6 C9 5 6 4 8 2 M12 6 C14 5 11 4 13 2"),
    Heart("M12 21 C8 18 2 14 2 9 C2 3 9 2 12 7 C15 2 22 3 22 9 C22 14 16 18 12 21 Z"),
    Bubble("M8 19 4 22 V17 C0 13 1 4 11 4 C24 4 25 19 12 19 Z M8 11 H8.1 M12 11 H12.1 M16 11 H16.1"),
    Star("M12 2 Q13 11 22 12 Q13 13 12 22 Q11 13 2 12 Q11 11 12 2 Z"),
    Leaf("M5 17 C0 7 12 4 21 3 C20 11 19 21 8 19 M3 22 L15 10"),
    Sun("M17 12 A5 5 0 1 0 7 12 A5 5 0 1 0 17 12 M12 2 V4 M12 20 V22 M2 12 H4 M20 12 H22 M5 5 L6.5 6.5 M17.5 17.5 L19 19 M5 19 L6.5 17.5 M17.5 6.5 L19 5"),
    Trend("M3 19 H21 M3 15 L10 8 14 12 21 4 M15 4 H21 V10"),
    Archive("M4 8 V20 H20 V8 M2 4 H22 V8 H2 Z M9 12 H15"),
    Medal("M18.5 9 A6.5 6.5 0 1 0 5.5 9 A6.5 6.5 0 1 0 18.5 9 M7.5 14 L6 22 12 19 18 22 16.5 14 M12 6 V12 M9 9 H15"),
    Bell("M4 17 H20 Q18 15 18 11 Q18 4 12 4 Q6 4 6 11 Q6 15 4 17 Z M10 20 Q12 23 14 20 M12 2 V4"),
    Clock("M21 12 A9 9 0 1 0 3 12 A9 9 0 1 0 21 12 M12 6 V12 L16 14"),
    Phone("M7 2 H17 Q19 2 19 4 V20 Q19 22 17 22 H7 Q5 22 5 20 V4 Q5 2 7 2 Z M10 18 H14"),
    Focus("M9 3 H3 V9 M15 3 H21 V9 M3 15 V21 H9 M21 15 V21 H15 M16 12 A4 4 0 1 0 8 12 A4 4 0 1 0 16 12"),
    Sliders("M3 7 H8 M14 7 H21 M3 17 H13 M19 17 H21 M14 7 A3 3 0 1 0 8 7 A3 3 0 1 0 14 7 M19 17 A3 3 0 1 0 13 17 A3 3 0 1 0 19 17"),
    Shield("M12 2 Q16 5 21 5 V11 Q21 18 12 22 Q3 18 3 11 V5 Q8 5 12 2 Z M8 12 L11 15 16 9"),
    Plus("M12 4 V20 M4 12 H20"),
    Arrow("M9 5 16 12 9 19"),
    Check("M4 12 10 18 20 6"),
    Share("M5 10 H3 V21 H21 V10 H19 M12 15 V2 M7 7 12 2 17 7"),
    Search("M17 10 A7 7 0 1 0 3 10 A7 7 0 1 0 17 10 M15 15 L21 21"),
    Game("M7 6 H17 Q21 6 22 17 C22 22 17 17 16 15 H8 C7 17 2 22 2 17 Q3 6 7 6 Z M6 11 H10 M8 9 V13 M15 12 H15.1 M18 10 H18.1");

    private val path by lazy { requireNotNull(PathParser.createPathFromPathData(commands)) }
    fun draw(canvas: Canvas, x: Float, y: Float, width: Float, color: Int) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 1.9f
            this.color = color
        }
        canvas.save()
        canvas.translate(x-width/2,y-width/2)
        canvas.scale(width/24,width/24)
        canvas.drawPath(path,paint)
        canvas.restore()
    }
}

internal fun activityMark(code: String, drain: Boolean) = when (code) {
    "study", "read", "math" -> Mark.Book
    "work" -> Mark.Code
    "exercise" -> Mark.Pulse
    "nap", "sleep", "main_sleep" -> Mark.Moon
    "walk", "commute" -> Mark.Steps
    "meal" -> Mark.Cup
    "social" -> Mark.Bubble
    "game" -> Mark.Game
    else -> if (drain) Mark.Bolt else Mark.Leaf
}

@Composable
internal fun Symbol(mark: Mark, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(19.dp)) {
        mark.draw(drawContext.canvas.nativeCanvas,center.x,center.y,size.minDimension,color.toArgb())
    }
}

@Composable
internal fun RoundMark(mark: Mark, color: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(37.dp).background(color.copy(.088f),CircleShape),contentAlignment=Alignment.Center) {
        Symbol(mark,color)
    }
}

private val badgeMarks = listOf(Mark.Sun,Mark.Moon,Mark.Pulse,Mark.Book,Mark.Focus,
    Mark.Cup,Mark.Star,Mark.Leaf,Mark.Trend,Mark.Phone)
private val medalColors = listOf(0xFFE74E79,0xFF6877DE,0xFF0C9AC9,0xFF9656D5,0xFFDC7546,
    0xFF0B9C84,0xFFD95A91,0xFF109884,0xFF387FCE,0xFF575FC4)

/** Engraved, two-layer medallion with an activity-specific centre. Also drawn by the poster renderer. */
internal fun drawMedal(canvas: Canvas, x: Float, y: Float, radius: Float, index: Int, unlocked: Boolean) {
    val accent = if (unlocked) medalColors[index].toInt() else 0xFF9EA9C0.toInt()
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    canvas.save()
    canvas.translate(x,y)
    canvas.scale(radius/50f,radius/50f)
    val edge = Path()
    repeat(96) { n ->
        val angle = n * PI / 48
        val r = 45 + 2.6 * cos(angle * 12)
        val a = (cos(angle)*r).toFloat()
        val b = (sin(angle)*r).toFloat()
        if (n == 0) edge.moveTo(a,b) else edge.lineTo(a,b)
    }
    edge.close()
    paint.color = accent
    canvas.save()
    canvas.translate(0f,2.5f)
    canvas.drawPath(edge,paint)
    canvas.restore()
    paint.shader = LinearGradient(-32f,-46f,28f,45f,intArrayOf(0xFFFFFFFF.toInt(),accent,accent,
        if (unlocked) 0xFFFFDEE6.toInt() else 0xFFE7EFF7.toInt()),null,Shader.TileMode.CLAMP)
    canvas.drawPath(edge,paint)
    paint.shader = null
    paint.color = Color.White.toArgb()
    canvas.drawCircle(0f,0f,36f,paint)
    paint.color = accent
    paint.alpha = 30
    canvas.drawCircle(0f,0f,34f,paint)
    paint.alpha = 145
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 1.35f
    canvas.drawCircle(0f,0f,31.5f,paint)
    badgeMarks[index].draw(canvas,0f,0f,41f,accent)
    canvas.restore()
}
