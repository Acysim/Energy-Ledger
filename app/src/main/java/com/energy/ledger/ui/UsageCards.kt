package com.energy.ledger.ui

import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.energy.ledger.data.*
import java.time.LocalDate

internal fun durationText(minutes: Int): String {
    val hours = minutes / 60
    val rest = minutes % 60
    return when {
        hours == 0 -> "${rest}分钟"
        rest == 0 -> "${hours}小时"
        else -> "${hours}小时${rest}分"
    }
}

@Composable
internal fun RhythmStrip(vm: LedgerViewModel, date: LocalDate, today: Boolean, rhythm: DayRhythm,
                         rows: List<EnergyLog>, rules: List<AppEnergyRule>, visits: List<ScreenVisit>, openSleep: () -> Unit) {
    var expanded by rememberSaveable(date) { mutableStateOf(false) }
    val toggle = { expanded = !expanded }
    val action = if (expanded) "收起各 App 明细" else "查看各 App 明细"
    Column(Modifier.fillMaxWidth().guideTarget(GuideTargetId.RHYTHM)) {
        Row(Modifier.fillMaxWidth().clip(CardShape).clickable(onClickLabel = action, onClick = toggle)
            .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (today) "今日节奏与屏幕时间" else "当日节奏与屏幕时间", Modifier.weight(1f),
                maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, color = Ink,
                fontWeight = FontWeight.Medium)
            Text(action, fontSize = 12.sp, color = Sub, maxLines = 1)
            Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                null, Modifier.size(16.dp), tint = Muted)
        }
        val latestOpen by rememberUpdatedState(openSleep)
        Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
            contentDescription = "24 小时节奏，蓝紫为睡眠，粉色为消耗，绿色为恢复"
            onClick(action) { toggle(); true }
        }.pointerInput(rhythm, date) {
            detectTapGestures { point ->
                if (size.width > 0 && rhythm.isSleepAt(point.x / size.width)) latestOpen() else toggle()
            }
        }.padding(top = 4.dp, bottom = 3.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Canvas(Modifier.fillMaxWidth().height(11.dp).clip(CircleShape).background(TrackGray)) {
                for (part in rhythm.parts) {
                    val tint = when (part.kind) {
                        RhythmKind.SLEEP -> SleepBlue
                        RhythmKind.RESTORE -> Green
                        RhythmKind.DRAIN -> Pink
                        RhythmKind.NIGHT_DRAIN -> NightPink
                    }
                    val width = ((part.end - part.start) * size.width).coerceAtLeast(1f)
                    val radius = minOf(width / 2, size.height / 2, 3.dp.toPx())
                    drawRoundRect(tint, Offset(part.start * size.width, 0f), Size(width, size.height),
                        CornerRadius(radius, radius))
                }
            }
            TimeTicks()
        }
        AnimatedVisibility(visible = expanded) {
            Column(Modifier.fillMaxWidth()) { AppTotals(vm, date, rows, rules, visits) }
        }
    }
}

@Composable
private fun TimeTicks() {
    Layout(modifier = Modifier.fillMaxWidth(), content = {
        for (hour in 0..24 step 6) {
            Text(hour.toString(), color = Muted, fontSize = 10.sp, lineHeight = 12.sp,
                fontFamily = FontFamily.Monospace, maxLines = 1)
        }
    }) { children, constraints ->
        val ticks = children.map { it.measure(constraints.copy(minWidth = 0)) }
        val width = constraints.maxWidth
        layout(width, ticks.maxOf { it.height }) {
            ticks.forEachIndexed { i, tick ->
                tick.place((i * width / 4 - tick.width / 2).coerceIn(0, width - tick.width), 0)
            }
        }
    }
}

@Composable
private fun AppTotals(vm: LedgerViewModel, date: LocalDate, rows: List<EnergyLog>, rules: List<AppEnergyRule>,
                      visits: List<ScreenVisit>) {
    val totals = remember(rows, visits, date) { screenSummaries(rows, date.toString(), visits) }
    if (totals.isEmpty()) {
        Text("每个 App 累计使用满 1 分钟后将在这里显示", color = Sub, fontSize = 13.sp,
            modifier = Modifier.padding(vertical = 6.dp))
        return
    }
    Text("累计满 1 分钟显示 · 默认单段满 3 分钟入账", color = Sub, fontSize = 12.sp,
        modifier = Modifier.padding(vertical = 6.dp))
    val byPackage = remember(rules) { rules.associateBy { it.packageName } }
    val context = LocalContext.current
    val catalog = remember(context) { AppCatalog(context) }
    var editing by rememberSaveable(date) { mutableStateOf<String?>(null) }
    totals.forEach { item -> key(item.packageName) {
        HorizontalDivider(color = Border)
        val pkg = item.packageName
        val computer = pkg.startsWith("win:")
        val label = byPackage[pkg]?.appLabel ?: pkg.removePrefix("win:")
        val icon by loadedState<ImageBitmap?>(null, catalog, pkg) {
            if (computer) null else catalog.icon(pkg)?.asImageBitmap()
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(34.dp).clip(CircleShape).background(Sky), contentAlignment = Alignment.Center) {
                if (computer) Text("电脑", fontSize = 11.sp, color = BlueInk, fontWeight = FontWeight.Bold)
                else icon?.let { Image(it, null, Modifier.fillMaxSize()) }
                    ?: Text(label.take(1), color = Blue, fontWeight = FontWeight.Bold)
            }
            Column(Modifier.weight(1f)) {
                Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${durationText(item.minutes)} · ${item.visits} 次", color = Sub, fontSize = 12.sp)
            }
            val net = item.netEnergy
            Text((if (net > 0) "+" else "") + number(net),
                color = when { net < 0 -> Pink; net > 0 -> Green; else -> Sub },
                fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            TextButton(onClick = { editing = pkg }) { Text("规则") }
        }
    } }
    editing?.let { pkg ->
        val activities = remember(vm) { vm.ledger.catalog.observeAll() }
            .collectAsStateWithLifecycle(initialValue = null).value ?: return@let
        val defaults = remember(activities) { AppRuleDefaults(activities) }
        val extra = defaults.other.takeIf { other -> activities.none { it.id == other.id } }
        val options = activities.filterNot { it.protectedSleep || it.isArchived } + listOfNotNull(extra)
        RuleEditor(byPackage[pkg] ?: defaults.suggest(pkg, null), options, { editing = null }) { rule ->
            editing = null
            vm.runAction {
                vm.ledger.updateRule(rule, createFallback = extra?.id == rule.mappedActivityId)
                vm.notifyUser("已更新后续导入规则")
            }
        }
    }
}
