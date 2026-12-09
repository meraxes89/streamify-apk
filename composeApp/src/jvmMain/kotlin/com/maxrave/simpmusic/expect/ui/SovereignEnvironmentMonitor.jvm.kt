package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.engine.SkikoDesktopBackendConfig

/**
 * Desktop JVM actual of [BindSovereignGraphicsEnvironment]:
 * keeps [com.maxrave.simpmusic.DesktopFrameGovernor] as the sole window-focus/minimize
 * animation policy and syncs the AWT monitor refresh rate when enabled.
 *
 * Platform fallback (issue #405): Desktop/Skiko does not currently expose swap
 * / GPU presentation timestamps here, so Compose `sovereignFrameTiming` only
 * reports CPU draw traversal (`recordCpuDrawDuration`) and `TierGovernor`
 * explicitly holds [com.streamify.graphics.governor.TimingFallbackMode.CONSERVATIVE_HOLD]
 * (never promoting to `Tier1_Ultra` on CPU draw duration alone).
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
}
