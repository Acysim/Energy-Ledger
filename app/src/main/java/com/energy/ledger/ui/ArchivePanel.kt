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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.*
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

internal fun minuteLabel(minutes: Int?) = when {
    minutes == null -> "暂无"
    minutes < 60 -> "${minutes}分"
    minutes % 60 == 0 -> "${minutes / 60}小时"
    else -> "${minutes / 60}时${minutes % 60}分"
}

private fun dot(end: Double, max: Double) = when {
    end / max >= .65 -> Green
    end / max >= .30 -> Blue
    else -> NightPink
}

@Composable
internal fun ArchiveBrowser(vm: LedgerViewModel, date: LocalDate, today: LocalDate, days: Map<String, DailyState>,
                            active: Set<String>, logs: List<EnergyLog>, open: (LocalDate) -> Unit, back: () -> Unit) {
    var mode by rememberSaveable { mutableIntStateOf(0) }
    TextButton(back) { Text("‹  返回复盘") }
    Choices(listOf("复盘档案", "查流水"), mode) { mode = it }
    if (mode == 1) {
        LogSearch(vm, today, logs, open)
        return
    }
    var page by rememberSaveable { mutableStateOf(YearMonth.from(date).toString()) }
    val month = YearMonth.parse(page)
    val journal = vm.ledger.db.journal()
    val monthly by key(page) { remember(journal, page) {
        journal.month(month.atDay(1).toString(), month.atEndOfMonth().toString())
    }.collectAsStateWithLifecycle(emptyList()) }
    val points = remember(monthly) { monthly.associate { it.date to it.snapshot() } }
    Panel(glass = true) {
        SectionTitle("历史档案", "本月 ${points.size} 份")
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton({ page = month.minusMonths(1).toString() }) { Text("‹ 上月") }
            Text("${month.year} 年 ${month.monthValue} 月", fontWeight = FontWeight.Bold)
            TextButton({ page = month.plusMonths(1).toString() }, enabled = month < YearMonth.from(today)) { Text("下月 ›") }
        }
        Row {
            "一二三四五六日".forEach {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Text(it.toString(), color = Sub, fontSize = 12.sp) }
            }
        }
        val empty = month.atDay(1).dayOfWeek.value - 1
        repeat((empty + month.lengthOfMonth() + 6) / 7) { week ->
            Row {
                for (column in 1..7) {
                    val index = week * 7 + column - empty
                    if (index !in 1..month.lengthOfMonth()) {
                        Spacer(Modifier.weight(1f))
                        continue
                    }
                    val d = month.atDay(index)
                    val key = d.toString()
                    val report = points[key]
                    val state = days[key]?.takeIf { key in active }
                    val color = when {
                        state != null -> dot(state.predictedEndEnergy, state.maxEnergy)
                        report != null && report.count > 0 && key in active -> dot(report.end, report.max)
                        report != null -> Muted
                        else -> Color.Transparent
                    }
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                        .background(if (d == date) Blush else Color.Transparent)
                        .clickable(enabled = d <= today) { open(d) }
                        .semantics { contentDescription = "$key " + when {
                            report != null -> "已归档"
                            state != null -> "有流水"
                            else -> "无记录"
                        } }.padding(vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(index.toString(), color = if (d > today) Muted else if (d == date) NightPink else Ink,
                            fontWeight = if (report != null) FontWeight.Bold else FontWeight.Normal, fontSize = 14.sp)
                        Box(Modifier.padding(top = 3.dp).size(6.dp).background(color, CircleShape))
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf(Green to "充沛", Blue to "平稳", NightPink to "偏低", Muted to "空白档").forEach { (tint, label) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).background(tint, CircleShape))
                    Text(" $label", color = Sub, fontSize = 11.sp)
                }
            }
        }
    }
    var query by rememberSaveable { mutableStateOf("") }
    var limit by rememberSaveable(query) { mutableIntStateOf(12) }
    OutlinedTextField(query, { query = it.take(80) }, placeholder = { Text("搜索日期、模型或复盘正文",fontSize=14.sp) },
        leadingIcon = { Symbol(Mark.Search,BlueInk) },
        trailingIcon = if (query.isNotEmpty()) { { TextButton({ query = "" }) { Text("清除") } } } else null,
        modifier = Modifier.fillMaxWidth(), singleLine = true, shape = CardShape,
        colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor=Color.White.copy(.84f),
            focusedContainerColor=Color.White,unfocusedBorderColor=Color.White,focusedBorderColor=Pink))
    val results by remember(journal, query, limit) { journal.search(query.trim(), limit + 1) }
        .collectAsStateWithLifecycle(emptyList())
    if (results.isEmpty()) Panel { Text(if (query.isBlank()) "生成的复盘会按日期收在这里。" else "没有匹配的复盘。", color = Sub) }
    results.take(limit).forEach { row ->
        val snapshot = remember(row) { row.snapshot() }
        Panel(Modifier.clickable { open(LocalDate.parse(row.date)) }, compact = true, glass = true) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(9.dp).background(if (snapshot.count == 0 || row.date !in active) Muted else dot(snapshot.end, snapshot.max), CircleShape))
                Text(row.date, Modifier.weight(1f).padding(start = 8.dp), fontWeight = FontWeight.Bold)
                MiniCurve(snapshot,Modifier.width(76.dp).height(27.dp))
                Text((if (row.method == "ai") "AI" else "离线") + "  ›",Modifier.padding(start=10.dp),color=BlueInk,fontSize=12.sp)
            }
            Text(cleanReportText(remember(row) { row.title() }), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${snapshot.count} 笔   ·   结余 ${number(snapshot.end)}   ·   睡眠 ${minuteLabel(snapshot.sleep)}",
                color = Sub, fontSize = 12.sp)
        }
    }
    if (results.size > limit) TextButton({ limit += 12 }) { Text("再看 12 份") }
}

