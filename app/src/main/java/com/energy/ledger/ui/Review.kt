package com.energy.ledger.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.*
import com.energy.ledger.domain.EnergyEngine
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

@Composable
private fun Bedtime(day: DailyState, showMascot: Boolean, onRate: (String) -> Unit) {
    val options = listOf("higher_than_felt", "accurate", "lower_than_felt", "skipped")
    val labels = listOf("偏高", "刚好", "偏低", "跳过")
    val rated = options.indexOf(day.calibrationStatus)
    Panel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("睡前 1 秒校准", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text("今天账本算得准不准？", color = Sub, fontSize = 13.sp)
            }
            if (showMascot) Mascot()
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("系统估算今日剩余 ", fontSize = 14.sp)
            Text(number(day.predictedEndEnergy), fontSize = 24.sp, color = Pink, fontWeight = FontWeight.Bold)
        }
        Text("和真实体感相比，这个估算值如何？", color = Sub, fontSize = 14.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            labels.forEachIndexed { i, label ->
                val active = rated == i
                Box(Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                    .background(if (active) Pink else if (i == 3) CanvasBg else Blush)
                    .clickable { onRate(options[i]) }.heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
                    Text(label, color = if (active) Color.White else if (i == 3) Sub else Pink,
                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (rated >= 0) {
            Text(listOf("明日起略微调高消耗估算。", "已计入准确次数，明日沿用当前估算。",
                "明日起略微调低消耗估算。", "已跳过，明日沿用当前估算。")[rated],
                color = Sub, fontSize = 12.sp)
        }
    }
}

@Composable
private fun WeekBars(end: LocalDate, days: List<DailyState>, active: Set<String>) {
    val dates = remember(end) { (6L downTo 0L).map { end.minusDays(it) } }
    val data = remember(days, active) { days.filter { it.logicalDate in active }.associateBy { it.logicalDate } }
    val format = remember { DateTimeFormatter.ofPattern("M/d") }
    var picked by rememberSaveable(end) { mutableIntStateOf(6) }
    val current = dates[picked]
    val chosen = data[current.toString()]
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionTitle("近 7 天结余", "点按查看当天明细")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            dates.forEachIndexed { i, date ->
                val value = data[date.toString()]?.predictedEndEnergy
                val tint = if (picked == i) Pink else Blue
                val label = value?.roundToInt()?.toString() ?: "—"
                Column(Modifier.weight(1f).clip(RoundedCornerShape(9.dp))
                    .background(if (picked == i) Blush else Color.Transparent)
                    .clickable { picked = i }.semantics {
                        contentDescription = if (value != null) "$date 结余 ${number(value)}" else "$date 未记录"
                    }.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(label, color = if (value == null) Muted else Ink, fontSize = 12.sp)
                    Canvas(Modifier.height(82.dp).width(13.dp).padding(vertical = 4.dp)) {
                        val round = CornerRadius(5.dp.toPx())
                        drawRoundRect(CanvasBg, cornerRadius = round)
                        if (value != null) {
                            val h = (size.height * (value / 100).coerceIn(0.0, 1.0)).toFloat()
                            drawRoundRect(tint, Offset(0f, size.height - h), Size(size.width, h), round)
                        }
                    }
                    Text(date.format(format), color = if (i == picked) Pink else Sub, fontSize = 11.sp)
                }
            }
        }
        Text(if (chosen == null) "${current.format(format)}  未记录" else with(chosen) {
            "${current.format(format)}   消耗 ${number(totalDrain)}   恢复 ${number(totalRestore)}   结余 ${number(predictedEndEnergy)}"
        }, color = Sub, fontSize = 13.sp)
    }
}

