package com.streamify.motion

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Global motion & tactile feedback configuration for `:streamify-motion` primitives.
 */
data class MotionConfig(
    val reduceMotion: Boolean = false,
    val enableTactileScale: Boolean = true,
    val enableHaptics: Boolean = true,
    val enableControlHaptics: Boolean = true,
    val enableStaggeredEntrance: Boolean = true,
)

val LocalMotionConfig: ProvidableCompositionLocal<MotionConfig> =
    staticCompositionLocalOf { MotionConfig() }

/**
 * Shared easing curves matching Felicity's interpolators.
 */
object MotionCurves {
    /** Felicity `DecelerateInterpolator(3f)`: `1 - (1 - t)^6`. */
    val DecelerateEasing: Easing = Easing { x ->
        val inv = 1f - x
        val inv2 = inv * inv
        1f - inv2 * inv2 * inv2
    }

    /** Felicity `decelerate_cubic` (`zoom_in.xml`): `1 - (1 - t)^3`. */
    val DecelerateCubicEasing: Easing = Easing { x ->
        val inv = 1f - x
        1f - inv * inv * inv
    }

    /** Standard `LinearOutSlowInInterpolator` used in `DynamicRippleImageButton`. */
    val LinearOutSlowInEasing: Easing = CubicBezierEasing(0f, 0f, 0.2f, 1f)

    /** Felicity `AccelerateInterpolator` used for icon fade-out before swap. */
    val AccelerateEasing: Easing = Easing { x -> x * x }
}
