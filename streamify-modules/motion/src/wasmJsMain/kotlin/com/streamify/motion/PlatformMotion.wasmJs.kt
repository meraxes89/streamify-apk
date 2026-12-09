package com.streamify.motion

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import kotlinx.browser.window
import org.w3c.dom.events.Event

@Composable
actual fun rememberPlatformMotionConfig(): MotionConfig {
    val mediaQuery = remember {
        runCatching { window.matchMedia("(prefers-reduced-motion: reduce)") }.getOrNull()
    }
    var reduceMotion by remember(mediaQuery) {
        mutableStateOf(mediaQuery?.matches ?: false)
    }
    DisposableEffect(mediaQuery) {
        if (mediaQuery == null) {
            onDispose {}
        } else {
            val listener: (Event) -> Unit = {
                reduceMotion = mediaQuery.matches
            }
            mediaQuery.addEventListener("change", listener)
            onDispose {
                mediaQuery.removeEventListener("change", listener)
            }
        }
    }
    return remember(reduceMotion) {
        MotionConfig(
            reduceMotion = reduceMotion,
            enableTactileScale = !reduceMotion,
            enableHaptics = false,
            enableControlHaptics = false,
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
    PointerIndication(
        hoverColor = startColor,
        pressColor = endColor,
        cornerRadius = cornerRadius,
    )
}
