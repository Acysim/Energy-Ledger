package com.energy.ledger.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.energy.ledger.data.*

@Composable
internal fun ChannelCard(data: ChannelReport, period: String) {
    if (data.entries == 0) return
    val list = data.channels
    val colors = listOf(CoralInk, BlueInk, MintInk)
    val tints = listOf(Blush, Sky, Mint)
    val max = list.maxOf { maxOf(it.drain, it.restored) }.coerceAtLeast(.01)
    val shape = RoundedCornerShape(17.dp)
    var selected by rememberSaveable(period) { mutableIntStateOf(-1) }
    val picked = if (selected in list.indices) selected else list.indices.maxBy { list[it].drain }
    val item = list[picked]
    Panel(glass = true) {
        SectionTitle("精力花在哪", "$period · ${data.entries} 笔")
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            list.forEachIndexed { i, part ->
                val chosen = picked == i
                val tint by animateColorAsState(if (chosen) tints[i] else Color.White.copy(.68f), label = "收支底色")
                Column(Modifier.weight(1f).clip(shape).background(tint)
                    .border(1.dp, if (chosen) colors[i].copy(.38f) else TrackGray, shape)
                    .selectable(chosen, role = Role.Tab) { selected = i }
                    .padding(horizontal = 9.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(part.name, color = colors[i], fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    ChannelBar(part.drain, max, "−", CoralInk, Pink)
                    ChannelBar(part.restored, max, "+", MintInk, Green)
                }
            }
        }
        Column(Modifier.fillMaxWidth().clip(shape).background(tints[picked].copy(.74f)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${item.name}净变化", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text((if (item.net > 0) "+" else "") + number(item.net), color = colors[picked],
                    fontSize = 21.sp, fontWeight = FontWeight.ExtraBold)
            }
            ChannelSource("主要消耗", item.largestCost, CoralInk)
            ChannelSource("主要恢复", item.largestGain, MintInk)
        }
        Text("按活动入账时的权重拆分，只统计实际扣除和恢复的点数。主睡眠只影响上限。", color = Sub,
            fontSize = 12.sp, lineHeight = 18.sp)
    }
}

@Composable
private fun ChannelBar(points: Double, max: Double, sign: String, ink: Color, color: Color) {
    val width by animateFloatAsState((points / max).toFloat().coerceIn(0f,1f), label = "分项收支")
    Text((if (points > 0.0) sign else "") + number(points), color = ink, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    Box(Modifier.fillMaxWidth().height(5.dp).background(TrackGray, CircleShape)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(width).background(color, CircleShape))
    }
}

@Composable
private fun ChannelSource(title: String, top: Contribution?, ink: Color) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, fontSize = 13.sp, color = Sub)
        Text(top?.label ?: "暂无", Modifier.weight(1f), fontSize = 14.sp, color = Ink)
        if (top != null) Text("${number(top.amount)} 点", color = ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}
