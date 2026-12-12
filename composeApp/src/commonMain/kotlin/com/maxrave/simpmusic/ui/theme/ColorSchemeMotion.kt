package com.maxrave.simpmusic.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.lerp
import kotlin.math.roundToInt

internal fun quantizeColorSchemeFraction(fraction: Float): Float =
    (fraction.coerceIn(0f, 1f) * 255f).roundToInt() / 255f

internal fun hasColorSchemeChanged(
    start: ColorScheme,
    end: ColorScheme,
): Boolean {
    if (start === end) return false
    return start.primary != end.primary ||
        start.onPrimary != end.onPrimary ||
        start.primaryContainer != end.primaryContainer ||
        start.onPrimaryContainer != end.onPrimaryContainer ||
        start.inversePrimary != end.inversePrimary ||
        start.secondary != end.secondary ||
        start.onSecondary != end.onSecondary ||
        start.secondaryContainer != end.secondaryContainer ||
        start.onSecondaryContainer != end.onSecondaryContainer ||
        start.tertiary != end.tertiary ||
        start.onTertiary != end.onTertiary ||
        start.tertiaryContainer != end.tertiaryContainer ||
        start.onTertiaryContainer != end.onTertiaryContainer ||
        start.background != end.background ||
        start.onBackground != end.onBackground ||
        start.surface != end.surface ||
        start.onSurface != end.onSurface ||
        start.surfaceVariant != end.surfaceVariant ||
        start.onSurfaceVariant != end.onSurfaceVariant ||
        start.surfaceTint != end.surfaceTint ||
        start.inverseSurface != end.inverseSurface ||
        start.inverseOnSurface != end.inverseOnSurface ||
        start.error != end.error ||
        start.onError != end.onError ||
        start.errorContainer != end.errorContainer ||
        start.onErrorContainer != end.onErrorContainer ||
        start.outline != end.outline ||
        start.outlineVariant != end.outlineVariant ||
        start.scrim != end.scrim ||
        start.surfaceBright != end.surfaceBright ||
        start.surfaceDim != end.surfaceDim ||
        start.surfaceContainer != end.surfaceContainer ||
        start.surfaceContainerHigh != end.surfaceContainerHigh ||
        start.surfaceContainerHighest != end.surfaceContainerHighest ||
        start.surfaceContainerLow != end.surfaceContainerLow ||
        start.surfaceContainerLowest != end.surfaceContainerLowest ||
        start.primaryFixed != end.primaryFixed ||
        start.primaryFixedDim != end.primaryFixedDim ||
        start.onPrimaryFixed != end.onPrimaryFixed ||
        start.onPrimaryFixedVariant != end.onPrimaryFixedVariant ||
        start.secondaryFixed != end.secondaryFixed ||
        start.secondaryFixedDim != end.secondaryFixedDim ||
        start.onSecondaryFixed != end.onSecondaryFixed ||
        start.onSecondaryFixedVariant != end.onSecondaryFixedVariant ||
        start.tertiaryFixed != end.tertiaryFixed ||
        start.tertiaryFixedDim != end.tertiaryFixedDim ||
        start.onTertiaryFixed != end.onTertiaryFixed ||
        start.onTertiaryFixedVariant != end.onTertiaryFixedVariant
}

private class ColorSchemeInterpolationCache {
    var start: ColorScheme? = null
    var end: ColorScheme? = null
    var quantizedFraction: Float = Float.NaN
    var cached: ColorScheme? = null

    fun resolve(
        start: ColorScheme,
        end: ColorScheme,
        fraction: Float,
        enabled: Boolean,
    ): ColorScheme {
        if (!enabled || start === end || !hasColorSchemeChanged(start, end)) return end
        val q = quantizeColorSchemeFraction(fraction)
        if (q <= 0f) return start
        if (q >= 1f) return end
        val existing = cached
        if (existing != null && this.start === start && this.end === end && this.quantizedFraction == q) {
            return existing
        }
        return interpolateColorScheme(start = start, end = end, fraction = q, enabled = true).also {
            this.start = start
            this.end = end
            this.quantizedFraction = q
            this.cached = it
        }
    }
}

