package com.energy.ledger.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.energy.ledger.data.DailyState
import com.energy.ledger.data.EnergyLog
import com.energy.ledger.data.localTime
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

private val clockFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
private val EnergyLog.startLabel: String get() = startedAt.localTime().format(clockFormat)
private val EnergyLog.deltaLabel: String get() = (if (deltaEnergy > 0) "+" else "") + number(deltaEnergy)
private val EnergyLog.tint: Color get() = if (polarity == "drain") Pink else Green

private data class Node(val log: EnergyLog, val x: Float, val y: Float) {
    fun position(width: Float, height: Float) = Offset(x * width, y * height)
}

@Composable
fun EnergyChart(day: DailyState, logs: List<EnergyLog>, cutoff: Int) {
    Panel(compact = true, glass = true) {
        SectionTitle("精力曲线", "上限 ${number(day.maxEnergy)}")
        EnergyPlot(day, logs, cutoff)
    }
}

@Composable
internal fun EnergyPlot(day: DailyState, logs: List<EnergyLog>, cutoff: Int) {
    val start = LocalDate.parse(day.logicalDate).atStartOfDay().plusMinutes(cutoff.toLong())
    val nodes = remember(logs, start, day.maxEnergy) {
        logs.sortedWith(compareBy(EnergyLog::startedAt, EnergyLog::createdAt, EnergyLog::id)).map { log ->
            // Overnight sleep sets the opening ceiling. Clamp its prior-day start to x = 0.
            val seconds = ChronoUnit.SECONDS.between(start, log.startedAt.localTime())
            Node(log, (seconds / 86400f).coerceIn(0f, 1f),
                (1 - log.energyAfter / day.maxEnergy).toFloat().coerceIn(0f, 1f))
        }
    }
    var selected by remember(nodes) { mutableStateOf<Node?>(null) }
    val density = LocalDensity.current
    val labels = remember(density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = with(density) { 11.sp.toPx() }
            fontFeatureSettings = "tnum"
            color = Muted.toArgb()
        }
    }
    val right = with(density) { (labels.measureText("00:00") / 2 + 1.dp.toPx()).toDp() }
    val left = with(density) { (labels.measureText("100") + 9.dp.toPx()).toDp() }
    val bottom = with(density) { (labels.textSize + 12.dp.toPx()).toDp() }
    Box(
        Modifier.fillMaxWidth().padding(start = left, top = 14.dp, end = right, bottom = bottom)
            .height(if (nodes.isEmpty()) 52.dp else 70.dp)
    ) {
        Canvas(
            Modifier.matchParentSize().semantics {
                contentDescription = "精力曲线，共 ${nodes.size} 条。剩余 ${number(day.predictedEndEnergy)}"
            }.pointerInput(nodes) {
                detectTapGestures { point ->
                    fun distance(node: Node) =
                        (point - node.position(size.width.toFloat(), size.height.toFloat())).getDistance()
                    val nearest = nodes.minByOrNull(::distance)
                    selected = if (nearest == null || distance(nearest) > 28.dp.toPx()) null else {
                        // Cycle through events with coincident timestamps and balances.
                        val same = nodes.filter { it.x == nearest.x && it.y == nearest.y }
                        same.getOrNull(same.indexOfFirst { it == selected } + 1)
                    }
                }
            }
        ) {
            val w = size.width
            val h = size.height
            val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
            val canvas = drawContext.canvas.nativeCanvas
            labels.textAlign = Paint.Align.RIGHT
            for (i in 0..2) {
                val y = i * h / 2
                drawLine(if (i == 0) Blue.copy(alpha = 0.45f) else Border,
                    Offset(0f, y), Offset(w, y), 1.dp.toPx(), pathEffect = if (i == 0) dash else null)
                val label = (day.maxEnergy * (1 - i / 2.0)).roundToInt().toString()
                canvas.drawText(label, -8.dp.toPx(), y - (labels.ascent() + labels.descent()) / 2, labels)
            }
            labels.textAlign = Paint.Align.CENTER
            val intervals = if (w >= labels.measureText("00:00") * 5) 4 else 2
            for (i in 0..intervals) {
                val time = LocalTime.MIDNIGHT.plusMinutes(cutoff + i * 1440L / intervals)
                canvas.drawText(time.format(clockFormat), i * w / intervals,
                    h + labels.textSize + 7.dp.toPx(), labels)
            }
            val path = Path().apply {
                moveTo(0f, 0f)
                nodes.forEach { lineTo(it.x * w, it.y * h) }
            }
            if (nodes.isNotEmpty()) {
                val fill = Path().apply {
                    addPath(path)
                    lineTo(nodes.last().x * w, h)
                    lineTo(0f, h)
                    close()
                }
                drawPath(fill, Brush.verticalGradient(listOf(Pink.copy(alpha = 0.16f), Color.Transparent)))
                drawPath(path, Pink, style = Stroke(width = 2.dp.toPx(), join = StrokeJoin.Round))
            }
            drawCircle(Blue, 3.dp.toPx(), Offset.Zero)
            nodes.forEach { node ->
                val point = node.position(w, h)
                drawCircle(Color.White, 4.dp.toPx(), point)
                drawCircle(node.log.tint, 3.dp.toPx(), point, style = Stroke(1.8.dp.toPx()))
            }
            selected?.let { node ->
                val point = node.position(w, h)
                drawLine(node.log.tint, point, Offset(point.x, h), 1.dp.toPx(), pathEffect = dash)
                drawCircle(node.log.tint.copy(alpha = 0.16f), 9.dp.toPx(), point)
                drawCircle(node.log.tint, 4.dp.toPx(), point)
            }
        }
        if (nodes.isEmpty()) {
            Text("记一笔，看看精力变化", Modifier.align(Alignment.Center)
                .background(Color.White).padding(horizontal = 8.dp), color = Sub, fontSize = 12.sp)
        }
        selected?.let { node ->
            val gap = with(density) { 9.dp.roundToPx() }
            val anchor = Alignment { size, space, _ ->
                val x = (space.width * node.x - size.width / 2).roundToInt()
                val y = (space.height * node.y).roundToInt()
                val top = if (y >= size.height + gap) y - size.height - gap else y + gap
                IntOffset(x.coerceIn(0, space.width - size.width), top.coerceAtMost(space.height - size.height))
            }
            with(node.log) {
                Text("$startLabel  $activityNameSnapshot  $deltaLabel  ·  余 ${number(energyAfter)}",
                    Modifier.align(anchor).background(Ink.copy(alpha = 0.92f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
fun LogList(today: Boolean, logs: List<EnergyLog>, labels: Map<String, String>,
            onEdit: (EnergyLog) -> Unit, onDelete: (EnergyLog) -> Unit) {
    var expandedId by remember { mutableStateOf<String?>(null) }
    var remove by remember { mutableStateOf<EnergyLog?>(null) }
    Panel(compact = true, glass = true) {
        SectionTitle(if (today) "今日流水" else "当日流水", "共 ${logs.size} 笔")
        if (logs.isEmpty()) {
            Text(if (today) "还没有流水，点上方的活动快速记录。" else "这一天还没有流水。", Modifier.padding(vertical = 10.dp),
                color = Sub, fontSize = 13.sp)
        }
        Column {
            logs.forEachIndexed { index, log ->
                if (index > 0) HorizontalDivider(color = Border, thickness = 0.5.dp)
                val expanded = expandedId == log.id
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .clickable(onClickLabel = if (expanded) "收起详情" else "查看详情、编辑或删除") {
                            if (log.source.startsWith("auto_")) onEdit(log)
                            else expandedId = if (expanded) null else log.id
                        }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(log.startLabel, Modifier.width(51.dp), color = Sub, fontSize = 13.sp)
                    Box(Modifier.size(7.dp).background(log.tint, CircleShape))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(labels[log.packageName] ?: log.activityNameSnapshot, color = Ink, fontSize = 15.sp,
                            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (log.source.startsWith("auto_")) {
                            val kind = when {
                                log.source == "auto_screen_time" && log.packageName?.startsWith("win:") == true -> "电脑前台"
                                log.source == "auto_screen_time" -> "屏幕时间"
                                log.source.startsWith("auto_health_") -> "系统健康"
                                else -> "睡眠"
                            }
                            val suffix = if (log.isUserOverridden) " · 已修正" else ""
                            Text("自动 · $kind$suffix", Modifier.background(Blue.copy(alpha = .08f),
                                RoundedCornerShape(6.dp)).padding(5.dp, 1.dp), color = Blue, fontSize = 11.sp)
                        }
                        val tier = tiers(log.polarity)[log.feedbackTier - 1]
                        Text("${log.durationMin} 分钟 · $tier", color = Sub, fontSize = 12.sp)
                    }
                    Text(log.deltaLabel, color = log.tint, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    Spacer(Modifier.width(6.dp))
                    Icon(Icons.Default.MoreVert, "流水详情", Modifier.size(28.dp).clickable {
                        expandedId = if (expanded) null else log.id
                    }.padding(4.dp), tint = Muted)
                }
                if (expanded) {
                    Column(Modifier.fillMaxWidth().background(CanvasBg, RoundedCornerShape(10.dp))
                        .padding(start = 12.dp, end = 6.dp, top = 10.dp)) {
                        val cross = if (log.crossesDayCutoff) " · 跨日切" else ""
                        Text("${log.startLabel}–${log.endedAt.localTime().format(clockFormat)}$cross" +
                            "    精力 ${number(log.energyBefore)} → ${number(log.energyAfter)}",
                            color = Sub, fontSize = 13.sp)
                        if (log.note.isNotBlank()) Text(log.note, color = Ink, fontSize = 13.sp)
                        Row(Modifier.align(Alignment.End)) {
                            TextButton({ remove = log }) { Text("删除", color = Pink) }
                            TextButton({ expandedId = null; onEdit(log) }) { Text("编辑", color = Blue) }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
    }
    remove?.let { item ->
        AlertDialog(
            onDismissRequest = { remove = null },
            title = { Text("删除这笔流水？") },
            text = { Text("删除 ${item.startLabel} 的「${item.activityNameSnapshot}」后，将重新计算当天精力。") },
            confirmButton = {
                TextButton({ remove = null; expandedId = null; onDelete(item) }) { Text("删除", color = Pink) }
            },
            dismissButton = { TextButton({ remove = null }) { Text("取消", color = Sub) } },
            containerColor = Color.White
        )
    }
}
