package com.streamify.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.math.roundToInt

/**
 * Optional host-provided back handler used on platforms without native gesture-progress
 * predictive back (JVM, iOS, WasmJS). Shells provide their existing `PlatformBackHandler`
 * here so `:streamify-navigation` does not maintain duplicate platform back registries.
 */
val LocalFallbackBackHandler: ProvidableCompositionLocal<(@Composable (enabled: Boolean, onBack: () -> Unit) -> Unit)?> =
    staticCompositionLocalOf { null }

/**
 * Gesture-progress-aware back handler for overlays living outside [StreamifyNavHost].
 */
@Composable
expect fun PlatformPredictiveBackHandler(
    enabled: Boolean,
    onProgress: (Float) -> Unit,
    onCancel: () -> Unit,
    onCommit: () -> Unit,
)

/**
 * Settles a predictive-back [Animatable] linearly from its current scrubbed value to either
 * the committed rest (`0.92f`) or cancelled rest (`1f`), matching Felicity's linear release.
 */
suspend fun Animatable<Float, *>.settlePredictiveRelease(
    commit: Boolean,
    committedScale: Float = 0.92f,
    baseDurationMs: Int = 220,
) {
    val target = if (commit) committedScale else 1f
    val distance = kotlin.math.abs(target - value)
    val duration = (distance * baseDurationMs / 0.08f).roundToInt().coerceIn(60, baseDurationMs)
    animateTo(
        targetValue = target,
        animationSpec = tween(durationMillis = duration, easing = LinearEasing),
    )
}
