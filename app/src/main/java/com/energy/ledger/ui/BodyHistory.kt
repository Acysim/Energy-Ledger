package com.energy.ledger.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

internal data class BodyData(val rows: List<HealthSnapshot>, val week: BodyWeek, val prefs: HealthPrefs,
                             val pending: List<HealthReceipt>, val due: Boolean)

@Composable
internal fun rememberBody(vm: LedgerViewModel, today: LocalDate): BodyData {
    val p by vm.healthStore.prefs.collectAsStateWithLifecycle(HealthPrefs())
    val viewed by vm.healthStore.lastViewed.collectAsStateWithLifecycle(Long.MAX_VALUE)
    val dao = vm.ledger.db.health()
    val first = today.minusDays(p.days - 1L)
    val rows by remember(dao, first, today) {
        // Each selected day can compare against its own seven preceding days.
        dao.observe(first.minusDays(7).toString(), today.toString())
    }.collectAsStateWithLifecycle(emptyList())
    val suggestions by remember(dao, today, p.days) {
        dao.suggestions(today.minusDays(p.days - 1L).toString(), today.toString())
    }.collectAsStateWithLifecycle(emptyList())
    return remember(rows, today, p, viewed, suggestions) {
        val visible = rows.observations().takeIf { history -> history.any { it.date >= first.toString() } }.orEmpty()
        val week = bodyWeek(visible, today, p.sleepGoal)
        val pending = suggestions.filter { receipt ->
            !receipt.recordId.startsWith("demo:") && p.connect && p.exercise == ExerciseMode.ASK && Metric.EXERCISE in p.metrics
        }
        BodyData(visible, week, p, pending, showBodyRecap(week.rows, System.currentTimeMillis(), viewed))
    }
}

private fun hours(minutes: Int) = "${number(minutes / 60.0)}h"

@Composable
private fun WeekStats(week: BodyWeek) {
    val stats = listOfNotNull(
        week.meanSleep?.let { "平均睡眠" to hours(it) },
        week.debt?.let { "睡眠欠账" to hours(it) },
        week.meanSteps?.let { "日均步数" to "$it" },
        week.exerciseCount?.let { "运动次数" to "$it 次" }
    )
    if (stats.isNotEmpty()) Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
        .background(Color.White.copy(.74f)).padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        stats.forEachIndexed { index, (label, value) ->
            if (index != 0) Box(Modifier.size(1.dp, 25.dp).background(Border))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(value, color = when (label) {
                    "睡眠欠账" -> CoralInk
                    "平均睡眠" -> BlueInk
                    else -> Ink
                }, fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 22.sp)
                Text(label, color = Sub, fontSize = 11.sp, lineHeight = 16.sp)
            }
        }
    }
    week.state?.let {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Symbol(Mark.Pulse, MintInk, Modifier.size(16.dp))
            Text(it, color = MintInk, fontSize = 12.sp, lineHeight = 18.sp)
        }
    }
}

@Composable
internal fun BodyRecap(vm: LedgerViewModel, body: BodyData, review: Boolean = false) {
    val week = body.week
    val needsDecision = body.pending.any { !it.recordId.startsWith("demo:") }
    val showHistory = if (review) body.rows.any { it.hasData() } else body.due
    if (!needsDecision && !showHistory) return
    var expanded by rememberSaveable { mutableStateOf(!review) }
    val sample = week.rows.any { it.source == DEMO_HEALTH }
    val title = if (review) "健康 × 精力" else "近 7 天身体状态速览"
    val subtitle = when {
        body.pending.isNotEmpty() -> (if (sample) "历史样本 · " else "") + "${body.pending.size} 次运动待确认"
        sample -> "历史样本 · 查看叠加趋势"
        else -> "${week.rows.size} 天有记录 · 查看叠加趋势"
    }
    Column(Modifier.fillMaxWidth().glass(tint = Color(0xFFF1FBFE)).clickable(
        role = Role.Button, onClickLabel = "查看健康与精力趋势", onClick = vm::openBody
    ).padding(horizontal = 13.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            RoundMark(Mark.Pulse, BlueInk)
            Column(Modifier.weight(1f)) {
                Text(title, color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp, lineHeight = 21.sp)
                Text(subtitle, color = BlueInk, fontSize = 12.sp, lineHeight = 17.sp)
            }
            if (review) Symbol(Mark.Arrow, BlueInk, Modifier.size(16.dp))
            else TextButton({ expanded = !expanded }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                Text(if (expanded) "收起" else "展开", color = BlueInk, fontSize = 12.sp)
            }
        }
        if (!review && expanded) WeekStats(week)
    }
}

