package com.energy.ledger.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal fun levelSpring() = spring<Float>(dampingRatio = .86f, stiffness = 118f)

/** Track the platform "Remove animations" switch, including changes while the screen is open. */
@Composable
internal fun motionEnabled(): Boolean {
    val resolver = androidx.compose.ui.platform.LocalContext.current.contentResolver
    val key = android.provider.Settings.Global.ANIMATOR_DURATION_SCALE
    fun enabled() = android.animation.ValueAnimator.areAnimatorsEnabled() &&
        android.provider.Settings.Global.getFloat(resolver, key, 1f) != 0f
    var value by remember(resolver) { mutableStateOf(enabled()) }
    DisposableEffect(resolver) {
        val observer = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { value = enabled() }
        }
        resolver.registerContentObserver(android.provider.Settings.Global.getUriFor(key), false, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return value
}

@Composable
internal fun Modifier.pressDepth(source: MutableInteractionSource, down: Float = .963f): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) down else 1f,
        spring(dampingRatio = .73f, stiffness = if (pressed) 1250f else 620f), label = "按下反馈")
    return graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}

/** One moving glass surface for both the bottom bar and the segmented controls. */
@Composable
private fun Modifier.selectionLens(index: Int, count: Int, dock: Boolean = false): Modifier {
    if (index !in 0 until count) return this
    val position = animateFloatAsState(index.toFloat(), spring(.78f, 490f), label = "选中位置")
    return drawWithCache {
        val gap = (if (dock) 2 else 1).dp.toPx()
        val lane = size.width / count
        val radius = CornerRadius((if (dock) 22 else 13).dp.toPx())
        val fill = Brush.verticalGradient(if (dock)
            listOf(Color(0xFFFFEBF2), Color(0xFFFFF2F7)) else listOf(Color.White, Color(0xFFFEFDFF)))
        val shadow = Color(0x115B608C)
        val lensSize = Size((lane - gap*2).coerceAtLeast(0f), size.height)
        val edge = Stroke(1.dp.toPx())
        val drop = 1.5.dp.toPx()
        onDrawBehind {
            val slot = if (layoutDirection == LayoutDirection.Rtl) count-1 - position.value else position.value
            val left = (slot*lane + gap).coerceIn(0f, size.width - lensSize.width)
            if (!dock) drawRoundRect(shadow, Offset(left,drop),lensSize,radius)
            drawRoundRect(fill,Offset(left,0f),lensSize,radius)
            drawRoundRect(Color.White.copy(.85f),Offset(left,0f),lensSize,radius,style=edge)
        }
    }
}

@Composable
internal fun Segments(items: List<String>, index: Int, onPick: (Int) -> Unit) {
    val touch = LocalHapticFeedback.current
    val shape = RoundedCornerShape(17.dp)
    Row(Modifier.fillMaxWidth().clip(shape)
        .background(Brush.horizontalGradient(listOf(Color(0xFFF3EDF4),Color(0xFFEAF2FB))))
        .border(1.dp, Color.White.copy(.62f), shape).padding(4.dp)
        .selectionLens(index,items.size).selectableGroup().height(IntrinsicSize.Min)) {
        items.forEachIndexed { i, text ->
            val active = index == i
            val color by animateColorAsState(if (active) CoralInk else Sub, tween(180), label = "分段文字")
            val source = remember { MutableInteractionSource() }
            Box(Modifier.weight(1f).fillMaxHeight().heightIn(min=40.dp).pressDepth(source)
                .selectable(active, interactionSource=source, indication=null, role=Role.Tab) {
                    if (!active) touch.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onPick(i)
                }.padding(horizontal=3.dp,vertical=6.dp), contentAlignment = Alignment.Center) {
                Text(text, color = color, fontSize = 14.sp, lineHeight = 19.sp, textAlign = TextAlign.Center,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
            }
        }
    }
}

@Composable
internal fun LedgerDock(titles: List<String>, icons: List<ImageVector>, selected: Int, change: (Int) -> Unit) {
    val touch = LocalHapticFeedback.current
    Row(Modifier.fillMaxWidth().padding(5.dp).selectionLens(selected,titles.size,true)
        .selectableGroup().height(IntrinsicSize.Min)) {
        titles.forEachIndexed { i,title ->
            val active = i == selected
            val source = remember { MutableInteractionSource() }
            val color by animateColorAsState(if (active) CoralInk else Sub,tween(190),label="导航文字")
            val size = animateFloatAsState(if (active) 1.06f else .96f,spring(.64f,480f),label="导航图标")
            Column(Modifier.weight(1f).fillMaxHeight().heightIn(min=54.dp).pressDepth(source,.92f)
                .selectable(active,interactionSource=source,indication=null,role=Role.Tab) {
                    if (!active) touch.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    change(i)
                }.padding(vertical=5.dp),horizontalAlignment=Alignment.CenterHorizontally,
                verticalArrangement=Arrangement.spacedBy(2.dp,Alignment.CenterVertically)) {
                Icon(icons[i],null,Modifier.size(23.dp).graphicsLayer {
                    scaleX = size.value; scaleY = size.value
                },tint=if (active) NightPink else Sub)
                Text(title,color=color,fontSize=12.sp,lineHeight=16.sp,
                    fontWeight=if (active) FontWeight.Bold else FontWeight.Medium)
            }
        }
    }
}

/** A single highlight when a value changes. The caller clips to the component silhouette. */
@Composable
internal fun Modifier.glint(event: Any?, initial: Boolean = false): Modifier {
    val sweep = remember { Animatable(1f) }
    var previous by remember { mutableStateOf(event) }
    LaunchedEffect(event) {
        val changed = previous != event
        previous = event
        if (changed || initial) {
            sweep.snapTo(0f)
            sweep.animateTo(1f, tween(620,easing=FastOutSlowInEasing))
        }
    }
    return drawWithContent {
        drawContent()
        val fraction = sweep.value
        if (fraction in 0f..<1f) {
            val x = (fraction * 1.9f - .45f) * size.width
            val width = size.width * .27f
            drawRect(Brush.linearGradient(listOf(Color.Transparent,Color.White.copy(.46f),Color.Transparent),
                Offset(x-width,0f), Offset(x+width,size.height*.26f)))
        }
    }
}
