package com.energy.ledger.ui

import androidx.compose.animation.core.*
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.energy.ledger.data.Activity
import com.energy.ledger.data.DailyState
import com.energy.ledger.data.HealthSnapshot
import kotlin.math.*

internal data class DialInk(val from: Color, val to: Color, val text: Color)

internal fun dialInk(fraction: Float, restoring: Boolean = false) = when {
    restoring -> DialInk(Color(0xFF12B697), Color(0xFF70DBC2), Color(0xFF126450))
    fraction >= .70f -> DialInk(Color(0xFFFA6994), Color(0xFFFFA567), Color(0xFFAE345A))
    fraction >= .30f -> DialInk(Color(0xFF20A7E7), Color(0xFF4DD4BA), Color(0xFF08628F))
    else -> DialInk(Color(0xFFFFAC34), Color(0xFFFA536B), Color(0xFFAB3D29))
}

internal fun energyWord(value: Float) = when {
    value >= .95f -> "满血"
    value >= .70f -> "充沛"
    value >= .30f -> "稳态"
    value >= .15f -> "偏低"
    else -> "告急"
}

private val directions = List(24) { index ->
    val angle = ((index + .5) * 2 / 24 - .5) * PI
    Offset(cos(angle).toFloat(), sin(angle).toFloat())
}

/** One dial renderer for the live Canvas and the static RemoteViews bitmap. */
internal fun DrawScope.drawEnergyCell(level: Float, phase: Float, ink: DialInk) {
    val value = level.coerceIn(0f, 1f)
    val d = size.minDimension
    val c = center
    val band = (d * .085f).coerceAtMost(10.dp.toPx())
    val radius = d * .385f
    val core = radius - band * .5f - d * .017f
    val track = Color(0xFF657994)
    directions.forEachIndexed { index, direction ->
        val amount = (value * 24 - index).coerceIn(0f, 1f)
        val tone = lerp(ink.from, ink.to, index / 23f)
        drawLine(lerp(track.copy(.12f), tone.copy(.69f), amount), c + direction * (d * .457f),
            c + direction * (d * .488f), d * .013f, StrokeCap.Round)
    }
    val bounds = c - Offset(radius, radius)
    val diameter = Size(radius * 2, radius * 2)
    drawCircle(track.copy(.092f), radius, style = Stroke(band))
    if (value > .0001f) {
        val brush = Brush.linearGradient(listOf(ink.from, ink.to),
            c + Offset(-radius * .48f, -radius), c + Offset(radius, radius * .78f))
        drawArc(brush, -90f, value * 360f, false, bounds, diameter, alpha = .16f,
            style = Stroke(band * 1.39f, cap = StrokeCap.Round))
        drawArc(brush, -90f, value * 360f, false, bounds, diameter,
            style = Stroke(band, cap = StrokeCap.Round))
    }

    drawCircle(Color.White.copy(.79f), core)
    clipPath(Path().apply { addOval(Rect(c, core)) }) {
        val x = c.x - core
        val y = c.y + core * (1 - 2 * value)
        val amp = core * .135f * (min(value, 1 - value) * 9).coerceIn(0f, 1f)
        fun wave(a: Float, b: Float, brush: Brush) {
            val water = Path().apply {
                moveTo(x, y + b)
                cubicTo(x + core * .74f, y + a, x + core * 1.32f, y - a, x + core * 2, y - b)
                lineTo(x + 2 * core, c.y + core)
                lineTo(x, c.y + core)
                close()
            }
            drawPath(water, brush)
        }
        wave(amp * cos(phase), -amp * sin(phase), Brush.horizontalGradient(listOf(
            ink.to.copy(.17f), ink.from.copy(.15f))))
        wave(-amp * sin(phase + 1.2f), amp * cos(phase + .5f), Brush.verticalGradient(
            listOf(ink.from.copy(.085f), ink.to.copy(.27f)), y - amp, y + core * 1.65f))
        drawCircle(Brush.radialGradient(listOf(Color.White.copy(.73f), Color.Transparent),
            c - Offset(core * .32f, core * .58f), core * .88f), core)
    }
    drawArc(Color.White.copy(.95f), 202f, 138f, false, c - Offset(core, core),
        Size(core * 2, core * 2), style = Stroke(1.dp.toPx(), cap = StrokeCap.Round))
}

