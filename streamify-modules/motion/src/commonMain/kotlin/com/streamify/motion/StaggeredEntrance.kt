package com.streamify.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay

/**
 * Computes the clamped stagger delay for an item at [index], capping at [maxStaggerIndex]
 * so long lists do not stall off-screen items.
 */
internal fun computeStaggerDelayMs(
    index: Int,
    staggerMs: Int = DEFAULT_STAGGER_MS,
    maxStaggerIndex: Int = DEFAULT_MAX_STAGGER_INDEX,
): Int = index.coerceIn(0, maxStaggerIndex) * staggerMs.coerceAtLeast(0)

class StaggeredEntranceState internal constructor(
    val entranceKey: Any?,
    val shouldAnimate: Boolean,
) {
    private val completedIndices = HashSet<Int>()

    fun isCompleted(index: Int): Boolean = completedIndices.contains(index)

    fun markCompleted(index: Int) {
        completedIndices.add(index)
    }
}

val LocalStaggeredEntranceState: ProvidableCompositionLocal<StaggeredEntranceState?> =
    staticCompositionLocalOf { null }

/**
 * Scopes serial item-entrance choreography for a screen or section.
 *
 * Pass `entranceKey = LocalNavEntranceInfo.current?.entryId` and
 * `shouldAnimate = LocalNavEntranceInfo.current?.shouldAnimateEntrance() ?: true`
 * so fresh forward/tab entries cascade in series while back-pops and scroll-backs stay instant.
 */
@Composable
fun StaggeredEntranceHost(
    entranceKey: Any? = Unit,
    shouldAnimate: Boolean = true,
    content: @Composable () -> Unit,
) {
    val state = remember(entranceKey, shouldAnimate) {
        StaggeredEntranceState(entranceKey = entranceKey, shouldAnimate = shouldAnimate)
    }
    CompositionLocalProvider(LocalStaggeredEntranceState provides state) {
        content()
    }
}

/**
 * Animates an item into view in series (`scale 0.7f -> 1f`, `alpha 0f -> 1f`, `350 ms`
 * `decelerate_cubic`, `35 ms` stagger per index), matching Felicity's `list_animation_controller`
 * and `zoom_in.xml`.
 */
fun Modifier.staggeredEnter(
    index: Int,
    staggerMs: Int = DEFAULT_STAGGER_MS,
    maxStaggerIndex: Int = DEFAULT_MAX_STAGGER_INDEX,
    durationMs: Int = DEFAULT_ENTRANCE_DURATION_MS,
    initialScale: Float = DEFAULT_INITIAL_SCALE,
): Modifier = composed {
    val config = LocalMotionConfig.current
    val hostState = LocalStaggeredEntranceState.current

    val enabled = config.enableStaggeredEntrance &&
        !config.reduceMotion &&
        (hostState?.shouldAnimate ?: true) &&
        !(hostState?.isCompleted(index) ?: false)

    if (!enabled) {
        return@composed this
    }

    val progress = remember(hostState?.entranceKey, index) { Animatable(0f) }

    LaunchedEffect(hostState?.entranceKey, index) {
        val delayMs = computeStaggerDelayMs(index, staggerMs, maxStaggerIndex)
        if (delayMs > 0) {
            delay(delayMs.toLong())
        }
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = durationMs,
                easing = MotionCurves.DecelerateCubicEasing,
            ),
        )
        hostState?.markCompleted(index)
    }

    val p = progress.value
    val scale = initialScale + (1f - initialScale) * p
    this.graphicsLayer {
        scaleX = scale
        scaleY = scale
        alpha = p
    }
}

private const val DEFAULT_STAGGER_MS = 35
private const val DEFAULT_MAX_STAGGER_INDEX = 10
private const val DEFAULT_ENTRANCE_DURATION_MS = 350
private const val DEFAULT_INITIAL_SCALE = 0.7f
