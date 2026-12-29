package com.energy.ledger.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class GuideCopy(val icon: Mark, val title: String, val note: String)

private fun GuideTargetId.copyForGuide() = when (this) {
    GuideTargetId.ENERGY -> GuideCopy(Mark.Bolt, "今天还有多少精力？",
        "左边是剩余精力和今日上限，睡眠影响上限。点能量舱切换读数，往下看一天的变化曲线。")
    GuideTargetId.QUICK -> GuideCopy(Mark.Clock, "两步记一笔",
        "选一项活动，调好时长，再点符合当时感受的那一档。记错了，5 秒内可以撤销。")
    GuideTargetId.RHYTHM -> GuideCopy(Mark.Trend, "看看时间花在哪儿",
        "开启自动采集后，点这里看应用和网页时长。游戏和前台操作默认优先，后台听歌不会重复入账。")
    GuideTargetId.HEALTH -> GuideCopy(Mark.Pulse, "手表和手机只记一份",
        "在健康连接中允许手表应用写入、精力账本读取。默认优先用手表或手环的数据，缺少时才用手机。")
    GuideTargetId.RULES -> GuideCopy(Mark.Sliders, "自己决定扣血还是回血",
        "点「自动采集与规则」开启需要的项目。在「App 规则管理」里，能改每小时点数，也能忽略某个应用或站点。")
    GuideTargetId.REPLAY -> GuideCopy(Mark.Book, "想再看，回到这里",
        "在「我的」点「使用教程与功能指南」，就能重新走一遍。重看不会改动账本或再次弹出权限引导。")
}

@Composable
internal fun SpotlightTour(step: GuideTargetId, anchors: GuideAnchors, guide: GuideSession) {
    BackHandler { guide.back() }
    val density = LocalDensity.current
    val padding = with(density) { 7.dp.toPx() }
    val gap = with(density) { 16.dp.toPx() }
    val minCard = with(density) { 164.dp.toPx() }
    var root by remember { mutableStateOf(Offset.Zero) }
    var safe by remember { mutableStateOf(Rect.Zero) }
    val anchor = anchors.targets[step]
    val dockTop = anchors.dockTop
    val scroll = anchor?.scroll
    val maxScroll = scroll?.maxValue
    LaunchedEffect(step, anchor, safe, dockTop, maxScroll, density) {
        if (anchor == null || scroll == null || maxScroll == null || maxScroll == Int.MAX_VALUE) return@LaunchedEffect
        val delta = guideScrollDelta(safe, anchor.bounds, dockTop, padding, gap, minCard)
        val offset = (scroll.value + delta).coerceIn(0, maxScroll)
        if (offset != scroll.value) scroll.scrollTo(offset)
    }
    // A missing, clipped or changing target always leaves a fully operable centered card.
    val target = anchor?.bounds?.takeIf {
        anchor.visible.width >= it.width - 1 && anchor.visible.height >= it.height - 1
    }
    val placement = guidePlacement(safe, target, dockTop, padding, gap, minCard)
    val hole = placement.hole
    Box(Modifier.fillMaxSize().onGloballyPositioned { root = it.positionInRoot() }
        .testTag("guide-overlay")) {
        // Scrim and buttons are siblings. Even inside the transparent hole the scrim owns the hit.
        Canvas(Modifier.matchParentSize().pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent().changes.forEach { it.consume() }
            }
        }) {
            val dim = Color(0xAD151B30)
            if (hole == null) {
                drawRect(dim)
            } else {
                val cutout = Path().apply {
                    addRoundRect(RoundRect(hole.translate(-root), CornerRadius(24.dp.toPx())))
                }
                val full = Path().apply { addRect(Rect(Offset.Zero, size)) }
                drawPath(Path.combine(PathOperation.Difference, full, cutout), dim)
                drawPath(cutout, Pink.copy(alpha = .36f), style = Stroke(5.dp.toPx()))
                drawPath(cutout, Color.White, style = Stroke(1.5.dp.toPx()))
            }
        }
        Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().displayCutoutPadding().imePadding()) {
            val below = placement.side == GuideSide.BELOW
            val above = placement.side == GuideSide.ABOVE
            val top = if (below && hole != null) with(density) { (hole.bottom - safe.top + gap).toDp() } else 10.dp
            val bottom = if (above && hole != null) with(density) { (safe.bottom - hole.top + gap).toDp() } else 10.dp
            Box(Modifier.fillMaxSize().onGloballyPositioned { safe = it.boundsInRoot() }
                .padding(horizontal = 14.dp).padding(top = top, bottom = bottom),
                contentAlignment = when (placement.side) {
                    GuideSide.ABOVE -> Alignment.BottomCenter
                    GuideSide.BELOW -> Alignment.TopCenter
                    GuideSide.CENTER -> Alignment.Center
                }) {
                key(step) { GuideCard(step, placement.side, guide) }
            }
        }
    }
}

