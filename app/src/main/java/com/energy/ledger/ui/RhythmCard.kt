package com.energy.ledger.ui

import androidx.compose.foundation.border
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.*
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs

private val time = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

@Composable
internal fun CurveHeader(today: Boolean, sleep: EnergyLog?, open: () -> Unit, refreshing: Boolean, refresh: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        BoxWithConstraints(Modifier.weight(1f)) {
            val heading = if (maxWidth < 103.dp) "精力曲线" else if (today) "今日精力曲线" else "当日精力曲线"
            Text(heading,fontSize=if (maxWidth < 75.dp) 14.sp else 16.sp,
                fontWeight=FontWeight.Bold,color=Ink,lineHeight=20.sp)
        }
        if (today) {
            IconButton(onClick = refresh, enabled = !refreshing, modifier = Modifier.size(34.dp)) {
                if (refreshing) CircularProgressIndicator(Modifier.size(16.dp), color = Blue, strokeWidth = 2.dp)
                else Icon(Icons.Default.Refresh, "立即刷新屏幕时间与睡眠", Modifier.size(19.dp), tint = Blue)
            }
        }
        val label = if (sleep == null) "补录睡眠" else
            (if (today) "昨晚 " else "主睡眠 ") + durationText(sleep.durationMin)
        Text("🌙  $label  ›", Modifier.clip(CircleShape).background(SleepBlue.copy(alpha = .08f))
            .border(0.75.dp, SleepBlue.copy(alpha = .25f), CircleShape)
            .clickable(onClickLabel = label, onClick = open).padding(horizontal = 10.dp, vertical = 6.dp),
            fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Ink,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun SleepCheckPill(session: AutoSleepSession, log: EnergyLog, open: () -> Unit, confirm: () -> Unit) {
    val label = if (session.sleepType == "nap") "午休" else "昨晚睡了"
    val hours = log.durationMin / 60
    val minutes = log.durationMin % 60
    val length = (if (hours > 0) "${hours}h" else "") + (if (minutes > 0) "${minutes}m" else "")
    Row(Modifier.fillMaxWidth().clip(CircleShape).background(Sky.copy(alpha = .8f)),
        verticalAlignment = Alignment.CenterVertically) {
        Text("$label $length · 点此核对", Modifier.weight(1f).clickable(onClick = open)
            .padding(start = 13.dp, top = 7.dp, bottom = 7.dp), color = Ink, fontSize = 12.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        VerticalDivider(Modifier.height(14.dp), color = Blue.copy(alpha = .22f))
        Box(Modifier.width(46.dp).height(34.dp).clickable(onClickLabel = "确认睡眠准确", onClick = confirm),
            contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Check, "确认睡眠准确", Modifier.size(18.dp), tint = Blue)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SleepSheet(vm: LedgerViewModel, date: LocalDate, today: LocalDate, day: DailyState,
                        main: Activity, cutoff: Int, sleep: EnergyLog?, session: AutoSleepSession?,
                        onEdit: (EnergyLog) -> Unit, close: () -> Unit) {
    ModalBottomSheet(onDismissRequest = close, containerColor = Color.White, contentColor = Ink,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 18.dp, end = 18.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (sleep == null) {
                AddSleep(date, main, cutoff, close) { draft ->
                    vm.record(draft, after = close)
                }
            } else {
                val days by remember(vm) { vm.dao.observeDays() }.collectAsStateWithLifecycle(emptyList())
                val delta = remember(date, sleep.durationMin, session?.sleepType, days) {
                    if (session?.sleepType == "nap") null else usualSleepDifference(date, sleep.durationMin, days)
                }
                SleepDetails(if (session?.sleepType == "nap") "午休详情" else if (today == date) "昨晚睡眠详情" else "主睡眠详情", sleep, session, day, delta, confirm = {
                    close()
                    if (session?.status == "auto_imported") vm.runAction {
                        vm.ledger.confirmSleep(sleep)
                        vm.notifyUser("已确认睡眠记录")
                    }
                }, edit = { close(); onEdit(sleep) }, discard = { close(); vm.remove(sleep.id) })
            }
        }
    }
}

@Composable
private fun SleepDetails(title: String, row: EnergyLog, session: AutoSleepSession?, day: DailyState,
                         delta: Int?, confirm: () -> Unit, edit: () -> Unit, discard: () -> Unit) {
    val onset = row.startedAt.localTime()
    val bed = if (session != null && session.status != "user_edited") session.bedAtMillis().localTime() else onset
    val wake = row.endedAt.localTime()
    val duration = durationText(row.durationMin)
    val difference = when {
        delta == null -> ""
        delta == 0 -> "，和平时一样"
        else -> "，比平时" + (if (delta < 0) "少" else "多") + durationText(abs(delta))
    }
    val awake = when (val count = session?.midNightWakeCount) {
        null -> "未记录"
        0 -> if (requireNotNull(session).midNightScreenMin > 0) durationText(session.midNightScreenMin) else "没醒"
        else -> "醒了 ${count} 次"
    }
    val state = when (session?.status) {
        "auto_imported" -> "待核对"
        "user_confirmed" -> "已确认"
        "user_edited" -> "已修改"
        else -> when {
            row.isUserOverridden -> "已修改"
            row.source == "auto_health_sleep" -> "来自系统健康"
            else -> "手动记录"
        }
    }
    SectionTitle(title, state)
    Text("睡了约 $duration$difference。", color = Ink, fontSize = 23.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Metric("睡了", duration, SleepBlue)
            Metric("醒了", awake)
            Metric("今日精力上限", number(day.maxEnergy), Blue)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Metric("上床", bed.format(time))
            Metric("约入睡", onset.format(time))
            Metric("起床", wake.format(time))
        }
    }
    if (session != null) {
        val deduction = if (session.midNightScreenMin > 0) "已扣除中途清醒 ${session.midNightScreenMin} 分钟。" else ""
        Text(deduction + "睡眠与醒来次数根据手机活动估算，可按实际情况调整。", fontSize = 13.sp, color = Sub)
    }
    if (delta != null) Text("平时为此前 14 天有主睡眠记录的平均时长。", fontSize = 12.sp, color = Sub)
    var deleting by rememberSaveable(row.id) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = confirm, colors = ButtonDefaults.buttonColors(containerColor = Blue, contentColor = Color.White),
            contentPadding = PaddingValues(horizontal = 14.dp)) {
            Text(if (session?.status == "auto_imported") "✓ 准确" else "完成")
        }
        OutlinedButton(onClick = edit, modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 6.dp)) { Text("修改时间与体感", color = Ink) }
        TextButton(onClick = { deleting = true }) {
            Text(if (session == null) "删除" else "误判删除", color = NightPink)
        }
    }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false },
        title = { Text("删除这段睡眠？") },
        text = { Text("移除后会重新计算当天的精力上限和流水。") },
        confirmButton = { TextButton(onClick = discard) { Text("确认删除", color = NightPink) } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("取消") } })
}

