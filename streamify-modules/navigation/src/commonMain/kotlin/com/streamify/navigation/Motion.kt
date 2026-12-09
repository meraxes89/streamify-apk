package com.streamify.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import kotlin.math.roundToInt

/**
 * Resolved transition specification for a single navigation leg.
 */
data class MotionSpec(
    val kind: MotionKind,
    val forward: Boolean,
    val durationMillis: Int = MotionResolver.DEFAULT_DURATION_MS,
    val hasActiveHero: Boolean = false,
)

/**
 * Pair-based transition resolver modelled on Felicity's `BaseSeekableTransition` and
 * `SeekableSharedAxis*Transition` family.
 *
 * On push (`pop = false`), the **target** destination's [ScreenPolicy.motion] governs the
 * transition (`forward = true`). On pop (`pop = true`), the **initial** (outgoing)
 * destination's [ScreenPolicy.motion] governs the transition (`forward = false`), so popping
 * mirrors the push that entered it.
 */
object MotionResolver {
    const val DEFAULT_DURATION_MS: Int = 340
    const val SLIDE_VERTICAL_EXIT_MS: Int = 240
    const val HERO_ENTER_FADE_MS: Int = 200
    const val HERO_EXIT_FADE_MS: Int = 160
    const val DEPTH_PUSH_ENTER_MS: Int = 220
    const val DEPTH_PUSH_POP_MS: Int = 180
    const val DEPTH_PUSH_PARALLAX_FRACTION: Float = 0.12f
    private const val TAB_FADE_DURATION_MS: Int = 150
    private const val TAB_LIFT_DURATION_MS: Int = 200
    private const val TAB_LIFT_INITIAL_SCALE: Float = 0.985f

    /**
     * Tuned decelerated cubic-bezier (`0.22, 1, 0.36, 1`) replacing the 500 ms `1 - (1 - t)^6`
     * curve so transitions settle cleanly without a 200 ms dead tail.
     */
    val DecelerateEasing: Easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

    fun resolve(
        initial: ScreenPolicy,
        target: ScreenPolicy,
        pop: Boolean,
        reduceMotion: Boolean = false,
        hasActiveHero: Boolean = false,
    ): MotionSpec {
        if (reduceMotion) {
            return MotionSpec(kind = MotionKind.None, forward = !pop, durationMillis = 0)
        }
        val governing = if (pop) initial else target
        val forward = !pop
        val duration = when (governing.motion) {
            MotionKind.None -> 0
            MotionKind.SharedAxisX -> if (forward) DEPTH_PUSH_ENTER_MS else DEPTH_PUSH_POP_MS
            MotionKind.SharedAxisZ -> if (hasActiveHero) {
                if (forward) HERO_ENTER_FADE_MS else HERO_EXIT_FADE_MS
            } else {
                if (forward) DEPTH_PUSH_ENTER_MS else DEPTH_PUSH_POP_MS
            }
            MotionKind.Fade -> TAB_LIFT_DURATION_MS
            MotionKind.SlideVertical -> if (forward) DEFAULT_DURATION_MS else SLIDE_VERTICAL_EXIT_MS
        }
        return MotionSpec(
            kind = governing.motion,
            forward = forward,
            durationMillis = duration,
            hasActiveHero = hasActiveHero,
        )
    }

