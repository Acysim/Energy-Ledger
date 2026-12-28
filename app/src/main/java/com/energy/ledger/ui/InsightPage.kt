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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.*
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun InsightPage(vm: LedgerViewModel, today: LocalDate, days: List<DailyState>,
                         logs: List<EnergyLog>, focusBody: Boolean = false, back: () -> Unit) {
    var window by rememberSaveable { mutableIntStateOf(0) }
    val rules by vm.rules.collectAsStateWithLifecycle()
    val catalog by vm.activities.collectAsStateWithLifecycle()
    val sleepIds = remember(catalog) { catalog.mainSleepIds() }
    val length = if (window == 0) 7 else 30
    TextButton(back) { Text("‹  返回复盘") }
    if (focusBody) {
        val active = remember(today, logs, sleepIds) { observedDates(logs, today, sleepIds) }
        BodyHistory(vm, today, days.filter { it.logicalDate in active })
        return
    }
    Choices(listOf("近 7 天","近 30 天"),window) { window = it }
    val labels = remember(rules) { rules.associate { it.packageName to it.appLabel } }
    val report = remember(today, days, logs, length, labels, sleepIds) {
        insights(today, length, days, logs, labels, sleepIds)
    }
    val channels = remember(today, logs, length, labels, sleepIds) {
        energyBreakdown(logs, today, length, labels, sleepIds)
    }
    ChannelCard(channels, "近 $length 天")
    BodyRecap(vm, rememberBody(vm, today), review = true)
    Panel(glass = true) {
        SectionTitle("黄金节律画像", "${report.days} 个记录日")
        val peak = report.peak
        if (peak == null) Text("记录一笔白天的活动后，这里会显示你的高能时段。", color = Sub, fontSize = 14.sp)
        else {
            Row(verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RoundMark(Mark.Sun,CoralInk)
                Text("${clockText(peak.hour*60)} — ${clockText((peak.hour+1)%24*60)}",fontSize = 25.sp,
                    fontWeight = FontWeight.Bold,color = BlueInk)
            }
            Text("该时段平均精力 ${(100*peak.ratio).roundToInt()}% · ${peak.samples} 天有样本",
                color = Sub, fontSize = 13.sp)
            var selected by rememberSaveable(window,peak.hour) { mutableIntStateOf(peak.hour) }
            Row(Modifier.fillMaxWidth().height(88.dp), verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                report.hours.forEach { hour ->
                    val tint = when {
                        hour.hour == selected -> Pink
                        hour.samples == 0 -> Border
                        else -> Blue.copy(.68f)
                    }
                    val portion by animateFloatAsState(hour.ratio.toFloat(),spring(.82f,360f),label="时段精力")
                    val note = "${hour.hour} 时，" + if (hour.samples == 0) "无记录" else "精力 ${(hour.ratio*100).roundToInt()}%"
                    Box(Modifier.weight(1f).fillMaxHeight().semantics { contentDescription = note }
                        .clickable { selected = hour.hour },contentAlignment = Alignment.BottomCenter) {
                        Box(Modifier.fillMaxWidth().fillMaxHeight(portion.coerceIn(.04f,1f))
                            .background(Brush.verticalGradient(listOf(tint,tint.copy(alpha=.35f))),CircleShape))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf("00","06","12","18","24").forEach { Text(it, fontSize = 11.sp, color = Sub) }
            }
            val chosen = report.hours[selected]
            Text("${clockText(selected*60)} 时段 · " + (if (chosen.samples == 0) "无记录" else
                "${(chosen.ratio*100).roundToInt()}% · ${chosen.samples} 天"), fontSize = 13.sp, color = Blue)
            Text("按活动开始小时计算前后精力占上限的均值，同一小时每天等权。优先比较至少有两天样本的时段，空白时段不参与。", fontSize = 12.sp, color = Sub)
        }
    }
    Panel(glass = true) {
        SectionTitle("精力刺客榜", "按实际扣血")
        if (report.drains.isEmpty()) Text("还没有产生消耗的活动。", color = Sub, fontSize = 14.sp)
        report.drains.forEachIndexed { i, item ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("0${i+1}", color = Pink, fontWeight = FontWeight.Bold)
                Text(item.name, Modifier.weight(1f).padding(horizontal = 9.dp), fontSize = 15.sp)
                Text("−${number(item.points)}", color = NightPink, fontWeight = FontWeight.Bold)
            }
            Box(Modifier.fillMaxWidth().height(7.dp).background(Blush,CircleShape)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth((item.points/report.drains.first().points).toFloat())
                    .background(Brush.horizontalGradient(listOf(Pink, NightPink)), CircleShape))
            }
            Text("${item.count} 笔 · ${minuteLabel(item.minutes)}", fontSize = 12.sp, color = Sub)
        }
        HorizontalDivider(color = Border)
        SectionTitle("回血效率最高")
        val recovery = report.recovery
        if (recovery == null) Text("还没有实际回血的记录。主睡眠只决定上限。", color = Sub, fontSize = 13.sp)
        else {
            Text(recovery.name, color = Green, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text("每 30 分钟约 +${number(recovery.perHalfHour)} 点 · ${recovery.count} 笔", color = Sub, fontSize = 13.sp)
            Text("已按记录时长折算，达到精力上限后的溢出不计入。", color = Sub, fontSize = 12.sp)
        }
    }
    BadgeWall(vm)
    Text(MEDICAL_NOTE, color = Sub, fontSize = 12.sp)
}

@Composable
internal fun BadgeWall(vm: LedgerViewModel) {
    val unlocked by remember { vm.ledger.db.journal().watchBadges() }.collectAsStateWithLifecycle(emptyList())
    var share by remember { mutableStateOf<ShareCard?>(null) }
    val dates = remember(unlocked) { unlocked.associate { it.code to it.unlockedAt.localTime().toLocalDate() } }
    Panel(glass = true) {
        SectionTitle("精力生存徽章", "${unlocked.size} / ${survivalBadges.size}")
        Text("点亮后可点按分享，解锁日期保存在本机。", color = Sub, fontSize = 12.sp)
        survivalBadges.chunked(2).forEachIndexed { row, group ->
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp), modifier = Modifier.height(IntrinsicSize.Max)) {
                group.forEachIndexed { col, badge ->
                    val index = row * 2 + col
                    val date = dates[badge.code]
                    val tint = if (date == null) TrackGray else if (col == 0) Blush else Sky
                    val accent = if (date == null) Sub else if (col == 0) NightPink else Color(0xFF06729B)
                    val cell = Modifier.weight(1f).fillMaxHeight().clip(CardShape).background(tint)
                    val click = if (date == null) Modifier else Modifier.clickable(onClickLabel = "分享徽章") {
                        share = badgeCard(index, date)
                    }
                    Column(cell.then(click).padding(11.dp),verticalArrangement = Arrangement.spacedBy(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Canvas(Modifier.size(65.dp).clip(CircleShape).glint(date)) {
                            drawMedal(drawContext.canvas.nativeCanvas,center.x,center.y,size.minDimension/2,index,date!=null)
                        }
                        Text(badge.name, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Text(badge.goal,fontSize=12.sp,lineHeight=17.sp,color=Sub,
                            textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                        Spacer(Modifier.weight(1f))
                        Text(if (date == null) "未解锁" else "$date  ›", color = accent, fontSize = 11.sp)
                    }
                }
            }
        }
    }
    share?.let { SharePanel(it) { share = null } }
}
