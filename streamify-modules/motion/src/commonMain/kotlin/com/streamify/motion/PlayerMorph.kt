package com.streamify.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import kotlinx.coroutines.launch

/**
 * Continuous morph anchors for MiniPlayer <-> NowPlaying transitions.
 */
enum class PlayerMorphAnchor {
    Collapsed,
    Expanded,
}

/**
 * Continuous `0f..1f` interpolation helpers for MiniPlayer <-> NowPlaying morphs.
 */
object PlayerMorphMath {
    val MorphSpring = spring<Float>(
        dampingRatio = 0.88f,
        stiffness = 380f,
    )

    /**
     * Fades out MiniPlayer title/controls early (`0.00 -> 0.25`) so they never collide
     * with expanding album artwork.
     */
    fun miniChromeAlpha(progress: Float): Float =
        (1f - (progress / 0.25f).coerceIn(0f, 1f)).coerceIn(0f, 1f)

    /**
     * Fades in full NowPlaying controls (`0.35 -> 1.00`) once artwork expansion clears.
     */
    fun expandedChromeAlpha(progress: Float): Float =
        ((progress - 0.35f) / 0.65f).coerceIn(0f, 1f)

    /**
     * Continuously interpolates album artwork corner radius across the morph.
     */
    fun artCornerDp(
        progress: Float,
        collapsedDp: Dp = 8.dp,
        expandedDp: Dp = 16.dp,
    ): Dp = lerp(collapsedDp, expandedDp, progress.coerceIn(0f, 1f))
}

@Composable
fun rememberPlayerMorphState(
    initialAnchor: PlayerMorphAnchor = PlayerMorphAnchor.Collapsed,
): AnchoredDraggableState<PlayerMorphAnchor> = remember(initialAnchor) {
    AnchoredDraggableState(initialValue = initialAnchor)
}

/**
 * Attaches 1:1 vertical drag-up tracking to a collapsed MiniPlayer surface so swiping up
 * lifts the bar smoothly and triggers [onExpand] once past the commit threshold, or springs back.
 */
fun Modifier.swipeUpToExpand(
    enabled: Boolean = true,
    commitThresholdDp: Dp = 44.dp,
    onExpand: () -> Unit,
): Modifier = composed {
    if (!enabled) return@composed this

    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val offsetY = remember { Animatable(0f) }
    val thresholdPx = with(density) { commitThresholdDp.toPx() }

    this
        .pointerInput(enabled, thresholdPx) {
            detectVerticalDragGestures(
                onDragEnd = {
                    val draggedUp = -offsetY.value
                    scope.launch {
                        if (draggedUp >= thresholdPx) {
                            onExpand()
                        }
                        offsetY.animateTo(
                            targetValue = 0f,
                            animationSpec = spring(
                                dampingRatio = 0.88f,
                                stiffness = Spring.StiffnessMedium,
                            ),
                        )
                    }
                },
                onDragCancel = {
                    scope.launch {
                        offsetY.animateTo(
                            targetValue = 0f,
                            animationSpec = PlayerMorphMath.MorphSpring,
                        )
                    }
                },
                onVerticalDrag = { _, dragAmount ->
                    scope.launch {
                        // Only lift upward; apply gentle rubber resistance beyond threshold
                        val next = (offsetY.value + dragAmount).coerceIn(-thresholdPx * 1.4f, 0f)
                        offsetY.snapTo(next)
                    }
                },
            )
        }
        .graphicsLayer {
            translationY = offsetY.value
        }
}
