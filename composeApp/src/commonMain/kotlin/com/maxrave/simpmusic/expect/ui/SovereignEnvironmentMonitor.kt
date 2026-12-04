package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable

/**
 * Attaches platform thermal, Low Power Mode, and display refresh rate observers
 * to [com.streamify.graphics.api.SovereignGraphicsRuntime] strictly while [enabled]
 * is `true`. Detaches cleanly when `sovereignGraphicsBeta` flips off.
 */
@Composable
expect fun BindSovereignGraphicsEnvironment(enabled: Boolean)

/**
 * Whether the current platform supports the shared downsampled `GraphicsLayer`
 * blur pyramid (Android API 31+; `false` on API 26–30 and on Skiko targets
 * which use `GlassBackdropSnapshot` instead).
 */
internal expect fun isSovereignPyramidSupported(): Boolean

/**
 * Schedules a one-shot vsync callback for trailing-edge pyramid flush when a
 * high-refresh cadence skips an update frame.
 */
internal expect fun scheduleSovereignVsyncFlush(onVsync: () -> Unit)
