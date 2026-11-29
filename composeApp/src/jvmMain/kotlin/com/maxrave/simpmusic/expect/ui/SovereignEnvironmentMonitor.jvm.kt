package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.engine.SkikoDesktopBackendConfig

/**
 * Desktop JVM actual of [BindSovereignGraphicsEnvironment]:
 * keeps [com.maxrave.simpmusic.DesktopFrameGovernor] as the sole window-focus/minimize
 * animation policy and syncs the AWT monitor refresh rate when enabled.
 */
@Composable
actual fun BindSovereignGraphicsEnvironment(enabled: Boolean) {
    if (!enabled) return
    LaunchedEffect(Unit) {
        SovereignGraphicsRuntime.reportDisplayRefreshRate(
            SkikoDesktopBackendConfig.currentDisplayRefreshRateHz(),
        )
    }
}
