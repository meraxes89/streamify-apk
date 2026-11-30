package com.streamify.motion

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import platform.UIKit.UIAccessibilityIsReduceMotionEnabled

@Composable
actual fun rememberPlatformMotionConfig(): MotionConfig {
    val reduceMotion = remember { UIAccessibilityIsReduceMotionEnabled() }
    return remember(reduceMotion) {
        MotionConfig(
            reduceMotion = reduceMotion,
            enableTactileScale = !reduceMotion,
            enableHaptics = true,
            enableControlHaptics = true,
            enableStaggeredEntrance = !reduceMotion,
        )
    }
}

@Composable
actual fun rememberPlatformIndication(
    startColor: Color,
    endColor: Color,
    cornerRadius: Dp,
): IndicationNodeFactory = remember(startColor, endColor, cornerRadius) {
    FelicityIndication(
        FelicityRippleConfig(
            startColor = startColor,
            endColor = endColor,
            cornerRadius = cornerRadius,
        ),
    )
}
