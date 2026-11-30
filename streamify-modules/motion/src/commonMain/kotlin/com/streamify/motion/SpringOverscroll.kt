package com.streamify.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Returns a platform-appropriate [OverscrollEffect]:
 * - Android / iOS: `null` so native Android 12+ stretch and iOS rubber-band physics are preserved.
 * - JVM / WasmJs: [SpringOverscrollEffect] (`I-003`) for smooth spring edge feedback.
 */
@Composable
expect fun rememberPlatformOverscrollEffect(): OverscrollEffect?

/**
 * Computes damped overscroll displacement with soft saturation at [maxOffsetPx].
 */
internal fun dampedOverscrollDelta(
    currentOffset: Float,
    delta: Float,
    maxOffsetPx: Float = 96f,
): Float {
    val next = currentOffset + delta * 0.45f
    return next.coerceIn(-maxOffsetPx, maxOffsetPx)
}

/**
 * Lightweight spring-based [OverscrollEffect] for Desktop (`jvm`) and Web (`wasmJs`).
 */
class SpringOverscrollEffect(
    private val scope: CoroutineScope,
    private val maxOffsetPx: Float = 96f,
) : OverscrollEffect {

    private val offsetY = Animatable(0f)

    override val isInProgress: Boolean
        get() = abs(offsetY.value) > 0.5f

    override val node: DelegatableNode =
        object : Modifier.Node() {}

    override fun applyToScroll(
        delta: Offset,
        source: NestedScrollSource,
        performScroll: (Offset) -> Offset,
    ): Offset {
        val sameDirection = (offsetY.value > 0f && delta.y < 0f) || (offsetY.value < 0f && delta.y > 0f)
        val consumedByOverscroll = if (sameDirection && abs(offsetY.value) > 0.5f) {
            val next = (offsetY.value + delta.y).let {
                if (offsetY.value > 0f) it.coerceAtLeast(0f) else it.coerceAtMost(0f)
            }
            val consumedY = next - offsetY.value
            scope.launch { offsetY.snapTo(next) }
            Offset(0f, consumedY)
        } else {
            Offset.Zero
        }

        val leftForScroll = delta - consumedByOverscroll
        val scrolled = performScroll(leftForScroll)
        val unconsumed = leftForScroll - scrolled

        if (source == NestedScrollSource.UserInput && abs(unconsumed.y) > 0.5f) {
            val target = dampedOverscrollDelta(offsetY.value, unconsumed.y, maxOffsetPx)
            scope.launch { offsetY.snapTo(target) }
        }
        return delta
    }

    override suspend fun applyToFling(
        velocity: Velocity,
        performFling: suspend (Velocity) -> Velocity,
    ) {
        val consumed = performFling(velocity)
        val leftover = velocity - consumed
        if (abs(leftover.y) > 50f && abs(offsetY.value) < 1f) {
            val kick = dampedOverscrollDelta(0f, leftover.y * 0.03f, maxOffsetPx * 0.6f)
            offsetY.snapTo(kick)
        }
        offsetY.animateTo(
            targetValue = 0f,
            animationSpec = spring(dampingRatio = 0.9f, stiffness = 350f),
        )
    }

    /**
     * Optional visual modifier to translate a container by the current spring overscroll offset.
     */
    fun translationModifier(): Modifier = Modifier.graphicsLayer {
        translationY = offsetY.value
    }
}

@Composable
internal fun rememberSpringOverscrollEffect(): SpringOverscrollEffect {
    val scope = rememberCoroutineScope()
    return remember(scope) { SpringOverscrollEffect(scope) }
}
