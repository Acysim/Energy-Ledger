package com.energy.ledger.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.toSize
import kotlin.math.roundToInt

internal data class GuideAnchor(val bounds: Rect, val visible: Rect, val scroll: ScrollState?)

internal class GuideAnchors {
    val targets = mutableStateMapOf<GuideTargetId, GuideAnchor>()
    var dockTop by mutableFloatStateOf(Float.POSITIVE_INFINITY)
}

internal val LocalGuideAnchors = compositionLocalOf<GuideAnchors?> { null }

/** Both the final step and its caller can be Mine. Give their viewports separate layout nodes
 * so Compose cannot reuse the scrolled tour's clip layers when restoring the ordinary page. */
@Composable
internal fun GuidePageHost(anchors: GuideAnchors?, content: @Composable () -> Unit) {
    key(anchors != null) {
        CompositionLocalProvider(LocalGuideAnchors provides anchors, content = content)
    }
}

/** Register only for the lifetime of the tour. A clipped rect alone loses the distance to offscreen rows. */
@Composable
internal fun Modifier.guideTarget(id: GuideTargetId): Modifier {
    val anchors = LocalGuideAnchors.current ?: return this
    val scroll = LocalPageScroll.current
    DisposableEffect(anchors, id) {
        onDispose { anchors.targets.remove(id) }
    }
    return testTag("guide-target-$id").onGloballyPositioned { node ->
        if (node.isAttached) {
            anchors.targets[id] = GuideAnchor(Rect(node.positionInRoot(), node.size.toSize()),
                node.boundsInRoot(), scroll)
        }
    }
}

internal enum class GuideSide { ABOVE, BELOW, CENTER }
internal data class GuidePlacement(val side: GuideSide = GuideSide.CENTER, val hole: Rect? = null)

private fun Rect.usable() = isFinite && width > 0f && height > 0f

/** All coordinates are in root pixels. Reserve the dock for the target, but the bubble can cover it. */
internal fun guidePlacement(
    safe: Rect, target: Rect?, dockTop: Float, padding: Float, gap: Float, minCard: Float
): GuidePlacement {
    if (!safe.usable() || target == null || !target.usable()) return GuidePlacement()
    val hole = target.inflate(padding)
    if (hole.top < safe.top || hole.left < safe.left || hole.right > safe.right ||
        hole.bottom > minOf(dockTop, safe.bottom)) return GuidePlacement()
    val below = target.center.y <= safe.center.y
    val space = if (below) safe.bottom - hole.bottom else hole.top - safe.top
    if (space < minCard + gap) return GuidePlacement()
    return GuidePlacement(if (below) GuideSide.BELOW else GuideSide.ABOVE, hole)
}

/** Move the smallest distance that makes the entire control visible, including the halo.
 * On short screens leave a usable side for the card. Never oscillate on an oversized control. */
internal fun guideScrollDelta(
    safe: Rect, target: Rect, dockTop: Float, padding: Float, gap: Float, minCard: Float
): Int {
    if (!safe.usable() || !target.usable()) return 0
    val top = safe.top + padding + 1
    val bottom = minOf(dockTop, safe.bottom) - padding - 1
    if (target.height > bottom - top) return 0
    val y = target.top.coerceIn(top, bottom - target.height)
    val above = y - padding - safe.top
    val below = safe.bottom - (y + target.height + padding)
    val needed = minCard + gap
    val desired = when {
        maxOf(above, below) >= needed -> y
        safe.bottom - top - target.height - padding >= needed -> top
        else -> y
    }
    return (target.top - desired).roundToInt()
}
