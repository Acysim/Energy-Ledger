package com.energy.ledger.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.graphics.drawable.toBitmap
import com.energy.ledger.R
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class ShareCard(
    val type: String, val period: String, val heading: String, val quote: String, val author: String,
    val main: String, val subtitle: String, val curve: List<TrendPoint> = emptyList(),
    val stats: List<Pair<String, String>> = emptyList(), val labels: Pair<String,String> = "" to "",
    val badge: Int? = null, val detail: String = "", val caption: String? = null
)

internal fun cardMinutes(n: Int?) = when {
    n == null -> "未记录"
    n < 60 -> "${n}分"
    n % 60 == 0 -> "${n/60}时"
    else -> "${n/60}时${n%60}分"
}

internal fun drainText(value: Double): String {
    val amount = compact(abs(value))
    return if (amount == "0") amount else "−$amount"
}

internal fun dailyCard(archive: DailyArchive): ShareCard {
    val body = archive.body()
    val data = archive.snapshot()
    fun label(m: Int) = "%02d:%02d".format(java.util.Locale.ROOT, m % 1440 / 60, m % 60)
    return ShareCard("day", archive.date, "今日精力诊断书",
        body?.comment ?: archive.narrative()?.headline ?: "今天的收支已整理好。", archive.character()?.name ?: "提醒酱",
        "${data.end.roundToInt()} / ${data.max.roundToInt()}", "今日结余  ·  最低 ${data.low.roundToInt()}  ·  ${data.count} 笔",
        data.curve, listOf("昨晚睡眠" to cardMinutes(data.sleep), "刷机时长" to cardMinutes(data.screenMinutes),
            "刷机扣血" to drainText(data.screenDrain)),
        label(data.cutoff) to label(data.cutoff + (data.curve.lastOrNull()?.minute ?: 0)))
}

internal fun weeklyCard(metrics: Metrics, days: List<DailyState>, logs: List<EnergyLog>, visits: List<ScreenVisit>,
                        author: CompanionProfile, prefs: ReminderPrefs, body: Narrative?): ShareCard {
    val start = LocalDate.parse(metrics.start)
    val active = metrics.days.map { it.date }.toSet()
    val period = days.filter { it.logicalDate in active }.sortedBy { it.logicalDate }
    val screen = logs.filter { it.logicalDate in metrics.start..metrics.end && !it.isDeleted &&
        it.source == "auto_screen_time" }
    // Include short visits even when the duration did not reach the posting threshold.
    val screenMinutes = (0L..6L).sumOf { index ->
        screenSummaries(screen, start.plusDays(index).toString(), visits).sumOf { it.minutes }
    }
    val sleep = period.mapNotNull { it.sleepDurationMin }
    val avg = period.map { it.predictedEndEnergy }.average().takeIf { it.isFinite() }
    val ratio = period.map { it.predictedEndEnergy / it.maxEnergy }.average().takeIf { it.isFinite() } ?: 0.0
    val label = DateTimeFormatter.ofPattern("MM.dd", java.util.Locale.ROOT)
    val end = LocalDate.parse(metrics.end).format(label)
    return ShareCard("week", "${start.format(label)} — $end", "一周精力战报",
        author.voice(prefs, ratio, Scene.WEEKLY) + if (prefs.noRoast) "" else body?.suggestions?.firstOrNull().orEmpty(),
        author.name, avg?.let { "${compact(it)} 点" } ?: "暂无记录",
        "日均结余 · ${active.size} 天有记录 · 共 ${metrics.samples} 笔",
        period.map { TrendPoint((LocalDate.parse(it.logicalDate).toEpochDay()-start.toEpochDay()).toInt()*240,
            it.predictedEndEnergy) },
        listOf("日均睡眠" to cardMinutes(sleep.takeIf { it.isNotEmpty() }?.average()?.roundToInt()),
            "刷机时长" to cardMinutes(screenMinutes),
            "刷机扣血" to drainText(screen.filter { it.deltaEnergy < 0 }.sumOf { -it.deltaEnergy })),
        start.format(label) to end)
}

internal fun recipeCard(person: CompanionProfile, includeMemory: Boolean) =
    ShareCard("recipe", "角色配方  /  ELP1", "提醒酱人设配方", person.personality.ifBlank { person.persona },
        person.name, person.speakingStyle, person.warmMessageRules,
        detail = "复制随图口令，在精力账本里导入 ${person.name.take(15)}。",
        caption = PersonaRecipe.encode(person, includeMemory))

internal fun badgeCard(index: Int, date: LocalDate): ShareCard {
    val badge = survivalBadges[index]
    return ShareCard("badge", date.toString(), "精力生存徽章", badge.quote, "提醒酱",
        badge.name, "$date  ·  已解锁", badge = index, detail = badge.goal)
}

