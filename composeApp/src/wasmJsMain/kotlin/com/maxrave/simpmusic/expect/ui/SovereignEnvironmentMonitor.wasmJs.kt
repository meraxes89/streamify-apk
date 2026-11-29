package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable

/**
 * Conservative no-op on Web/Wasm.
 *
 * Platform fallback (issue #405): Web/Wasm does not expose GPU/swap completion
 * timestamps, so Compose `sovereignFrameTiming` records CPU draw traversal
 * only and `TierGovernor` holds
 * [com.streamify.graphics.governor.TimingFallbackMode.CONSERVATIVE_HOLD].
 */
@Composable
actual fun BindSovereignGraphicsEnvironment(enabled: Boolean) = Unit