@Composable
internal fun DailyEdition(vm: LedgerViewModel, date: LocalDate, profile: Profile,
                          days: List<DailyState>, logs: List<EnergyLog>) {
    val key = date.toString()
    val saved by remember(key) { vm.ledger.db.journal().watch(key) }.collectAsStateWithLifecycle(null)
    val state by vm.tasks.report("daily").state.collectAsStateWithLifecycle()
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val current = remember(date, profile, days, logs) { metrics("daily", date, profile, days, logs) }
    val hash = remember(key, logs) { dayHash(key, logs) }
    val record = saved
    val changed = record != null && record.dataHash != hash
    val running = state as? TaskState.Running
    val report = remember(record) { record?.body() }
    val author = remember(record) { record?.character() }
    Panel(glass = true) {
        if (state is TaskState.Error) AiErrorCard((state as TaskState.Error).details)
        if (record != null) {
            val snapshot = remember(record) { record.snapshot() }
            val status = if (record.sealedAt != null) "已封账" else "已保存"
            val source = if (record.method == "ai") record.model else "本地离线"
            val time = record.createdAt.localTime().format(DateTimeFormatter.ofPattern("MM/dd HH:mm"))
            Text("$status  ·  $source  ·  $time", color = Blue, fontSize = 12.sp)
            SnapshotStrip(snapshot)
            if (record.origin == "legacy") Text("旧版原文保留。指标按现有流水重建，原人设未留档。", color = Sub, fontSize = 12.sp)
            val last = (state as? TaskState.Success)?.value
            if (last?.report?.id == record.reportId) last.details?.let { AiErrorCard(it) }
        }
        if (record == null && current.samples == 0) {
            Text("这一天还没有流水。补录后就能生成复盘。", color = Sub)
        } else {
            val retry = record?.method == "offline" && !changed && report != null && current.samples > 0
            if (record == null || changed || report == null || retry) {
                Text(when {
                    prefs.hasKey -> "使用当前模型会发送当日汇总、人设和记忆。"
                    retry -> "原文保存在本机，配置模型后可以选择重新润色。"
                    else -> "复盘由本机生成，无需联网。"
                }, color = Sub, fontSize = 12.sp)
                Button({
                    if (retry && !prefs.hasKey) vm.reviewSection.value = 5
                    else vm.tasks.generate(current, retryLocal = true)
                }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = running == null,
                    colors = when {
                        changed -> ButtonDefaults.buttonColors(containerColor = Blush, contentColor = CoralInk)
                        retry && !prefs.hasKey -> ButtonDefaults.buttonColors(containerColor = Sky, contentColor = BlueInk)
                        else -> ButtonDefaults.buttonColors()
                    }) {
                    Text(running?.progressText ?: when {
                        changed -> "当日数据已变动，点击重新生成复盘"
                        retry -> if (prefs.hasKey) "用当前 AI 重新润色" else "配置 AI 后润色"
                        else -> "生成四段复盘"
                    }, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
            if (record != null) {
                DailyShare(record)
                if (report != null) DailyReportCard(report, author?.name ?: "原伙伴")
                else record.narrative()?.let { NarrativeCard(it) }
            }
        }
    }
}
