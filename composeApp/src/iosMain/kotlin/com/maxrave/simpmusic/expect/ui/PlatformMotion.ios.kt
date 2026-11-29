package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import platform.UIKit.UIAccessibilityIsReduceMotionEnabled

@Composable
actual fun rememberIsReducedMotionEnabled(): Boolean =
    remember { UIAccessibilityIsReduceMotionEnabled() }
