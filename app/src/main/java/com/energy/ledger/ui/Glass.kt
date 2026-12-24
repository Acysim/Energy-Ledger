package com.energy.ledger.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.rememberCanvasBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow

internal val GlassRim = Brush.linearGradient(listOf(Color.White.copy(0.92f), Color(0x55DCE4EE)))
internal val SubtleGlassRim = Brush.linearGradient(listOf(Color.White.copy(0.75f), Color(0x38D5DFEB)))

internal val LiquidCardHighlight = Highlight(
    width = 0.75.dp,
    blurRadius = 0.5.dp,
    alpha = 0.9f,
    style = HighlightStyle.Default(intensity = 0.6f, angle = 45f, falloff = 1.2f)
)

internal val LiquidCardShadow = Shadow(
    radius = 16.dp,
    offset = DpOffset(0.dp, 5.dp),
    color = Color(0x18517185)
)

internal val LiquidSoftShadow = Shadow(
    radius = 10.dp,
    offset = DpOffset(0.dp, 3.dp),
    color = Color(0x12517185)
)

/** Ambient canvas backdrop shared with glass cards and controls inside the main window. */
val LocalCanvasBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/** Paints the soft pastel light field behind cards so lens refraction and vibrancy have depth. */
fun DrawScope.drawAmbientCanvas() {
    drawRect(CanvasBg)
    val pinkCenter = Offset(size.width * 0.12f, size.height * 0.02f)
    val pinkRadius = size.width * 0.9f
    drawCircle(
        Brush.radialGradient(listOf(Pink.copy(0.13f), Color.Transparent), pinkCenter, pinkRadius),
        pinkRadius,
        pinkCenter
    )
    val blueCenter = Offset(size.width * 0.96f, size.height * 0.26f)
    val blueRadius = size.width * 0.86f
    drawCircle(
        Brush.radialGradient(listOf(Blue.copy(0.12f), Color.Transparent), blueCenter, blueRadius),
        blueRadius,
        blueCenter
    )
    val sleepCenter = Offset(size.width * 0.16f, size.height * 0.64f)
    val sleepRadius = size.width * 0.78f
    drawCircle(
        Brush.radialGradient(listOf(SleepBlue.copy(0.09f), Color.Transparent), sleepCenter, sleepRadius),
        sleepRadius,
        sleepCenter
    )
    val warmCenter = Offset(size.width * 0.88f, size.height * 0.88f)
    val warmRadius = size.width * 0.72f
    drawCircle(
        Brush.radialGradient(listOf(Pink.copy(0.08f), Color.Transparent), warmCenter, warmRadius),
        warmRadius,
        warmCenter
    )
}

fun Modifier.ambientCanvas(): Modifier = drawBehind { drawAmbientCanvas() }

/**
 * Fallback backdrop for separate-window dialogs, bottom sheets, and previews so they never
 * sample stale Activity window coordinates.
 */
@Composable
fun rememberAmbientCanvasBackdrop(): Backdrop = rememberCanvasBackdrop { drawAmbientCanvas() }

@Composable
fun rememberActiveBackdrop(override: Backdrop? = null): Backdrop =
    override ?: LocalCanvasBackdrop.current ?: rememberAmbientCanvasBackdrop()

/** Scopes a clean window-local ambient backdrop for Compose Dialogs / ModalBottomSheets. */
@Composable
fun LiquidDialogSurfaceScope(content: @Composable () -> Unit) {
    val dialogBackdrop = rememberAmbientCanvasBackdrop()
    CompositionLocalProvider(LocalCanvasBackdrop provides dialogBackdrop, content = content)
}

/**
 * Real-time Liquid Glass modifier powered by Kyant0/AndroidLiquidGlass (`backdrop`).
 * - API 33+: vibrancy + blur + AGSL SDF lens refraction + directional specular highlight.
 * - API 31-32: hardware RenderEffect blur + vibrancy + highlight fallback.
 * - API 26-30: high-contrast frosted card fallback with soft shadow and specular rim.
 */
@Composable
fun Modifier.glass(
    shape: Shape = CardShape,
    tint: Color = Color.White,
    backdrop: Backdrop = rememberActiveBackdrop(),
    surfaceAlpha: Float = 0.68f,
    blurRadius: Dp = 14.dp,
    refractionHeight: Dp = 10.dp,
    refractionAmount: Dp = 16.dp,
    depthEffect: Boolean = false,
    chromaticAberration: Boolean = false,
    highlight: Highlight? = LiquidCardHighlight,
    shadow: Shadow? = LiquidCardShadow,
    innerShadow: InnerShadow? = null,
    borderBrush: Brush = SubtleGlassRim,
): Modifier {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        val fallbackAlpha = (surfaceAlpha + 0.16f).coerceIn(0.78f, 0.94f)
        return shadow(3.dp, shape, ambientColor = Color(0x22517185), spotColor = Color(0x29517185))
            .clip(shape)
            .background(tint.copy(alpha = fallbackAlpha))
            .border(1.dp, GlassRim, shape)
    }
    val hasTint = tint != Color.White
    return drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            vibrancy()
            if (blurRadius > 0.dp) blur(blurRadius.toPx())
            if (shape is CornerBasedShape && refractionHeight > 0.dp && refractionAmount > 0.dp) {
                lens(
                    refractionHeight = refractionHeight.toPx(),
                    refractionAmount = refractionAmount.toPx(),
                    depthEffect = depthEffect,
                    chromaticAberration = chromaticAberration
                )
            }
        },
        highlight = highlight?.let { { it } },
        shadow = shadow?.let { { it } },
        innerShadow = innerShadow?.let { { it } },
        onDrawSurface = {
            if (hasTint) {
                drawRect(tint.copy(alpha = 0.22f), blendMode = BlendMode.Hue)
            }
            drawRect(tint.copy(alpha = surfaceAlpha))
        }
    ).border(0.75.dp, borderBrush, shape)
}