internal fun safeQuote(card: ShareCard, masked: Boolean): String {
    if (!masked) return cleanReportText(card.quote).trim()
    // Only allow locally authored copy in public mode. Regex redaction cannot reliably identify names.
    return when (card.type) {
        "week" -> "这一周的忙碌值得记住，留给自己的时间也一样。"
        "day" -> when {
            card.curve.isEmpty() || card.curve.last().energy < 30 -> "今天就到这里吧，剩下的力气留给自己。"
            card.curve.last().energy < 65 -> "今天的节奏刚刚好，别忘了给休息留个位置。"
            else -> "还有余力，也可以心安理得地收工。"
        }
        "recipe" -> "把喜欢的提醒方式，送给同样努力的你。"
        else -> card.quote
    }
}

internal object CardRenderer {
    private val pink = 0xFFED5482.toInt()
    private val blue = 0xFF0578AB.toInt()
    private val ink = 0xFF192035.toInt()
    private val sub = 0xFF59627A.toInt()
    private val white = 0xEFFFFFFF.toInt()

    fun render(context: Context, card: ShareCard, masked: Boolean, scale: Int = 2): Bitmap {
        val image = Bitmap.createBitmap(720 * scale, 1080 * scale, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        canvas.scale(scale.toFloat(), scale.toFloat())
        val brush = Paint(Paint.ANTI_ALIAS_FLAG)
        brush.shader = LinearGradient(0f, 0f, 720f, 1080f, intArrayOf(0xFFFFD9E7.toInt(),
            0xFFFFFAFD.toInt(),0xFFDDF4FF.toInt()), null, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, 720f, 1080f, brush)
        brush.shader = null
        fun glow(x: Float, y: Float, r: Float, tint: Int) {
            brush.shader = RadialGradient(x,y,r,tint,Color.TRANSPARENT,Shader.TileMode.CLAMP)
            canvas.drawCircle(x,y,r,brush)
            brush.shader = null
        }
        glow(680f, 360f, 300f, 0x563AC3FF)
        glow(34f, 760f, 330f, 0x47FF85AC)
        fun panel(x: Float, y: Float, w: Float, h: Float, bg: Int = white, corner: Float = 32f) {
            brush.color = bg
            canvas.drawRoundRect(x,y,x+w,y+h,corner,corner,brush)
            brush.style = Paint.Style.STROKE
            brush.strokeWidth = 2f
            brush.color = Color.WHITE
            canvas.drawRoundRect(x,y,x+w,y+h,corner,corner,brush)
            brush.style = Paint.Style.FILL
        }
        fun paragraph(value: String, x: Float, y: Float, width: Int, size: Float, color: Int = ink,
                      bold: Boolean = false, lines: Int = 1, center: Boolean = false) {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                textSize = size
                this.color = color
            }
            val text = value.replace(Regex("\\s+"), " ").trim().take(500)
            val layout = StaticLayout.Builder.obtain(text,0,text.length,paint,width)
                .setAlignment(if (center) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
                .setIncludePad(false).setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END)
                .setLineSpacing(3f,1f).build()
            canvas.save()
            canvas.translate(x,y)
            layout.draw(canvas)
            canvas.restore()
        }
        val icon = requireNotNull(context.getDrawable(R.drawable.ic_ledger)).toBitmap(112,112)
        canvas.drawBitmap(icon, null, RectF(50f,48f,100f,98f), brush)
        paragraph("精 力 账 本", 113f, 58f, 230, 24f, ink, true)
        paragraph(card.period, 398f, 61f, 275, 22f, sub, center = true)
        paragraph(card.heading, 52f, 126f, 620, 51f, ink, true)
        panel(46f, 217f, 628f, 218f)
        val who = if (masked) "提醒酱" else card.author.take(18)
        paragraph("${who}  ·  ${if (card.type == "recipe") "角色名片" else "一句话点评"}", 76f, 244f, 560, 21f, blue, true)
        paragraph("“${safeQuote(card, masked)}”", 76f, 287f, 566, 32f, ink, true, 3)
        panel(46f, 459f, 628f, 352f)
        if (card.badge != null) {
            com.energy.ledger.ui.drawMedal(canvas,360f,573f,94f,card.badge,true)
            paragraph(card.main, 76f, 683f, 568, 36f, ink, true, center = true)
            paragraph(card.subtitle, 76f, 742f, 568, 22f, sub, center = true)
        } else if (card.type == "recipe") {
            paragraph("01   说话方式", 80f, 490f, 558, 23f, pink, true)
            paragraph(if (masked) "已隐藏私人设定" else card.main,80f,535f,558,25f,ink,lines=3)
            paragraph("02   触发风格",80f,648f,558,23f,blue,true)
            paragraph(if (masked) "导入前可预览全部字段" else card.subtitle,80f,694f,558,25f,ink,lines=3)
        } else {
            paragraph(card.main, 78f, 483f, 550, 54f, pink, true)
            paragraph(card.subtitle, 79f, 564f, 565, 22f, sub)
            chart(canvas, card.curve, card.type == "week")
            paragraph(card.labels.first, 80f, 756f, 260, 19f, sub)
            paragraph(card.labels.second, 512f, 756f, 146, 19f, sub, center = true)
        }
        if (card.stats.isNotEmpty()) {
            card.stats.take(3).forEachIndexed { i, (title, value) ->
                val x = 46f + i * 214
                panel(x,839f,200f,117f,corner=24f)
                paragraph(title,x+5,858f,190,19f,sub,center=true)
                paragraph(value,x+5,895f,190,if (value.length > 7) 21f else 26f,
                    if (i==2) pink else ink,true,center=true)
            }
        } else {
            panel(46f,839f,628f,117f)
            paragraph(card.detail,70f,865f,580,23f,blue,true,2,true)
        }
        canvas.drawBitmap(icon,null,RectF(52f,999f,91f,1038f),brush)
        paragraph("精力账本 · 纯单机开源",105f,1004f,380,22f,ink,true)
        paragraph(if (card.type == "recipe") "ELP1" else "个人记录 · 非医疗诊断",
            442f,1009f,238,17f,sub,center=true)
        return image
    }

