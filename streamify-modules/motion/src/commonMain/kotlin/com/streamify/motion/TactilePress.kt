package com.streamify.motion

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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

/**
 * Surface-mass-calibrated press scale & haptic tiers.
 * Larger surfaces have heavier perceived mass and therefore smaller scale travel.
 */
enum class TactileTier(val pressScale: Float) {
    /** Main Play/Pause FAB. */
    Hero(0.89f),

    /** Toolbar icons, transport controls. */
    Icon(0.92f),

    /** Filter chips, pills, compact buttons. */
    Control(0.95f),

    /** Album cards, TasteCard, list rows. */
    Surface(0.975f),
}

/**
 * Applies spring-driven press scale calibrated to [tier] and optional haptic feedback,
 * without alpha dimming or artificial release holds.
 */
fun Modifier.tactilePress(
    interactionSource: InteractionSource,
    tier: TactileTier = TactileTier.Icon,
    enabled: Boolean = true,
    hapticOnPress: Boolean = true,
): Modifier = composed {
    val config = LocalMotionConfig.current
    val haptic = LocalHapticFeedback.current
    val pressed by interactionSource.collectIsPressedAsState()

    val active = enabled && config.enableTactileScale && !config.reduceMotion
    var wasPressed by remember { mutableStateOf(false) }

    LaunchedEffect(pressed, active, tier) {
        if (!active) {
            wasPressed = false
            return@LaunchedEffect
        }
        if (pressed && !wasPressed) {
            wasPressed = true
            if (hapticOnPress && config.enableHaptics) {
                when (tier) {
                    TactileTier.Hero -> haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    TactileTier.Icon -> haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    TactileTier.Control -> if (config.enableControlHaptics) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    TactileTier.Surface -> Unit
                }
            }
        } else if (!pressed) {
            wasPressed = false
        }
    }

    val targetScale = if (active && pressed) tier.pressScale else 1f
    val scale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = if (pressed) {
            spring(dampingRatio = 0.9f, stiffness = 900f)
        } else {
            spring(dampingRatio = 0.78f, stiffness = 500f)
        },
        label = "tactileScale",
    )

    if (!active) {
        this
    } else {
        this.graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
    }
}
