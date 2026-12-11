package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.maxrave.simpmusic.DesktopFrameGovernor
import com.maxrave.simpmusic.ui.theme.PresentationPacingFeedEffect
import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.engine.SkikoDesktopBackendConfig

/**
 * Desktop JVM actual of [BindSovereignGraphicsEnvironment]:
 * keeps [com.maxrave.simpmusic.DesktopFrameGovernor] as the sole window-focus/minimize
 * animation policy and syncs the AWT monitor refresh rate when enabled.
 *
 * Presentation pacing (#405 follow-up): the frame-clock feed under
 * `DesktopFrameGovernor` supplies cadence samples via `recordFramePacing`, so the
 * governor leaves `CONSERVATIVE_HOLD` on the first reliable tick. The governor's
 * unfocused 30 fps quantization is passed as the effective period (never read as
 * dropped frames); off-screen windows suspend the frame clock entirely. CPU draw
 * duration alone still never promotes.
 */
internal actual fun isSovereignPyramidSupported(): Boolean = false

internal actual fun scheduleSovereignVsyncFlush(onVsync: () -> Unit) {
    javax.swing.SwingUtilities.invokeLater { onVsync() }
}

@Composable
actual fun BindSovereignGraphicsEnvironment(enabled: Boolean) {
    if (!enabled) return
    LaunchedEffect(Unit) {
        SovereignGraphicsRuntime.reportDisplayRefreshRate(
            SkikoDesktopBackendConfig.currentDisplayRefreshRateHz(),
        )
    }
    PresentationPacingFeedEffect(
        periodMsProvider = {
            val intervalNanos = DesktopFrameGovernor.currentFrameIntervalNanos()
            if (intervalNanos > 0L) intervalNanos / 1_000_000.0 else null
        },
    )
}
