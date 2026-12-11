package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import com.maxrave.simpmusic.ui.theme.PresentationPacingFeedEffect

/**
 * Web/Wasm actual: no thermal/LPM/display observers, but presentation pacing
 * (#405 follow-up) is available — the Compose animation frame clock on Web is
 * `requestAnimationFrame`-driven, so [PresentationPacingFeedEffect] supplies
 * cadence samples via `recordFramePacing` (rAF pauses in hidden tabs and the
 * extractor rejects the resulting gap). CPU draw duration alone still never
 * promotes; samples are fed only for ticks where the root actually drew.
 */
internal actual fun isSovereignPyramidSupported(): Boolean = false

internal actual fun scheduleSovereignVsyncFlush(onVsync: () -> Unit) = Unit

@Composable
actual fun BindSovereignGraphicsEnvironment(enabled: Boolean) {
    if (!enabled) return
    PresentationPacingFeedEffect()
}
