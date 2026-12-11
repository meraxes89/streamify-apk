package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import com.maxrave.simpmusic.ui.theme.PresentationPacingFeedEffect

/**
 * iOS actual of [BindSovereignGraphicsEnvironment]: `GraphicsEnvironmentBridge.ios.kt`
 * already attaches `NSProcessInfo` thermal/LPM observers and `UIScreen` cadence
 * inside `:streamify-modules:streamify-graphics`.
 *
 * Presentation pacing (#405 follow-up): the Compose animation frame clock on iOS
 * is `CADisplayLink`-driven, so [PresentationPacingFeedEffect] supplies real
 * presentation-cadence samples via `recordFramePacing` and the governor leaves
 * `CONSERVATIVE_HOLD` on the first reliable tick. CPU draw duration alone still
 * never promotes; samples are fed only for ticks where the root actually drew.
 */
internal actual fun isSovereignPyramidSupported(): Boolean = false

internal actual fun scheduleSovereignVsyncFlush(onVsync: () -> Unit) = Unit

@Composable
actual fun BindSovereignGraphicsEnvironment(enabled: Boolean) {
    if (!enabled) return
    PresentationPacingFeedEffect()
}
