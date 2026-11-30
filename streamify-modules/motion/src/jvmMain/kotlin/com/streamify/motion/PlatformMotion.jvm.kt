package com.streamify.motion

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp

@Composable
actual fun rememberPlatformMotionConfig(): MotionConfig = remember {
    MotionConfig(
        reduceMotion = false,
        enableTactileScale = true,
        enableHaptics = false,
        enableControlHaptics = false,
        enableStaggeredEntrance = true,
    )
}

@Composable
actual fun rememberPlatformIndication(
    startColor: Color,
    endColor: Color,
    cornerRadius: Dp,
): IndicationNodeFactory = remember(startColor, endColor, cornerRadius) {
    PointerIndication(
        hoverColor = startColor,
        pressColor = endColor,
        cornerRadius = cornerRadius,
    )
}