@Composable
private fun RowScope.Metric(label: String, value: String, tint: Color = Ink) {
    Column(Modifier.weight(1f).background(CanvasBg, RoundedCornerShape(13.dp))
        .padding(horizontal = 6.dp, vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, fontSize = 12.sp, color = Sub)
        Text(value, color = tint, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun AddSleep(date: LocalDate, main: Activity, cutoff: Int, dismiss: () -> Unit, save: (Draft) -> Unit) {
    var start by rememberSaveable(date) { mutableStateOf(date.minusDays(1).atTime(23, 0)) }
    var end by rememberSaveable(date) { mutableStateOf(date.atTime(7, 0)) }
    var tier by rememberSaveable(date) { mutableIntStateOf(2) }
    val zone = ZoneId.systemDefault()
    val span = ChronoUnit.MINUTES.between(start.atZone(zone), end.atZone(zone))
    SectionTitle("手动补录主睡眠")
    Text("入睡时间", color = Sub)
    StartPicker(start) { start = it }
    Text("起床时间", color = Sub)
    StartPicker(end) { end = it }
    if (span in 1..1440L) {
        Text("睡了 ${durationText(span.toInt())}", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        DatePreview(start, span.toInt(), true, cutoff, end)
    } else Text("请将起床时间选在入睡后 1 分钟至 24 小时内。", color = NightPink)
    SectionTitle("起床后的感受")
    Choices(tiers("restore"), tier - 1) { tier = it + 1 }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = dismiss) { Text("取消") }
        Button(onClick = { save(Draft(main.id, "restore", tier, span.toInt(), start, wakeTime = end)) },
            enabled = span in 1..1440L, modifier = Modifier.weight(1f)) { Text("记入账本") }
    }
}
