package com.streamify.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Optional host-provided back handler used on platforms without native gesture-progress
 * predictive back (JVM, iOS, WasmJS). Shells provide their existing `PlatformBackHandler`
 * here so `:streamify-navigation` does not maintain duplicate platform back registries.
 */
val LocalFallbackBackHandler: ProvidableCompositionLocal<(@Composable (enabled: Boolean, onBack: () -> Unit) -> Unit)?> =
    staticCompositionLocalOf { null }

/**
 * Gesture-progress-aware back handler dispatched by [BackPriorityCoordinator] according to
 * explicit semantic Z-order [layer].
 */
@Composable
expect fun PlatformPredictiveBackHandler(
    layer: BackLayer,
    enabled: Boolean,
    onProgress: (Float) -> Unit,
    onCancel: () -> Unit,
    onCommit: () -> Unit,
)

/**
 * Resting scale a predictive-back settle animates toward: the committed rest
 * ([committedScale]) on commit, the cancelled rest (`1f`) on cancel. Extracted as a
 * pure function so the commit/cancel contract is unit-testable without a frame clock.
 */
internal fun predictiveSettleTarget(
    commit: Boolean,
    committedScale: Float = 0.92f,
): Float = if (commit) committedScale else 1f

/**
 * Settles a predictive-back [Animatable] from its current scrubbed value to either
 * the committed rest (`0.92f`) or cancelled rest (`1f`) using a critically damped spring
 * that preserves release velocity.
 */
suspend fun Animatable<Float, *>.settlePredictiveRelease(
    commit: Boolean,
    committedScale: Float = 0.92f,
    initialVelocity: Float = 0f,
) {
    val target = predictiveSettleTarget(commit, committedScale)
    animateTo(
        targetValue = target,
        animationSpec = spring(
            dampingRatio = 0.95f,
            stiffness = 380f,
        ),
        initialVelocity = initialVelocity,
    )
}
