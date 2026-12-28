package com.energy.ledger.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

@Composable
private fun ActivityChips(catalog: List<Activity>, selected: String?, pick: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        catalog.forEach { a -> FilterChip(a.id == selected, { pick(a.id) }, { Text(a.name, fontSize = 13.sp) }) }
    }
}

@Composable
private fun Comparison(label: String, energy: Double, limit: Double, color: Color) {
    val ratio by animateFloatAsState((energy/limit).toFloat().coerceIn(0f,1f),label = "试算余额")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 13.sp)
        Text("${number(energy)} / ${number(limit)}", color = color, fontWeight = FontWeight.Bold)
    }
    Box(Modifier.fillMaxWidth().height(9.dp).background(TrackGray, CircleShape)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(ratio).background(color,CircleShape))
        Box(Modifier.fillMaxWidth(.30f).fillMaxHeight(),contentAlignment = Alignment.CenterEnd) {
            Box(Modifier.fillMaxHeight().width(2.dp).background(Ink.copy(.5f)))
        }
    }
}

@Composable
internal fun EnergyTrial(vm: LedgerViewModel, day: DailyState, activities: List<Activity>, close: () -> Unit,
                         timerActive: Boolean = false, rest: (Int) -> Unit) {
    val models by remember(vm) { vm.dao.observeModels() }.collectAsStateWithLifecycle(emptyList())
    val scale by loadedState(1.0, vm, day.logicalDate, day.updatedAt) {
        vm.dao.scaleBefore(day.logicalDate) ?: 1.0
    }
    val choices = activities.filter { it.defaultPolarity == "drain" || it.isDualAttribute }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val task = choices.find { it.id == picked } ?: choices.firstOrNull()
    val rate = models.find { it.activityId == task?.id && it.polarity == "drain" }?.learnedRatePerHour
    val nap = activities.find { it.code == "nap" }
    val napRate = models.find { it.activityId == nap?.id && it.polarity == "restore" }?.learnedRatePerHour
    val haptic = LocalHapticFeedback.current
    Panel(glass = true) {
        SectionTitle("精力试算", "仅预演 · 不入账")
        if (task == null) Text("恢复一项消耗类活动后即可试算。", color = Sub)
        else if (rate != null && rate > 0.0) {
            var minutes by rememberSaveable(task.id) { mutableIntStateOf(task.defaultDurationMin.coerceIn(5,240)) }
            val result = forecast(day,task,minutes,rate,napRate ?: 0.0,scale)
            ActivityChips(choices,task.id) { picked = it }
            Text("继续${task.name} $minutes 分钟", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Slider(value = minutes.toFloat(), onValueChange = {
                val next = (it/5).roundToInt()*5
                if (minutes != next && next % 30 == 0) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                minutes = next
            }, valueRange = 5f..240f, steps = 46)
            Comparison("直接开始",result.straight,day.maxEnergy,NightPink)
            if (napRate != null && napRate > 0.0) {
                restOptions.forEachIndexed { i, duration ->
                    Comparison("先休息 $duration 分钟",result.afterBreak[i],day.maxEnergy,MintInk)
                }
                val suggestion = when (val shortest = result.minimumRest) {
                    0 -> "直接开始也能留足 30%。"
                    null -> "三档休息后都将低于 30%，建议把任务拆短。"
                    else -> "想留足 30%，试试先休息 $shortest 分钟。"
                }
                Text(suggestion, color = MintInk, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                var option by rememberSaveable(task.id, result.minimumRest) {
                    mutableIntStateOf(restOptions.indexOf(result.minimumRest ?: 0).takeIf { it >= 0 } ?: 1)
                }
                if (day.predictedEndEnergy >= day.maxEnergy) {
                    Text("现在已满格，先休息不会再增加起始精力。", color = Sub, fontSize = 13.sp)
                }
                if (timerActive) {
                    Text("回血计时进行中，进度见下方。", color = BlueInk, fontSize = 13.sp)
                } else {
                    Choices(restOptions.map { "$it 分钟" }, option) { option = it }
                    Button({ rest(restOptions[option]) }, Modifier.fillMaxWidth()) {
                        Text("去设置 ${restOptions[option]} 分钟回血计时")
                    }
                }
            } else Text("午休速率尚不可用，暂时只能试算直接开始。", color = Sub, fontSize = 13.sp)
            val remaining = when (result.reserveMinutes) {
                0 -> "目前已接近或低于 30% 余量线。"
                240 -> "按当前速率，连续 4 小时后仍可保留 30% 余量。"
                else -> "想保留 30% 余量，这次预计可安排 ${result.reserveMinutes} 分钟。"
            }
            Text(remaining, color = BlueInk, fontSize = 13.sp)
            Text("按个人速率估算，任务时长相同，休息另计。午休模型在 20 到 35 分钟达到峰值，因此 20 和 30 分钟预计恢复量相同。", color = Sub, fontSize = 12.sp)
        } else if (models.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
        else Text("该活动缺少消耗速率，请选择另一项。", color = Sub)
        TextButton(close) { Text("收起试算") }
    }
}

@Composable
internal fun GapFinder(vm: LedgerViewModel, date: LocalDate, cutoff: Int, timeline: List<EnergyLog>,
                       visits: List<ScreenVisit>, activities: List<Activity>) {
    val gaps = remember(date,cutoff,timeline,visits) {
        findGaps(date,cutoff,timeline,visits,System.currentTimeMillis())
    }
    if (gaps.isEmpty()) return
    var visible by rememberSaveable(date) { mutableStateOf(false) }
    val format = remember { DateTimeFormatter.ofPattern("HH:mm") }
    fun span(item: OpenGap) = item.from.localTime().format(format) + " — " + item.until.localTime().format(format)
    Panel(glass = true, compact = true) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("漏记找回  ·  ${gaps.size} 段", fontWeight = FontWeight.Bold)
                Text("最长 ${span(gaps.first())}，共 ${gaps.first().minutes} 分钟", fontSize = 12.sp, color = Sub)
            }
            TextButton({ visible = !visible }) { Text(if (visible) "收起" else "核对 ›", color = Blue) }
        }
        if (visible) {
            var index by rememberSaveable(gaps.first().from) { mutableIntStateOf(0) }
            val gap = gaps[index.coerceIn(gaps.indices)]
            val options = activities.filter { it.durationCurveType != "sleep_cap" }
            var choice by rememberSaveable(gap.from) { mutableStateOf<String?>(null) }
            Text("两条记录之间有 30 分钟至 4 小时空档。仅在整段都做了同一件事时选择入账。", color = Sub, fontSize = 13.sp)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                gaps.forEachIndexed { i, item -> FilterChip(gap == item, { index = i }, { Text(span(item)) }) }
            }
            ActivityChips(options,choice) { choice = it }
            val item = options.find { it.id == choice }
            if (item != null) {
                var tier by rememberSaveable(gap.from,item.id) { mutableIntStateOf(1) }
                var writing by remember { mutableStateOf(false) }
                Choices(tiers(item.defaultPolarity),tier) { tier = it }
                Button({
                    writing = true
                    vm.runAction {
                        try {
                            val id = vm.ledger.fillGap(date, gap, item.id, tier + 1)
                            visible = false
                            vm.notifyUser("已补入 ${item.name} · ${gap.minutes} 分钟",id)
                        } finally { writing = false }
                    }
                }, Modifier.fillMaxWidth(),enabled = !writing) {
                    Text("确认补入 ${gap.minutes} 分钟 · " + if (item.defaultPolarity == "drain") "消耗" else "恢复")
                }
            }
        }
    }
}