private enum class Field(val label: String, val unit: String, val scale: Float) {
    SLEEP("睡眠", "h", 9f), STEPS("步数", "步", 10000f), PULSE("静息心率", "次/分", 80f),
    HRV("HRV", "ms", 60f), HEART("心率", "次/分", 100f), SPORT("运动", "分钟", 60f);
    fun read(row: HealthSnapshot?): Float? = when (this) {
        SLEEP -> row?.sleepMin?.div(60f)
        STEPS -> row?.steps?.toFloat()
        PULSE -> row?.restingBpm?.toFloat()
        HRV -> row?.hrvMs?.toFloat()
        HEART -> row?.heartBpm?.toFloat()
        SPORT -> row?.exerciseJson?.let { row.workouts().sumOf { it.minutes }.toFloat() }
    }
}

@Composable
internal fun BodyHistory(vm: LedgerViewModel, today: LocalDate, days: List<DailyState>) {
    val data = rememberBody(vm, today)
    val week = data.week
    if (data.rows.isEmpty() && data.pending.isEmpty()) {
        Panel(glass = true) {
            SectionTitle("健康 × 精力")
            Text("暂时没有健康记录。可从「我的 → 系统健康数据」选择要读取的项目。", color = Sub, fontSize = 14.sp)
        }
        return
    }
    LaunchedEffect(today, data.rows) {
        if (data.rows.isNotEmpty()) vm.healthStore.viewed()
    }
    if (week.rows.isNotEmpty()) Panel(glass = true, compact = true) {
        SectionTitle("近 7 天身体状态", if (week.rows.any { it.source == DEMO_HEALTH }) "历史样本" else "本机汇总")
        WeekStats(week)
        if (week.meanSleep != null) Text("目标每晚 ${hours(data.prefs.sleepGoal)} · 只累计未达目标的时长，缺失日不计。",
            fontSize = 11.sp, lineHeight = 16.sp, color = Sub)
    }
    if (data.pending.isNotEmpty()) PendingWorkouts(vm, data)
    var length by rememberSaveable(data.prefs.days) { mutableIntStateOf(data.prefs.days) }
    val dates = remember(today, length) { List(length) { today.minusDays(length - 1L - it) } }
    val byDate = remember(data.rows) { data.rows.associateBy { it.date } }
    val balances = remember(days) { days.associateBy { it.logicalDate } }
    val fields = Field.entries.filter { metric -> dates.any { metric.read(byDate[it.toString()]) != null } }
    var selection by rememberSaveable(dates) { mutableIntStateOf(dates.indexOfLast { it.toString() in byDate }.coerceAtLeast(0)) }
    val chosen = selection.coerceIn(dates.indices)
    var pick by rememberSaveable { mutableStateOf(Field.SLEEP) }
    val field = pick.takeIf { it in fields } ?: fields.firstOrNull()
    val chosenDate = dates[chosen]
    val entry = byDate[chosenDate.toString()]
    val balance = balances[chosenDate.toString()]
    Panel(compact = true, glass = true) {
        SectionTitle("健康 × 精力", "点按日期看明细")
        if (data.prefs.days == 14) Choices(listOf("近 7 天", "近 14 天"), if (length == 7) 0 else 1) {
            length = if (it == 0) 7 else 14
        }
        if (field != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                fields.forEach { choice ->
                    val selected = choice == field
                    Text(if (choice == Field.PULSE) "静息" else choice.label,
                        Modifier.weight(1f).clip(CircleShape).background(if (selected) Sky else CanvasBg)
                        .clickable { pick = choice }.semantics { this.selected = selected }
                        .padding(vertical = 10.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        color = if (selected) BlueInk else Sub, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
            val values = dates.map { field.read(byDate[it.toString()]) }
            val energy = dates.map { date -> balances[date.toString()]?.let { (it.predictedEndEnergy / it.maxEnergy).toFloat() } }
            val top = maxOf(field.scale, values.filterNotNull().maxOrNull() ?: 0f)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("▰  ${field.label}  0–${number(top.toDouble())} ${field.unit}", color = BlueInk, fontSize = 11.sp)
                Text("●  精力结余  0–100%", color = CoralInk, fontSize = 11.sp)
            }
            BodyPlot(dates, values, energy, top, chosen) { selection = it }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Blush.copy(.76f)).padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(chosenDate.format(DateTimeFormatter.ofPattern("M月d日")), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text(values[chosen]?.let { "${number(it.toDouble())} ${field.unit}" } ?: "未记录", color = BlueInk, fontSize = 13.sp)
                Text(balance?.let { "结余 ${number(it.predictedEndEnergy)} / ${number(it.maxEnergy)}" } ?: "无精力记录",
                    color = CoralInk, fontSize = 13.sp)
            }
        } else Text("所选时段没有健康记录", color = Sub)
    }
    if (entry != null) HealthDetails(entry, bodyWeek(data.rows, chosenDate, data.prefs.sleepGoal))
    Text("按账本日切统计，主睡眠按醒来归属。基线取此前 7 天有数据的日均值，至少需要 3 天。趋势仅供日常回顾。",
        color = Sub, fontSize = 12.sp, lineHeight = 18.sp)
}

@Composable
private fun BodyPlot(dates: List<LocalDate>, values: List<Float?>, energy: List<Float?>,
                     max: Float, chosen: Int, select: (Int) -> Unit) {
    Box(Modifier.fillMaxWidth().height(150.dp)) {
        Canvas(Modifier.fillMaxWidth().height(122.dp).padding(vertical = 8.dp)) {
            val width = size.width / dates.size
            fun x(i: Int) = width * (i + .5f)
            val thickness = width * .47f
            for (line in 0..3) {
                val y = size.height * line / 3
                drawLine(Border.copy(.72f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
            }
            values.forEachIndexed { i, value ->
                if (value != null) {
                    val height = (size.height * value / max).coerceAtLeast(1.dp.toPx())
                    val brush = Brush.verticalGradient(if (i == chosen) listOf(Blue, Color(0xFF6DDFD1))
                        else listOf(Blue.copy(.45f), Color(0xFF92E7DC).copy(.45f)), size.height - height, size.height)
                    drawRoundRect(brush, Offset(x(i) - thickness / 2, size.height - height),
                        Size(thickness, height), CornerRadius(thickness * .32f))
                }
            }
            var last: Offset? = null
            energy.forEachIndexed { i, ratio ->
                val pt = ratio?.let { Offset(x(i), (1 - it.coerceIn(0f, 1f)) * size.height) }
                if (pt != null) last?.let { drawLine(NightPink, it, pt, 2.2.dp.toPx(), StrokeCap.Round) }
                last = pt
            }
            energy.forEachIndexed { i, ratio ->
                if (ratio != null) {
                    val pt = Offset(x(i), (1 - ratio.coerceIn(0f, 1f)) * size.height)
                    val r = if (i == chosen) 4.6.dp.toPx() else 3.dp.toPx()
                    drawCircle(Color.White, r + 1.5.dp.toPx(), pt)
                    drawCircle(NightPink, r, pt)
                }
            }
        }
        Row(Modifier.fillMaxSize()) {
            dates.forEachIndexed { i, date ->
                Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(10.dp))
                    .background(if (chosen == i) Blue.copy(.046f) else Color.Transparent)
                    .clickable { select(i) }.semantics {
                        selected = chosen == i
                        contentDescription = "$date，${values[i]?.let { number(it.toDouble()) } ?: "未记录"}，" +
                            (energy[i]?.let { "精力 ${(it * 100).roundToInt()}%" } ?: "无精力记录")
                    }, contentAlignment = Alignment.BottomCenter) {
                    Text(date.dayOfMonth.toString(), color = if (chosen == i) BlueInk else Sub, fontSize = 11.sp,
                        fontWeight = if (chosen == i) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
}

private val periodTime = DateTimeFormatter.ofPattern("HH:mm")
private fun interval(start: Long, end: Long) =
    start.localTime().format(periodTime) + "–" + end.localTime().format(periodTime)

@Composable
private fun HealthDetails(entry: HealthSnapshot, comparison: BodyWeek) {
    Panel(glass = true) {
        SectionTitle("当日记录", when (entry.source) {
            HARDWARE -> "手机计步"
            DEMO_HEALTH -> "历史样本"
            else -> "来自系统健康"
        })
        if (entry.sleepMin != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Symbol(Mark.Moon, BlueInk, Modifier.size(17.dp))
                Text(durationText(requireNotNull(entry.sleepMin)), color = Ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(interval(requireNotNull(entry.sleepStart), requireNotNull(entry.sleepEnd)), fontSize = 13.sp, color = Sub)
            }
            val stages = listOfNotNull(entry.deepMin?.let { Triple("深睡", it, SleepBlue) },
                entry.lightMin?.let { Triple("浅睡", it, Color(0xFF68C7F2)) },
                entry.remMin?.let { Triple("REM", it, Color(0xFF58CCB1)) },
                entry.awakeMin?.let { Triple("清醒", it, Pink) })
            if (stages.sumOf { it.second } > 0) {
                Row(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    stages.filter { it.second > 0 }.forEach { (_, amount, color) ->
                        Box(Modifier.weight(amount.toFloat()).fillMaxHeight().background(color))
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    stages.forEach { (label, amount, color) ->
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Box(Modifier.size(6.dp).background(color, CircleShape))
                                Text(label, fontSize = 11.sp, color = Sub)
                            }
                            Text("$amount 分", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
        entry.steps?.let { Line(if (entry.stepSource == HARDWARE) "手机计步" else "当日步数", "$it 步") }
        entry.restingBpm?.let { Line("静息心率", "$it 次/分", comparison.restingBaseline) }
        entry.heartBpm?.let { Line("平均心率", "$it 次/分", comparison.heartBaseline) }
        entry.hrvMs?.let { Line("HRV", "${number(it)} ms", comparison.hrvBaseline) }
        entry.workouts().forEach { w -> Line(w.type, "${interval(w.start, w.end)} · ${w.minutes} 分") }
        if (entry.source != DEMO_HEALTH) Text("最近更新  " + entry.syncedAt.localTime()
            .format(DateTimeFormatter.ofPattern("M月d日 HH:mm")), color = Sub, fontSize = 11.sp)
    }
}

@Composable
private fun Line(title: String, value: String, base: Double? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = 13.sp, color = Sub)
        if (base != null) Text("基线 ${number(base)}    ", fontSize = 12.sp, color = Sub)
        Text(value, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun PendingWorkouts(vm: LedgerViewModel, data: BodyData) {
    var more by rememberSaveable { mutableStateOf(false) }
    Panel(glass = true, compact = true) {
        SectionTitle("待确认运动", "${data.pending.size} 条")
        data.pending.take(if (more) Int.MAX_VALUE else 2).forEach { receipt ->
            fun act(accept: Boolean) {
                vm.runAction { vm.notifyUser(vm.ledger.resolveWorkout(receipt.token(), accept, days = data.prefs.days)) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${receipt.type} · ${receipt.exercise().minutes} 分钟", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text("${receipt.date.takeLast(5)}  ${interval(receipt.start, receipt.end)}", fontSize = 11.sp, color = Sub)
                }
                TextButton({ act(false) }) { Text("忽略", color = Sub) }
                TextButton({ act(true) }) { Text("入账", color = BlueInk) }
            }
        }
        if (data.pending.size > 2) TextButton({ more = !more }) { Text(if (more) "收起" else "查看全部") }
    }
}