@Composable
private fun GuideCard(step: GuideTargetId, side: GuideSide, guide: GuideSession) {
    val copy = step.copyForGuide()
    val count = GuideTargetId.entries.size
    val number = step.ordinal + 1
    val shape = RoundedCornerShape(23.dp)
    BoxWithConstraints(Modifier.widthIn(max = 416.dp).fillMaxWidth()) {
        val compact = maxHeight < 204.dp || maxWidth < 308.dp
        val inset = if (compact) 10.dp else 16.dp
        val fontScale = LocalDensity.current.fontScale
        val buttonSize = minOf(14f, ((maxWidth - inset * 2).value / 10.5f) / fontScale).sp
        val surface = Brush.linearGradient(listOf(Color(0xFFFFF9FC), Color.White, Color(0xFFF1F9FF)))
        Column(Modifier.fillMaxWidth().testTag("guide-card-$side")
            .semantics { paneTitle = "使用引导，第 $number 步，共 $count 步"; liveRegion = LiveRegionMode.Polite }
            .background(surface, shape).border(1.dp, rim, shape).padding(horizontal = inset, vertical = 10.dp)) {
            // Keep the actions pinned even when a large system type size requires scrolling the text.
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                Row(Modifier.fillMaxWidth().padding(top = if (compact) 0.dp else 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!compact) RoundMark(copy.icon, CoralInk, Modifier.size(33.dp))
                    Text(copy.title, Modifier.weight(1f).semantics { heading() }, fontWeight = FontWeight.Bold,
                        fontSize = if (compact) 16.sp else 18.sp, lineHeight = 23.sp, color = Ink)
                    Text("$number / $count", Modifier.background(Sky, CircleShape).padding(9.dp, 4.dp),
                        fontWeight = FontWeight.SemiBold, color = BlueInk, fontSize = 12.sp, lineHeight = 16.sp)
                }
                Text(copy.note, Modifier.padding(vertical = if (compact) 6.dp else 10.dp),
                    fontSize = 14.sp, lineHeight = 21.sp, color = Color(0xFF495168))
                Row(Modifier.fillMaxWidth().padding(bottom = 5.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    repeat(count) { i ->
                        Box(Modifier.weight(1f).height(3.dp).clip(CircleShape)
                            .background(if (i < number) Pink else Border))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(guide::skip, Modifier.weight(.76f), contentPadding = PaddingValues(0.dp)) {
                    Text("跳过", fontSize = buttonSize, color = Sub)
                }
                if (number > 1) {
                    TextButton(guide::previous, Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) {
                        Text("上一步", fontSize = buttonSize, color = BlueInk)
                    }
                } else Spacer(Modifier.weight(1f))
                Button(guide::next, Modifier.weight(1.23f), contentPadding = PaddingValues(0.dp)) {
                    Text(if (number == count) "完成" else "下一步",
                        fontSize = buttonSize, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
