package com.energy.ledger.data

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.energy.ledger.ui.dialInk
import com.energy.ledger.ui.drawEnergyCell
import androidx.core.graphics.drawable.toBitmap
import com.energy.ledger.R
import com.energy.ledger.ui.CompanionAvatar
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class MoodWidget : LedgerWidget()
class ConsoleWidget : LedgerWidget()

open class LedgerWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        val app = context.applicationContext
        collectionScope.launch {
            try {
                val ledger = Ledger(LedgerDatabase.open(app))
                val p = ReminderStore(app).values.first()
                WidgetRenderer.update(app, ledger, ledger.todayState(), p, javaClassOfProvider())
            } finally { pending?.finish() }
        }
    }

    private fun javaClassOfProvider() = javaClass

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        onUpdate(context, manager, intArrayOf(id))
}

internal object WidgetRenderer {
    private val providers = listOf(MoodWidget::class.java, ConsoleWidget::class.java)
    fun broadcast(app: Context) {
        val manager = AppWidgetManager.getInstance(app) ?: return
        providers.forEach { provider ->
            val component = ComponentName(app, provider)
            val ids = manager.getAppWidgetIds(component)
            if (ids.isNotEmpty()) app.sendBroadcast(Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                .setComponent(component).putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids))
        }
    }

    suspend fun update(app: Context, ledger: Ledger, day: DailyState, prefs: ReminderPrefs,
                       only: Class<*>? = null) {
        val manager = AppWidgetManager.getInstance(app) ?: return
        val installed = providers.filter { only == null || it == only }.associateWith {
            manager.getAppWidgetIds(ComponentName(app, it))
        }.filterValues { it.isNotEmpty() }
        if (installed.isEmpty()) return
        val person = ledger.dao.companionProfile() ?: CompanionProfile()
        val data = captureEnergy(day, ledger.dao.logsForDay(day.logicalDate), ledger.dao.profile()?.dayCutoffMinutes ?: 240)
        CompanionAvatar.load(app)
        val avatar = CompanionAvatar.image.value?.asAndroidBitmap()
            ?: requireNotNull(app.getDrawable(R.drawable.mascot_gemini_fallback)).toBitmap(160, 160)
        val rest = ledger.db.journal().rest()
        for ((provider, ids) in installed) {
            val views = views(app, provider == ConsoleWidget::class.java, data, person, avatar, prefs, rest)
            runCatching { manager.updateAppWidget(ids, views) }
        }
    }

    fun views(app: Context, wide: Boolean, data: EnergySnapshot, person: CompanionProfile,
              avatar: Bitmap, prefs: ReminderPrefs, rest: RestSession? = null): RemoteViews {
        val views = RemoteViews(app.packageName, if (wide) R.layout.widget_console else R.layout.widget_mood)
        val line = person.voice(prefs, data.end / data.max, Scene.CAPSULE)
        fun bind(id: Int, intent: Intent, code: Int) = views.setOnClickPendingIntent(id,
            PendingIntent.getActivity(app, code, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        bind(R.id.widget_root, app.mainIntent(), 410)
        if (wide) {
            bind(R.id.widget_quick, app.quickIntent("quick"), 411)
            bind(R.id.widget_sentence, app.quickIntent("sentence"), 412)
            bind(R.id.widget_rest, app.quickIntent("rest"), 413)
            bind(R.id.widget_countdown, app.quickIntent("rest"), 413)
            val remaining = (rest?.endsAt ?: 0L) - System.currentTimeMillis()
            val counting = remaining > 0
            views.setViewVisibility(R.id.widget_rest,if (counting) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.widget_countdown,if (counting) View.VISIBLE else View.GONE)
            // RemoteViews ticks on the launcher clock. Updating once per second from a worker is unnecessary.
            views.setChronometerCountDown(R.id.widget_countdown,true)
            views.setChronometer(R.id.widget_countdown,SystemClock.elapsedRealtime()+remaining.coerceAtLeast(0),
                "回血  %s",counting)
        }
        views.setImageViewBitmap(R.id.widget_art, draw(wide, data, person.name, line, avatar))
        views.setContentDescription(R.id.widget_art,
            "${person.name}，精力 ${data.end.roundToInt()} / ${data.max.roundToInt()}，$line")
        return views
    }

    internal fun draw(wide: Boolean, d: EnergySnapshot, name: String, line: String, avatar: Bitmap): Bitmap {
        val w = if (wide) 166f else 136f
        val bitmap = Bitmap.createBitmap(w.toInt() * 3, 132 * 3, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(3f, 3f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val pink = 0xFFFB7299.toInt()
        val blue = 0xFF00AEEC.toInt()
        val ink = 0xFF272B3A.toInt()
        fun label(value: String, x: Float, y: Float, size: Float, color: Int, width: Float, bold: Boolean = false) {
            paint.reset()
            paint.isAntiAlias = true
            paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            paint.textSize = size
            paint.color = color
            var text = value.replace("\n", " ")
            if (paint.measureText(text) > width) {
                val end = paint.breakText(text, true, width - paint.measureText("…"), null)
                text = text.take(end).trimEnd { it.isHighSurrogate() } + "…"
            }
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText(text, x, y, paint)
        }
        fun face(x: Float, y: Float, r: Float) {
            canvas.save()
            canvas.clipPath(Path().apply { addCircle(x, y, r, Path.Direction.CW) })
            val src = minOf(avatar.width, avatar.height)
            val left = (avatar.width - src) / 2
            val top = (avatar.height - src) / 2
            canvas.drawBitmap(avatar, Rect(left, top, left + src, top + src), RectF(x-r, y-r, x+r, y+r), paint)
            canvas.restore()
        }
        if (wide) {
            face(21f, 16f, 12f)
            label(name, 82f, 20f, 12f, 0xFF43647C.toInt(), 88f, true)
            label("${d.end.roundToInt()} / ${d.max.roundToInt()}", w/2, 56f, 25f, ink, w-8, true)
            val end = maxOf(60, d.curve.last().minute)
            val path = Path()
            d.curve.forEachIndexed { i, pt ->
                val x = 10f + (w-20) * pt.minute / end
                val y = 96f - (pt.energy / d.max * 30).toFloat()
                if (i == 0) path.moveTo(x,y) else path.lineTo(x,y)
            }
            if (d.curve.last().minute < end) path.lineTo(w-10, 96f - (d.end/d.max*30).toFloat())
            paint.style = Paint.Style.STROKE
            paint.strokeJoin = Paint.Join.ROUND
            paint.strokeWidth = 3f
            paint.strokeCap = Paint.Cap.ROUND
            paint.shader = LinearGradient(10f,0f,w-10,0f,pink,blue,Shader.TileMode.CLAMP)
            canvas.drawPath(path, paint)
        } else {
            val ratio = (d.end / d.max).toFloat().coerceIn(0f, 1f)
            canvas.save()
            canvas.translate(w / 2 - 38f, 0f)
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr,
                androidx.compose.ui.graphics.Canvas(canvas), Size(76f, 76f)) {
                drawEnergyCell(ratio, .3f, dialInk(ratio))
            }
            canvas.restore()
            face(w/2, 38f, 21.5f)
            label("${(100*d.end/d.max).roundToInt()}%",w/2,97f,24f,ink,w,true)
        }
        paint.reset()
        paint.isAntiAlias = true
        paint.color = 0xE5E1F5FF.toInt()
        canvas.drawRoundRect(4f,104f,w-4,129f,12f,12f,paint)
        label(line, w/2, 121f, 11f, 0xFF156C92.toInt(), w-18,true)
        return bitmap
    }
}
