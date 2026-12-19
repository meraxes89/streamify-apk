package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import platform.UIKit.UIImpactFeedbackGenerator
import platform.UIKit.UIImpactFeedbackStyle
import platform.UIKit.UISelectionFeedbackGenerator

actual class AppHaptics {
    private val gate = SharedHapticGate

    actual fun play(haptic: AppHaptic) {
        if (!AppHapticsSettings.enabled) return
        if (!gate.shouldPlay(haptic)) return

        when (haptic) {
            AppHaptic.Expand -> {
                UIImpactFeedbackGenerator(UIImpactFeedbackStyle.UIImpactFeedbackStyleMedium).impactOccurred()
            }
            AppHaptic.Tap, AppHaptic.Tick, AppHaptic.ToggleOff -> {
                UIImpactFeedbackGenerator(UIImpactFeedbackStyle.UIImpactFeedbackStyleLight).impactOccurred()
            }
            AppHaptic.Select, AppHaptic.ToggleOn -> {
                UISelectionFeedbackGenerator().selectionChanged()
            }
        }
    }
}

private val SharedHapticGate = HapticCooldownGate()

@Composable
actual fun rememberAppHaptics(): AppHaptics = remember { AppHaptics() }