    fun enterTransition(spec: MotionSpec): EnterTransition {
        if (spec.kind == MotionKind.None || spec.durationMillis <= 0) {
            return EnterTransition.None
        }
        val floatSpec = tween<Float>(durationMillis = spec.durationMillis, easing = DecelerateEasing)
        val intOffsetSpec = tween<androidx.compose.ui.unit.IntOffset>(
            durationMillis = spec.durationMillis,
            easing = DecelerateEasing,
        )
        return when (spec.kind) {
            MotionKind.SharedAxisX -> {
                val pushDuration = if (spec.forward) DEPTH_PUSH_ENTER_MS else DEPTH_PUSH_POP_MS
                val pushOffsetSpec = tween<androidx.compose.ui.unit.IntOffset>(
                    durationMillis = pushDuration,
                    easing = DecelerateEasing,
                )
                slideInHorizontally(pushOffsetSpec) { fullWidth ->
                    if (spec.forward) {
                        fullWidth
                    } else {
                        -(fullWidth * DEPTH_PUSH_PARALLAX_FRACTION).roundToInt()
                    }
                }
            }
            MotionKind.SharedAxisZ -> {
                if (spec.hasActiveHero) {
                    // HeroExpand: never scale the parent when sharedHero is active, or overlay bounds jitter.
                    fadeIn(tween(durationMillis = HERO_ENTER_FADE_MS, easing = DecelerateEasing))
                } else {
                    // Deep-link / no-hero fallback: downgrade to opaque DepthPush.
                    val pushDuration = if (spec.forward) DEPTH_PUSH_ENTER_MS else DEPTH_PUSH_POP_MS
                    val pushOffsetSpec = tween<androidx.compose.ui.unit.IntOffset>(
                        durationMillis = pushDuration,
                        easing = DecelerateEasing,
                    )
                    slideInHorizontally(pushOffsetSpec) { fullWidth ->
                        if (spec.forward) {
                            fullWidth
                        } else {
                            -(fullWidth * DEPTH_PUSH_PARALLAX_FRACTION).roundToInt()
                        }
                    }
                }
            }
            MotionKind.Fade -> {
                fadeIn(tween(durationMillis = TAB_FADE_DURATION_MS, easing = DecelerateEasing)) +
                    scaleIn(
                        animationSpec = tween(durationMillis = TAB_LIFT_DURATION_MS, easing = DecelerateEasing),
                        initialScale = TAB_LIFT_INITIAL_SCALE,
                    )
            }
            MotionKind.SlideVertical -> {
                val sign = if (spec.forward) 1 else -1
                fadeIn(floatSpec) + slideInVertically(intOffsetSpec) { fullHeight ->
                    sign * fullHeight
                }
            }
            MotionKind.None -> EnterTransition.None
        }
    }

    fun exitTransition(spec: MotionSpec): ExitTransition {
        if (spec.kind == MotionKind.None || spec.durationMillis <= 0) {
            return ExitTransition.None
        }
        val floatSpec = tween<Float>(durationMillis = spec.durationMillis, easing = DecelerateEasing)
        val intOffsetSpec = tween<androidx.compose.ui.unit.IntOffset>(
            durationMillis = spec.durationMillis,
            easing = DecelerateEasing,
        )
        return when (spec.kind) {
            MotionKind.SharedAxisX -> {
                val pushDuration = if (spec.forward) DEPTH_PUSH_ENTER_MS else DEPTH_PUSH_POP_MS
                val pushOffsetSpec = tween<androidx.compose.ui.unit.IntOffset>(
                    durationMillis = pushDuration,
                    easing = DecelerateEasing,
                )
                slideOutHorizontally(pushOffsetSpec) { fullWidth ->
                    if (spec.forward) {
                        -(fullWidth * DEPTH_PUSH_PARALLAX_FRACTION).roundToInt()
                    } else {
                        fullWidth
                    }
                }
            }
            MotionKind.SharedAxisZ -> {
                if (spec.hasActiveHero) {
                    fadeOut(tween(durationMillis = HERO_EXIT_FADE_MS, easing = DecelerateEasing))
                } else {
                    val pushDuration = if (spec.forward) DEPTH_PUSH_ENTER_MS else DEPTH_PUSH_POP_MS
                    val pushOffsetSpec = tween<androidx.compose.ui.unit.IntOffset>(
                        durationMillis = pushDuration,
                        easing = DecelerateEasing,
                    )
                    slideOutHorizontally(pushOffsetSpec) { fullWidth ->
                        if (spec.forward) {
                            -(fullWidth * DEPTH_PUSH_PARALLAX_FRACTION).roundToInt()
                        } else {
                            fullWidth
                        }
                    }
                }
            }
            MotionKind.Fade -> fadeOut(tween(durationMillis = TAB_FADE_DURATION_MS, easing = DecelerateEasing))
            MotionKind.SlideVertical -> {
                val sign = if (spec.forward) -1 else 1
                fadeOut(floatSpec) + slideOutVertically(intOffsetSpec) { fullHeight ->
                    sign * fullHeight
                }
            }
            MotionKind.None -> ExitTransition.None
        }
    }
}