    private fun chart(canvas: Canvas, points: List<TrendPoint>, weekly: Boolean) {
        if (points.isEmpty()) return
        val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE8EDF6.toInt(); strokeWidth = 1.6f }
        for (y in listOf(622f,679f,736f)) canvas.drawLine(84f,y,636f,y,brush)
        // Keep all seven dates on their actual ticks. Missing days have no connecting line or fill.
        val end = if (weekly) 1440 else maxOf(points.last().minute, 1)
        val line = Path()
        val area = Path()
        val coords = points.map { p -> 84f + 552f * p.minute / end to 736f - (1.14*p.energy.coerceIn(0.0,100.0)).toFloat() }
        coords.forEachIndexed { index, (x, y) ->
            if (index == 0 || weekly && points[index].minute - points[index-1].minute > 240) {
                line.moveTo(x, y)
                area.moveTo(x, 736f)
            } else line.lineTo(x, y)
            area.lineTo(x, y)
            if (index == coords.lastIndex || weekly && points[index+1].minute - points[index].minute > 240) {
                area.lineTo(x, 736f)
                area.close()
            }
        }
        brush.shader = LinearGradient(0f,618f,0f,736f,0x44FB7299,0x0A00AEEC,Shader.TileMode.CLAMP)
        canvas.drawPath(area,brush)
        brush.shader = LinearGradient(84f,0f,636f,0f,pink,0xFF00AEEC.toInt(),Shader.TileMode.CLAMP)
        brush.strokeWidth = 5f
        brush.style = Paint.Style.STROKE
        brush.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(line,brush)
        brush.style = Paint.Style.FILL
        coords.filterIndexed { index,_ -> coords.size < 25 || index == 0 || index == coords.lastIndex }
            .forEach { (x,y) -> canvas.drawCircle(x,y,6f,brush) }
    }

}

internal suspend fun writePoster(context: Context, card: ShareCard, mask: Boolean, toAlbum: Boolean): Intent? =
    withContext(Dispatchers.IO) {
        val bitmap = CardRenderer.render(context, card, mask)
        val name = "EnergyLedger_${card.type}_${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS"))}.png"
        fun save(out: java.io.OutputStream) = out.use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        try {
            if (!toAlbum) {
                val directory = File(context.cacheDir, "ledger-cards").apply { mkdirs() }
                directory.listFiles()?.filter { it.isFile && it.lastModified() < System.currentTimeMillis()-86_400_000L }
                    ?.forEach { it.delete() }
                val file = File(directory,name)
                save(file.outputStream())
                val uri = CardProvider.uri(context, file.name)
                return@withContext Intent(Intent.ACTION_SEND).apply {
                    type = "image/png"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    if (!mask && card.caption != null) putExtra(Intent.EXTRA_TEXT, card.caption)
                    clipData = android.content.ClipData.newUri(context.contentResolver, "精力账本", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            if (Build.VERSION.SDK_INT >= 29) {
                val resolver = context.contentResolver
                val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                        put(MediaStore.MediaColumns.MIME_TYPE,"image/png")
                        put(MediaStore.MediaColumns.RELATIVE_PATH,"Pictures/EnergyLedger")
                        put(MediaStore.MediaColumns.IS_PENDING,1)
                    }))
                try {
                    save(requireNotNull(resolver.openOutputStream(uri)))
                    check(resolver.update(uri,ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING,0) },null,null) > 0)
                } catch (e: Exception) {
                    resolver.delete(uri,null,null)
                    throw e
                }
            } else {
                @Suppress("DEPRECATION")
                val directory = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),"EnergyLedger")
                check(directory.isDirectory || directory.mkdirs())
                val file = File(directory,name)
                try { save(file.outputStream()) } catch (e: Exception) { file.delete(); throw e }
                MediaScannerConnection.scanFile(context,arrayOf(file.path), arrayOf("image/png"),null)
            }
            null
        } finally { bitmap.recycle() }
    }
