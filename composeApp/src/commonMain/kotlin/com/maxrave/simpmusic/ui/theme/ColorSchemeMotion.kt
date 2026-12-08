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
    animationSpec: FiniteAnimationSpec<Float> = remember { MotionScheme.expressive().defaultEffectsSpec() },
): ColorScheme {
    val enabled = !reduceMotion
    val progress = remember { Animatable(1f) }
    var start by remember { mutableStateOf(colorScheme) }
    var end by remember { mutableStateOf(colorScheme) }
    val displayed =
        interpolateColorScheme(
            start = start,
            end = if (enabled) end else colorScheme,
            fraction = if (enabled) progress.value else 1f,
            enabled = enabled,
        )
    val current by rememberUpdatedState(displayed)
    LaunchedEffect(colorScheme, enabled, animationSpec) {
        start = current
        end = colorScheme
        val animate = enabled && start !== end
        progress.snapTo(if (animate) 0f else 1f)
        if (animate) {
            progress.animateTo(1f, animationSpec)
        }
    }
    return displayed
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
