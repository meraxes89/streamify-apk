package com.streamify.motion

import android.provider.Settings
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp

@Composable
actual fun rememberPlatformMotionConfig(): MotionConfig {
    val context = LocalContext.current
    val reduceMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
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
