package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable

/**
 * iOS actual of [BindSovereignGraphicsEnvironment]: `GraphicsEnvironmentBridge.ios.kt`
 * already attaches `NSProcessInfo` thermal/LPM observers and `UIScreen` cadence
 * inside `:streamify-modules:streamify-graphics`.
 *
 * Platform fallback (issue #405): until a Metal / `CADisplayLink` presentation
 * hook supplies `recordFramePacing`, Compose `sovereignFrameTiming` reports CPU
 * draw traversal only and `TierGovernor` stays in
 * [com.streamify.graphics.governor.TimingFallbackMode.CONSERVATIVE_HOLD]
 * (holding `Tier2_Balanced` or thermal/LPM clamp without CPU-only promotion).
 */
internal actual fun isSovereignPyramidSupported(): Boolean = false

internal actual fun scheduleSovereignVsyncFlush(onVsync: () -> Unit) = Unit

@Composable
actual fun BindSovereignGraphicsEnvironment(enabled: Boolean) = Unit
