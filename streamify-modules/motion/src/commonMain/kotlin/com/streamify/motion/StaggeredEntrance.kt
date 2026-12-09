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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.time.TimeSource

/**
 * Computes the clamped stagger delay for an item at [index], capping at [maxStaggerIndex]
 * so only above-the-fold items stagger.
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
    private val mountedMark = TimeSource.Monotonic.markNow()

    fun isCompleted(index: Int): Boolean = completedIndices.contains(index)

    fun markCompleted(index: Int) {
        completedIndices.add(index)
    }

    /**
     * Returns `true` when async data arrived after [cutoffMs], indicating stagger should
     * be skipped in favor of a fast fade-in.
     */
    fun isAsyncTimedOut(cutoffMs: Long = DEFAULT_ASYNC_CUTOFF_MS): Boolean =
        mountedMark.elapsedNow().inWholeMilliseconds > cutoffMs
}

val LocalStaggeredEntranceState: ProvidableCompositionLocal<StaggeredEntranceState?> =
    staticCompositionLocalOf { null }

/**
 * Scopes serial item-entrance choreography for a screen or section.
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
 * Animates an item into view using axis-aligned micro-displacement (`14.dp -> 0.dp` Y-shift + fade,
 * `260 ms`, `24 ms` stagger capped at index `6`). If async data arrives more than `350 ms` after
 * [StaggeredEntranceHost] mounted, falls back to a clean `150 ms` fade-in without stagger.
 */
fun Modifier.staggeredEnter(
    index: Int,
    staggerMs: Int = DEFAULT_STAGGER_MS,
    maxStaggerIndex: Int = DEFAULT_MAX_STAGGER_INDEX,
    durationMs: Int = DEFAULT_ENTRANCE_DURATION_MS,
    translationYDp: Dp = DEFAULT_TRANSLATION_Y_DP,
    tileScale: Boolean = false,
    asyncCutoffMs: Long = DEFAULT_ASYNC_CUTOFF_MS,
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

    val asyncTimedOut = remember(hostState?.entranceKey, index) {
        hostState?.isAsyncTimedOut(asyncCutoffMs) ?: false
    }
    val progress = remember(hostState?.entranceKey, index) {
        Animatable(if (asyncTimedOut) 1f else 0f)
    }

    LaunchedEffect(hostState?.entranceKey, index) {
        if (!asyncTimedOut) {
            val delayMs = computeStaggerDelayMs(index, staggerMs, maxStaggerIndex)
            if (delayMs > 0) {
                delay(delayMs.toLong())
            }
        }
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = if (asyncTimedOut) ASYNC_FADE_DURATION_MS else durationMs,
                easing = MotionCurves.DecelerateCubicEasing,
            ),
        )
        hostState?.markCompleted(index)
    }

    val translationPx = with(LocalDensity.current) { translationYDp.toPx() }

    this.graphicsLayer {
        val p = progress.value
        val scale = if (tileScale && !asyncTimedOut) TILE_INITIAL_SCALE + (1f - TILE_INITIAL_SCALE) * p else 1f
        val yOffset = if (asyncTimedOut) 0f else (1f - p) * translationPx
        translationY = yOffset
        scaleX = scale
        scaleY = scale
        alpha = p
    }
}

private const val DEFAULT_STAGGER_MS = 24
private const val DEFAULT_MAX_STAGGER_INDEX = 6
private const val DEFAULT_ENTRANCE_DURATION_MS = 260
private const val ASYNC_FADE_DURATION_MS = 150
private const val DEFAULT_ASYNC_CUTOFF_MS = 350L
private const val TILE_INITIAL_SCALE = 0.97f
private val DEFAULT_TRANSLATION_Y_DP = 14.dp
