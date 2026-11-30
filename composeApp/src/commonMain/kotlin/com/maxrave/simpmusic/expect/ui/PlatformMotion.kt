package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable

/** Returns true when the host OS / browser prefers reduced motion. */
@Composable
expect fun rememberIsReducedMotionEnabled(): Boolean
