package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

actual class AppHaptics {
    private val gate = HapticCooldownGate()

    actual fun play(haptic: AppHaptic) {
        if (!AppHapticsSettings.enabled) return
        gate.shouldPlay(haptic)
    }
}

@Composable
actual fun rememberAppHaptics(): AppHaptics = remember { AppHaptics() }