@Composable
fun Review(vm: LedgerViewModel, profile: Profile, showMascot: Boolean) {
    val today by vm.today.collectAsStateWithLifecycle()
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val companion by vm.companion.collectAsStateWithLifecycle()
    val person = companion ?: CompanionProfile()
    val days by remember(vm) { vm.dao.observeDays() }.collectAsStateWithLifecycle(emptyList())
    val logs by remember(vm) { vm.dao.observeLogs() }.collectAsStateWithLifecycle(emptyList())
    val reports by remember(vm) { vm.dao.observeReports() }.collectAsStateWithLifecycle(emptyList())
    val dates = remember(logs, today) {
        logs.map { it.logicalDate }.filter { it <= today.toString() }.toSet()
    }
    val day = days.firstOrNull { it.logicalDate == today.toString() } ?: DailyState(today.toString())
    Bedtime(day, showMascot) { status ->
        vm.runAction { vm.ledger.calibrate(today, status) }
    }
    val stage = EnergyEngine.stage(LocalDate.parse(profile.onboardingStartDate), today, dates.size)
    val sections = listOf("今日分析", "本周趋势", "月度画像")
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Choices(sections, tab) { tab = it }
    AnimatedContent(
        targetState = tab,
        transitionSpec = {
            liquidLateralTransition(forward = targetState > initialState)
        },
        label = "reviewTab"
    ) { activeTab ->
        val unlocked = when (activeTab) { 1 -> stage != "cold_start"; 2 -> stage == "mature"; else -> true }
        val type = listOf("daily", "weekly", "monthly")[activeTab]
        val snapshot = remember(type, today, days, logs, profile, unlocked) {
            if (unlocked) metrics(type, today, profile, days, logs) else null
        }
        val task = vm.tasks.report(type)
        // A different report type has its own producer and can finish while this one is displayed.
        val state by key(type) { task.state.collectAsStateWithLifecycle() }
        val running = state as? TaskState.Running
        val completed = (state as? TaskState.Success)?.value
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (showMascot) Mascot(Modifier.size(36.dp))
                Column {
                    Text(sections[activeTab], fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    val phase = when(stage) { "cold_start" -> "样本收集期"; "calibrating" -> "模型校准期"; else -> "模型成熟期" }
                    Text("$phase · 有效记录 ${dates.size} 天", color = Sub, fontSize = 12.sp)
                }
            }
            if (state is TaskState.Error) AiErrorCard((state as TaskState.Error).details)
            if (snapshot == null) {
                val limit = if (activeTab == 1) 8 else 30
                val benefit = if (activeTab == 1) "近 7 天收支趋势" else "月度画像、睡眠关联和明日负荷建议"
                Text("启用账本并累计记录满 $limit 天后，可查看$benefit。", fontSize = 14.sp, color = Sub)
            } else {
                if (activeTab == 1) WeekBars(today, days, dates)
                if (snapshot.samples == 0) {
                    Text("还没有可分析的流水，记一笔再来看看。", color = Sub, fontSize = 14.sp)
                } else {
                    val report = remember(snapshot, reports, person) { snapshot.cachedReport(reports, person) }
                    val narrative = remember(report) { report?.legacyBody() }
                    val daily = remember(report) { report?.dailyBody() }
                    val disclosure = if (type == "daily") "生成时会将当日汇总、人设原文和记忆发送给配置的模型。"
                        else "生成时会将周期汇总发送给配置的模型。"
                    if (report != null && (narrative != null || daily != null)) {
                        val source = if (report.generationStatus == "ok") report.modelName else "本地规则"
                        Text("$source · 已保存", fontSize = 12.sp, color = Blue)
                        if (report.generationStatus == "fallback_rule") {
                            val details = completed?.takeIf { it.report.id == report.id }?.details ?: report.fallbackReason
                            if (details != null) {
                                if (details == "未配置 API Key") Text(details, color = Sub, fontSize = 13.sp)
                                else AiErrorCard(details)
                            }
                        }
                        val upgrade = type == "daily" && narrative != null
                        if (upgrade || report.generationStatus == "fallback_rule" && prefs.hasKey) {
                            if (prefs.hasKey) Text(disclosure, color = Sub, fontSize = 13.sp)
                            OutlinedButton(onClick = { vm.tasks.generate(snapshot, retryLocal = true) },
                                enabled = running == null) {
                                Text(running?.progressText ?: if (upgrade) "生成四段深度分析" else "使用当前模型重新生成")
                            }
                        }
                        if (daily != null) DailyReportCard(daily, person.name)
                        else narrative?.let { NarrativeCard(it) }
                    } else {
                        Text(if (prefs.hasKey) disclosure
                            else "在本机根据流水生成，离线也可使用。", color = Sub, fontSize = 13.sp)
                        Button(onClick = { vm.tasks.generate(snapshot) }, enabled = running == null,
                            modifier = Modifier.fillMaxWidth()) {
                            Text(running?.progressText ?: "生成" + sections[activeTab])
                        }
                    }
                }
            }
        }
    }
    Text(MEDICAL_NOTE, color = Sub, fontSize = 12.sp, lineHeight = 18.sp,
        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp))
}

@Composable
private fun NarrativeCard(body: Narrative) {
    HorizontalDivider(color = Border)
    Text(cleanReportText(body.headline), fontSize = 18.sp, fontWeight = FontWeight.Bold)
    Text(cleanReportText(body.breakdown.balance), fontSize = 14.sp)
    if (body.breakdown.drains.isNotEmpty()) {
        Text("主要消耗", fontSize = 14.sp, fontWeight = FontWeight.Bold)
        body.breakdown.drains.forEach { Text(cleanReportText(it), color = Sub, fontSize = 14.sp) }
    }
    Text(cleanReportText(body.alert), fontSize = 14.sp, color = Sub)
    Column(Modifier.fillMaxWidth().background(Sky, RoundedCornerShape(12.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("明日建议", color = Blue, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        body.suggestions.forEach { Text(cleanReportText(it), fontSize = 14.sp) }
    }
    Text(cleanReportText(body.uncertainty), fontSize = 13.sp, color = Sub)
}

