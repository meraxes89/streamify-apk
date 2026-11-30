package com.streamify.motion

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Resolves the platform-appropriate [MotionConfig], binding `reduceMotion` to the OS
 * accessibility setting and configuring pointer vs. touch haptics.
 */
@Composable
expect fun rememberPlatformMotionConfig(): MotionConfig

/**
 * Resolves a modality-aware [IndicationNodeFactory]:
 * - Android / iOS (Touch): [FelicityIndication]
 * - JVM / WasmJs (Pointer): [PointerIndication]
 */
@Composable
expect fun rememberPlatformIndication(
    startColor: Color,
    endColor: Color,
    cornerRadius: Dp = 0.dp,
): IndicationNodeFactory