/**
 * Smoothly interpolates between consecutive [ColorScheme] values when the theme seed changes
 * (for example, across song transitions in album-art dynamic theming).
 * Falls back to an immediate swap when [reduceMotion] is true.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun animateColorScheme(
    colorScheme: ColorScheme,
    reduceMotion: Boolean,
    animationSpec: FiniteAnimationSpec<Float> = remember { MotionScheme.expressive().fastEffectsSpec() },
): ColorScheme {
    val enabled = !reduceMotion
    val progress = remember { Animatable(1f) }
    var start by remember { mutableStateOf(colorScheme) }
    var end by remember { mutableStateOf(colorScheme) }
    val cache = remember { ColorSchemeInterpolationCache() }
    val displayed =
        cache.resolve(
            start = start,
            end = if (enabled) end else colorScheme,
            fraction = if (enabled) progress.value else 1f,
            enabled = enabled,
        )
    var hasSettledInitialChange by remember { mutableStateOf(false) }
    val current by rememberUpdatedState(displayed)
    LaunchedEffect(colorScheme, enabled, animationSpec) {
        start = current
        end = colorScheme
        val changed = hasColorSchemeChanged(start, end)
        val animate = enabled && changed && hasSettledInitialChange
        if (changed) {
            hasSettledInitialChange = true
        }
        progress.snapTo(if (animate) 0f else 1f)
        if (animate) {
            progress.animateTo(1f, animationSpec)
        }
    }
    return displayed
}

/**
 * Animates both the active [primaryScheme] and [forcedDarkScheme] with a single shared
 * [Animatable] progress (quantized to 1/255). In dark mode both locals alias to one object.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun animateColorSchemePair(
    primaryScheme: ColorScheme,
    forcedDarkScheme: ColorScheme,
    isDark: Boolean,
    reduceMotion: Boolean,
    animationSpec: FiniteAnimationSpec<Float> = remember { MotionScheme.expressive().fastEffectsSpec() },
): Pair<ColorScheme, ColorScheme> {
    if (isDark) {
        val animated = animateColorScheme(primaryScheme, reduceMotion, animationSpec)
        return animated to animated
    }
    val enabled = !reduceMotion
    val progress = remember { Animatable(1f) }
    var primaryStart by remember { mutableStateOf(primaryScheme) }
    var primaryEnd by remember { mutableStateOf(primaryScheme) }
    var darkStart by remember { mutableStateOf(forcedDarkScheme) }
    var darkEnd by remember { mutableStateOf(forcedDarkScheme) }
    val primaryCache = remember { ColorSchemeInterpolationCache() }
    val darkCache = remember { ColorSchemeInterpolationCache() }
    val fraction = if (enabled) progress.value else 1f
    val displayedPrimary =
        primaryCache.resolve(
            start = primaryStart,
            end = if (enabled) primaryEnd else primaryScheme,
            fraction = fraction,
            enabled = enabled,
        )
    val displayedDark =
        darkCache.resolve(
            start = darkStart,
            end = if (enabled) darkEnd else forcedDarkScheme,
            fraction = fraction,
            enabled = enabled,
        )
    var hasSettledInitialChange by remember { mutableStateOf(false) }
    val currentPrimary by rememberUpdatedState(displayedPrimary)
    val currentDark by rememberUpdatedState(displayedDark)
    LaunchedEffect(primaryScheme, forcedDarkScheme, enabled, animationSpec) {
        primaryStart = currentPrimary
        primaryEnd = primaryScheme
        darkStart = currentDark
        darkEnd = forcedDarkScheme
        val changed = hasColorSchemeChanged(primaryStart, primaryEnd) || hasColorSchemeChanged(darkStart, darkEnd)
        val animate = enabled && changed && hasSettledInitialChange
        if (changed) {
            hasSettledInitialChange = true
        }
        progress.snapTo(if (animate) 0f else 1f)
        if (animate) {
            progress.animateTo(1f, animationSpec)
        }
    }
    return displayedPrimary to displayedDark
}

internal fun interpolateColorScheme(
    start: ColorScheme,
    end: ColorScheme,
    fraction: Float,
    enabled: Boolean = true,
): ColorScheme =
    if (!enabled || start === end) {
        end
    } else {
        val clamped = fraction.coerceIn(0f, 1f)
        start.copy(
            primary = lerp(start.primary, end.primary, clamped),
            onPrimary = lerp(start.onPrimary, end.onPrimary, clamped),
            primaryContainer = lerp(start.primaryContainer, end.primaryContainer, clamped),
            onPrimaryContainer = lerp(start.onPrimaryContainer, end.onPrimaryContainer, clamped),
            inversePrimary = lerp(start.inversePrimary, end.inversePrimary, clamped),
            secondary = lerp(start.secondary, end.secondary, clamped),
            onSecondary = lerp(start.onSecondary, end.onSecondary, clamped),
            secondaryContainer = lerp(start.secondaryContainer, end.secondaryContainer, clamped),
            onSecondaryContainer = lerp(start.onSecondaryContainer, end.onSecondaryContainer, clamped),
            tertiary = lerp(start.tertiary, end.tertiary, clamped),
            onTertiary = lerp(start.onTertiary, end.onTertiary, clamped),
            tertiaryContainer = lerp(start.tertiaryContainer, end.tertiaryContainer, clamped),
            onTertiaryContainer = lerp(start.onTertiaryContainer, end.onTertiaryContainer, clamped),
            background = lerp(start.background, end.background, clamped),
            onBackground = lerp(start.onBackground, end.onBackground, clamped),
            surface = lerp(start.surface, end.surface, clamped),
            onSurface = lerp(start.onSurface, end.onSurface, clamped),
            surfaceVariant = lerp(start.surfaceVariant, end.surfaceVariant, clamped),
            onSurfaceVariant = lerp(start.onSurfaceVariant, end.onSurfaceVariant, clamped),
            surfaceTint = lerp(start.surfaceTint, end.surfaceTint, clamped),
            inverseSurface = lerp(start.inverseSurface, end.inverseSurface, clamped),
            inverseOnSurface = lerp(start.inverseOnSurface, end.inverseOnSurface, clamped),
            error = lerp(start.error, end.error, clamped),
            onError = lerp(start.onError, end.onError, clamped),
            errorContainer = lerp(start.errorContainer, end.errorContainer, clamped),
            onErrorContainer = lerp(start.onErrorContainer, end.onErrorContainer, clamped),
            outline = lerp(start.outline, end.outline, clamped),
            outlineVariant = lerp(start.outlineVariant, end.outlineVariant, clamped),
            scrim = lerp(start.scrim, end.scrim, clamped),
            surfaceBright = lerp(start.surfaceBright, end.surfaceBright, clamped),
            surfaceDim = lerp(start.surfaceDim, end.surfaceDim, clamped),
            surfaceContainer = lerp(start.surfaceContainer, end.surfaceContainer, clamped),
            surfaceContainerHigh = lerp(start.surfaceContainerHigh, end.surfaceContainerHigh, clamped),
            surfaceContainerHighest = lerp(start.surfaceContainerHighest, end.surfaceContainerHighest, clamped),
            surfaceContainerLow = lerp(start.surfaceContainerLow, end.surfaceContainerLow, clamped),
            surfaceContainerLowest = lerp(start.surfaceContainerLowest, end.surfaceContainerLowest, clamped),
            primaryFixed = lerp(start.primaryFixed, end.primaryFixed, clamped),
            primaryFixedDim = lerp(start.primaryFixedDim, end.primaryFixedDim, clamped),
            onPrimaryFixed = lerp(start.onPrimaryFixed, end.onPrimaryFixed, clamped),
            onPrimaryFixedVariant = lerp(start.onPrimaryFixedVariant, end.onPrimaryFixedVariant, clamped),
            secondaryFixed = lerp(start.secondaryFixed, end.secondaryFixed, clamped),
            secondaryFixedDim = lerp(start.secondaryFixedDim, end.secondaryFixedDim, clamped),
            onSecondaryFixed = lerp(start.onSecondaryFixed, end.onSecondaryFixed, clamped),
            onSecondaryFixedVariant = lerp(start.onSecondaryFixedVariant, end.onSecondaryFixedVariant, clamped),
            tertiaryFixed = lerp(start.tertiaryFixed, end.tertiaryFixed, clamped),
            tertiaryFixedDim = lerp(start.tertiaryFixedDim, end.tertiaryFixedDim, clamped),
            onTertiaryFixed = lerp(start.onTertiaryFixed, end.onTertiaryFixed, clamped),
            onTertiaryFixedVariant = lerp(start.onTertiaryFixedVariant, end.onTertiaryFixedVariant, clamped),
        )
    }
