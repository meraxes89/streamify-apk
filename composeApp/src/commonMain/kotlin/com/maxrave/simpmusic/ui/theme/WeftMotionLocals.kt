package com.maxrave.simpmusic.ui.theme

import androidx.compose.runtime.compositionLocalOf

/**
 * True while audio playback is actively advancing (`mediaPlayerState.isPlaying`).
 * Consumed by ambient indicators (e.g., `SireenBrandingBadge`, `AudioPlayingIndicator`)
 * to park `WeftWakeLease` animations at 0 Hz when paused.
 */
val LocalPlaybackActive = compositionLocalOf { false }

/**
 * Draw-phase / frame-phase scroll activity reader (`LazyListState.isScrollInProgress`).
 * Read inside `doFrame` / `graphicsLayer` / `Canvas`, never during composition, so
 * decorative Home shelf animations suspend during flings without triggering recomposition.
 */
val LocalWeftScrollActive = compositionLocalOf<() -> Boolean> { { false } }
