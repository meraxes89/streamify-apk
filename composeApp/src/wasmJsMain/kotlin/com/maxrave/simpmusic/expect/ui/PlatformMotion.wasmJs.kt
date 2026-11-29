package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.browser.window

@Composable
actual fun rememberIsReducedMotionEnabled(): Boolean =
    remember {
        runCatching {
            window.matchMedia("(prefers-reduced-motion: reduce)").matches
        }.getOrDefault(false)
    }
