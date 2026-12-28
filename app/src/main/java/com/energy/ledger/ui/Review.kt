package com.energy.ledger.ui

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
    val chosen by vm.reviewDate.collectAsStateWithLifecycle()
    val section by vm.reviewSection.collectAsStateWithLifecycle()
    val date = chosen?.coerceAtMost(today) ?: today
    val days by remember(vm) { vm.dao.observeDays() }.collectAsStateWithLifecycle(emptyList())
    val logs by remember(vm) { vm.dao.observeLogs() }.collectAsStateWithLifecycle(emptyList())
    val catalog by vm.activities.collectAsStateWithLifecycle()
    val sleepIds = remember(catalog) { catalog.mainSleepIds() }
    val dates = remember(logs, today, sleepIds) { observedDates(logs, today, sleepIds) }
    val byDay = remember(days) { days.associateBy { it.logicalDate } }
    fun choose(day: LocalDate) {
        vm.reviewDate.value = day.takeUnless { it == today }
        vm.reviewSection.value = 0
    }
    androidx.activity.compose.BackHandler(section >= 3 || chosen != null) {
        if (section >= 3) vm.reviewSection.value = 0 else choose(today)
    }
    if (section == 5) {
        val prefs by vm.prefs.collectAsStateWithLifecycle()
        TextButton({ vm.reviewSection.value = 0 }) { Text("‹  返回每日复盘") }
        ApiPanel(vm, prefs)
        return
    }
    if (section == 3) {
        ArchiveBrowser(vm, date, today, byDay, dates, logs, ::choose) { vm.reviewSection.value = 0 }
        return
    }
    if (section == 4 || section == 6) {
        InsightPage(vm, today, days, logs, focusBody = section == 6) { vm.reviewSection.value = 0 }
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        RouteChip("历史档案",Mark.Archive,BlueInk,Modifier.weight(1f)) { vm.reviewSection.value = 3 }
        RouteChip("节律与徽章",Mark.Medal,CoralInk,Modifier.weight(1f)) { vm.reviewSection.value = 4 }
    }
    BodyRecap(vm, rememberBody(vm, today), review = true)
    Choices(listOf(if (date == today) "今日分析" else "每日分析",
        if (date == today) "本周趋势" else "七日趋势", "月度画像"), section) {
        vm.reviewSection.value = it
    }
    if (section == 0) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            TextButton({ choose(date.minusDays(1)) }) { Text("‹ 前一天") }
            TextButton({ if (date == today) vm.reviewSection.value = 3 else choose(today) }) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(date.toString(), color = Ink, fontWeight = FontWeight.Bold)
                    if (date != today) Text("回到今天",color = BlueInk,fontSize = 11.sp,lineHeight = 15.sp)
                }
            }
            TextButton({ choose(date.plusDays(1)) }, enabled = date < today) { Text("后一天 ›") }
        }
        if (date == today) {
            Bedtime(byDay[today.toString()] ?: DailyState(today.toString()), showMascot) { status ->
                vm.runAction { vm.ledger.calibrate(today, status) }
            }
        }
        val rules by vm.rules.collectAsStateWithLifecycle()
        val channels = remember(logs, date, rules, sleepIds) {
            energyBreakdown(logs, date, 1, rules.associate { it.packageName to it.appLabel }, sleepIds)
        }
        if (date.toString() !in dates && byDay[date.toString()]?.sleepDurationMin != null) {
            Text("这一天只记了主睡眠，暂不计入结余趋势。", color = Sub, fontSize = 13.sp)
        }
        key(date) {
            DailyEdition(vm, date, profile, days, logs)
            ChannelCard(channels, "当日")
        }
    } else {
        val stage = EnergyEngine.stage(LocalDate.parse(profile.onboardingStartDate), today, dates.size)
        val weekly = section == 1
        val type = if (weekly) "weekly" else "monthly"
        val end = if (weekly) date else today
        val reports by remember(vm, type, end) { vm.dao.periodReports(type, end.toString()) }
            .collectAsStateWithLifecycle(emptyList())
        val snapshot = remember(type, end, days, logs, profile, stage, sleepIds) {
            if (weekly || stage == "mature") metrics(type, end, profile, days, logs, allowEarlyWeek = true, sleepIds = sleepIds)
            else null
        }
        val state by key(type) { vm.tasks.report(type).state.collectAsStateWithLifecycle() }
        val running = state as? TaskState.Running
        val prefs by vm.prefs.collectAsStateWithLifecycle()
        Panel(glass = true) {
            if (weekly) {
                if (end != today) TextButton({ vm.reviewDate.value = null }) { Text("截至 $end  ·  回到本周") }
                WeekBars(end, days, dates)
                Text("缺少活动或仅记主睡眠的日期留空，不计入平均值。", color = Sub, fontSize = 12.sp)
            } else SectionTitle("月度画像", "有效记录 ${dates.size} 天")
            if (state is TaskState.Error) AiErrorCard((state as TaskState.Error).details)
            if (snapshot == null) {
                Text("记录满 30 天后可看月度关联分析。节律与徽章页可随时查看近期收支。", color = Sub)
            } else if (snapshot.samples == 0) {
                Text("还没有可分析的流水，记一笔再来看看。", color = Sub)
            } else {
                val report = remember(snapshot, reports) { snapshot.cachedReport(reports, CompanionProfile()) }
                val narrative = remember(report) { report?.legacyBody() }
                if (report != null && narrative != null) {
                    Text(if (report.generationStatus == "ok") report.modelName else "本地规则", color = Blue, fontSize = 12.sp)
                    report.fallbackReason?.takeIf { prefs.hasKey }?.let { AiErrorCard(it) }
                    NarrativeCard(narrative)
                }
                if (narrative == null || (prefs.hasKey && report?.generationStatus == "fallback_rule")) {
                    if (prefs.hasKey) Text("生成时会将周期汇总发送给配置的模型。", color = Sub, fontSize = 13.sp)
                    Button({ vm.tasks.generate(snapshot, retryLocal = true) }, Modifier.fillMaxWidth(),
                        enabled = running == null) {
                        Text(running?.progressText ?: if (narrative != null) "使用当前模型重新生成"
                            else if (weekly) "生成七日趋势" else "生成月度画像")
                    }
                }
                if (weekly) WeekShare(vm, snapshot, days, logs, narrative)
            }
        }
    }
    Text(MEDICAL_NOTE, color = Sub, fontSize = 12.sp, lineHeight = 18.sp,
        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp))
}

@Composable
internal fun NarrativeCard(body: Narrative) {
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

