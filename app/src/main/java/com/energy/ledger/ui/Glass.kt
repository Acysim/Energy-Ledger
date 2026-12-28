package com.energy.ledger.ui

import android.os.Build
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.dp

internal val rim = Brush.linearGradient(listOf(Color.White, Color(0xB8FFFFFF), Color(0x967A9ACE).copy(.13f)))

fun Modifier.glass(shape: Shape = CardShape, tint: Color = Color.White) =
    shadow(5.dp, shape, ambientColor = Color(0x255579A3), spotColor = Color(0x24557098))
        .clip(shape).background(Brush.linearGradient(listOf(tint.copy(.96f), tint.copy(.78f))))
        .border(1.dp, rim, shape)

fun Modifier.ambientCanvas() = background(CanvasBg).drawBehind {
    drawCircle(Brush.radialGradient(listOf(Pink.copy(.18f), Color.Transparent),
        Offset(size.width * .14f, 0f), size.width * .85f), size.width * .85f, Offset(size.width * .14f, 0f))
    val center = Offset(size.width, size.height * .27f)
    drawCircle(Brush.radialGradient(listOf(Blue.copy(.125f), Color.Transparent),
        center, size.width * .82f), size.width * .82f, center)
}

// Capture the viewport, never the whole scrollable column or the floating controls themselves.
fun Modifier.recordViewport(layer: GraphicsLayer) = if (Build.VERSION.SDK_INT < 31) this else drawWithContent {
    layer.record { this@drawWithContent.drawContent() }
    drawLayer(layer)
}

@Composable
fun FrostedBar(viewport: GraphicsLayer, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(26.dp)
    // Fade the reading surface under the floating dock, including the gap above system keys.
    val fade = remember { Brush.verticalGradient(0f to CanvasBg.copy(alpha = 0f),
        .35f to CanvasBg.copy(alpha = .75f), .8f to CanvasBg) }
    Box(Modifier.fillMaxWidth().background(fade).navigationBarsPadding()
        .padding(horizontal = 12.dp, vertical = 6.dp)) {
        Box(Modifier.shadow(6.dp, shape, ambientColor = Sub.copy(.17f), spotColor = Sub.copy(.2f)).clip(shape)) {
            if (Build.VERSION.SDK_INT >= 31) {
                val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                Box(Modifier.matchParentSize().blur(16.dp).drawBehind {
                    translate(-12.dp.toPx(), size.height + (bottom + 6.dp).toPx() - viewport.size.height) {
                        drawLayer(viewport)
                    }
                })
            }
            Box(Modifier.background(Color.White.copy(.95f)).border(1.dp, rim, shape)) { content() }
        }
    }
}
