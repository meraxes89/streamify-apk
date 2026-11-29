package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

@Composable
actual fun rememberIsReducedMotionEnabled(): Boolean =
    remember { java.lang.Boolean.getBoolean("streamify.reduceMotion") }
