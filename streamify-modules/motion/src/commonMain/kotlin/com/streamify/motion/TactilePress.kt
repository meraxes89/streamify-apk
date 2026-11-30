package com.streamify.motion

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlinx.coroutines.delay

/**
 * Applies Felicity's physical press-scale + alpha dip and optional haptic tick
 * (`DynamicRippleImageButton` / `FelicityButtonGroup` pattern) without triggering relayout.
 */
fun Modifier.tactilePress(
    interactionSource: InteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = 0.85f,
    pressedAlpha: Float = 0.65f,
    hapticOnPress: Boolean = true,
): Modifier = composed {
    val config = LocalMotionConfig.current
    val haptic = LocalHapticFeedback.current
    val rawPressed by interactionSource.collectIsPressedAsState()

    val active = enabled && config.enableTactileScale && !config.reduceMotion
    var visualPressed by remember { mutableStateOf(false) }

    LaunchedEffect(rawPressed, active) {
        if (!active) {
            visualPressed = false
            return@LaunchedEffect
        }
        if (rawPressed) {
            visualPressed = true
            if (hapticOnPress && config.enableHaptics) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        } else if (visualPressed) {
            // Brief hold so fast taps visibly depress (matches DynamicRippleImageButton's 50 ms delay)
            delay(RELEASE_HOLD_DELAY_MS)
            visualPressed = false
        }
    }

    val targetScale = if (visualPressed) pressedScale else 1f
    val targetAlpha = if (visualPressed) pressedAlpha else 1f
    val duration = if (visualPressed) PRESS_DURATION_MS else RELEASE_DURATION_MS

    val scale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = tween(durationMillis = duration, easing = MotionCurves.LinearOutSlowInEasing),
        label = "tactileScale",
    )
    val alpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = duration, easing = MotionCurves.LinearOutSlowInEasing),
        label = "tactileAlpha",
    )

    if (!active) {
        this
    } else {
        this.graphicsLayer {
            scaleX = scale
            scaleY = scale
            this.alpha = alpha
        }
    }
}

private const val PRESS_DURATION_MS = 120
private const val RELEASE_DURATION_MS = 220
private const val RELEASE_HOLD_DELAY_MS = 50L