private fun dialCopy(mode: Int, level: Float, cap: Double, health: HealthSnapshot?, restingStable: Boolean): Pair<String, String> {
    val hours = health?.sleepMin?.let { number(it / 60.0) + "h" }
    val steps = health?.steps?.let { "$it 步" }
    return when (mode) {
        1 -> {
            val headroom = (level - .30f) * cap
            val sign = if (headroom >= 0) "+" else "−"
            number(level * 100.0) + "%" to "30%线 $sign${number(abs(headroom))}"
        }
        2 -> when {
            hours != null -> hours to (steps ?: "睡眠时长")
            steps != null -> number(requireNotNull(health.steps).toDouble()) to "今日步数"
            health?.restingBpm != null -> "${health.restingBpm}" to "静息心率"
            else -> "暂无" to "健康记录"
        }
        else -> energyWord(level) to when {
            hours != null -> "睡 $hours"
            restingStable -> "心率稳"
            level >= .95f -> "状态极佳"
            level >= .70f -> "适合专注"
            level >= .30f -> "节奏刚好"
            level >= .15f -> "建议回血"
            else -> "休息一下"
        }
    }
}

@Composable
internal fun EnergyOrb(fraction: Float, modifier: Modifier = Modifier, restoring: Boolean = false,
                       health: HealthSnapshot? = null, cap: Double = 100.0, restingStable: Boolean = false) {
    val target = fraction.coerceIn(0f, 1f)
    val motion = motionEnabled()
    val level = animateFloatAsState(target, if (motion) levelSpring() else snap(), label = "液面")
    val phase = if (motion && target > 0f && target < 1f) {
        rememberInfiniteTransition(label = "波纹").animateFloat(0f, (2 * PI).toFloat(),
            infiniteRepeatable(tween(6900, easing = LinearEasing)), label = "双层柔波")
    } else null
    val palette = dialInk(target, restoring)
    val from by animateColorAsState(palette.from, if (motion) tween(400) else snap(), label = "能量色")
    val to by animateColorAsState(palette.to, if (motion) tween(400) else snap(), label = "尾色")
    val haptic = LocalHapticFeedback.current
    val source = remember { MutableInteractionSource() }
    var mode by rememberSaveable { mutableIntStateOf(0) }
    val copy = if (restoring) "回血中" to "${(target * 100).roundToInt()}%"
        else dialCopy(mode, target, cap, health, restingStable)
    val interaction = if (restoring) Modifier else Modifier.pressDepth(source).clip(CircleShape)
        .clickable(source, indication = null, role = Role.Button, onClickLabel = "切换精力视图") {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            mode = (mode + 1) % 3
        }
    BoxWithConstraints(modifier.then(interaction).semantics(mergeDescendants = true) {
        contentDescription = if (restoring) "回血计时进度" else "精力能量舱"
        stateDescription = "${copy.first}，${copy.second}"
        progressBarRangeInfo = ProgressBarRangeInfo(target, 0f..1f)
    }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawEnergyCell(level.value, phase?.value ?: .3f, DialInk(from, to, palette.text))
        }
        val diameter = maxWidth.value / LocalDensity.current.fontScale
        Crossfade(mode, animationSpec = if (motion) tween(180) else snap(), label = "舱内信息") { page ->
            val (title, hint) = if (restoring) copy else dialCopy(page, target, cap, health, restingStable)
            val titleSize = diameter * when {
                restoring -> .159f
                title.length >= 6 -> .148f
                title.length >= 4 -> .165f
                else -> .188f
            }
            val hintSize = diameter * when {
                hint.length >= 10 -> .081f
                hint.length >= 8 -> .089f
                else -> .099f
            }
            Column(Modifier.clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(title, color = palette.text, fontSize = titleSize.sp, lineHeight = (titleSize * 1.26f).sp,
                    fontWeight = FontWeight.Bold, maxLines = 1)
                Text(hint, color = Color(0xFF505F71), fontSize = hintSize.sp,
                    lineHeight = (hintSize * 1.44f).sp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
        }
    }
}

@Composable
internal fun EnergyOverview(day: DailyState, count: Int, health: HealthSnapshot? = null,
                            restingStable: Boolean = false, footer: @Composable () -> Unit) {
    val value = day.predictedEndEnergy
    val cap = day.maxEnergy
    val level = (value / cap).toFloat().coerceIn(0f, 1f)
    val net = day.totalRestore - day.totalDrain
    val shape = RoundedCornerShape(26.dp)
    Column(Modifier.fillMaxWidth().shadow(7.dp, shape, ambientColor = Blue.copy(.16f), spotColor = Ink.copy(.12f))
        .clip(shape).background(Brush.linearGradient(listOf(Color(0xFFFFFBFD), Color(0xFFFFF6F9), Color(0xFFF0FAFF))))
        .border(1.dp, rim, shape).padding(horizontal = 13.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth().guideTarget(GuideTargetId.ENERGY)) {
            val narrow = maxWidth < 292.dp
            val scale = LocalDensity.current.fontScale
            val orb = if (narrow) 104.dp else 116.dp
            val available = (maxWidth - orb).value - 10
            val font = min(if (narrow) 39f else 46f, available / (if (cap % 1.0 == 0.0) 3.45f else 3.93f)) / scale
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(start = if (narrow) 3.dp else 7.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Symbol(Mark.Bolt, NightPink, Modifier.size(16.dp))
                        Text("剩余精力", fontSize = 14.sp, lineHeight = 19.sp, color = Ink, fontWeight = FontWeight.SemiBold)
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        key(day.logicalDate) {
                            val reading by animateFloatAsState(value.toFloat(), tween(420), label = "当前余额")
                            Text(number(reading.toDouble()), Modifier.alignByBaseline(), fontSize = font.sp,
                                lineHeight = (font * 1.17f).sp, maxLines = 1, fontWeight = FontWeight.ExtraBold,
                                color = Color(0xFFE74779))
                        }
                        Text(" / " + number(cap), Modifier.alignByBaseline(), fontSize = (font * .40f).sp,
                            color = Sub, maxLines = 1, fontWeight = FontWeight.Medium)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(6.dp).background(dialInk(level).from, CircleShape))
                        Text(if (count == 0) "等待第一笔" else "已记录 $count 笔",
                            color = Sub, fontSize = 12.sp, lineHeight = 18.sp)
                    }
                }
                key(day.logicalDate) { EnergyOrb(level, Modifier.size(orb), health = health, cap = cap, restingStable = restingStable) }
            }
        }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp)).background(Color.White.copy(.76f))
            .border(1.dp, Color.White.copy(.92f), RoundedCornerShape(17.dp)).padding(vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically) {
            listOf(Triple("消耗", number(day.totalDrain), CoralInk), Triple("恢复", number(day.totalRestore), MintInk),
                Triple("净结余", (if (net > 0) "+" else "") + number(net), Ink)).forEachIndexed { index, (label, amount, tint) ->
                if (index != 0) Box(Modifier.width(1.dp).height(25.dp).background(Border))
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(label, color = Sub, fontSize = 11.sp, lineHeight = 16.sp)
                    Text(amount, color = tint, fontWeight = FontWeight.Bold, fontSize = 17.sp, lineHeight = 21.sp)
                }
            }
        }
        footer()
    }
}
@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun ActivityTile(item: Activity, selected: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true,
                          edit: (() -> Unit)? = null, choose: () -> Unit) {
    val drain = item.defaultPolarity == "drain"
    val accent = if (drain) CoralInk else MintInk
    val color = if (drain) Blush else Mint
    val source = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(16.dp)
    val progress by animateFloatAsState(if (selected) 1f else 0f,spring(.86f,580f),label="活动选择")
    val fill = androidx.compose.ui.graphics.lerp(color,accent.copy(.135f),progress)
    Column(modifier.pressDepth(source).clip(shape)
        .background(Brush.linearGradient(listOf(fill,fill.copy(alpha=fill.alpha*.64f))))
        .border(1.dp,accent.copy(.045f+.66f*progress),shape)
        .combinedClickable(interactionSource=source,indication=null,enabled=enabled,role=Role.Button,
            onLongClickLabel=if (edit==null) null else "编辑活动",onLongClick=edit,onClick=choose)
        .semantics { this.selected = selected }.padding(horizontal=4.dp,vertical=9.dp),
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(4.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center) {
            val tight = maxWidth < 86.dp && item.name.length > 3
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(if (tight) 2.dp else 4.dp)) {
                Symbol(if (selected) Mark.Check else activityMark(item.code,drain),accent,Modifier.size(if (tight) 14.dp else 16.dp))
                Text(item.name,fontWeight=FontWeight.SemiBold,fontSize=if (tight) 12.sp else 13.sp,lineHeight=18.sp,color=Ink,
                    maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
        Text("${item.defaultDurationMin} 分钟",fontSize=11.sp,lineHeight=15.sp,color=Sub)
    }
}
