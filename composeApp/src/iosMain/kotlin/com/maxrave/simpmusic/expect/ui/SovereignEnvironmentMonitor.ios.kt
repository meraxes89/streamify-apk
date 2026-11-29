package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable

/**
 * iOS actual of [BindSovereignGraphicsEnvironment]: `GraphicsEnvironmentBridge.ios.kt`
 * already attaches `NSProcessInfo` thermal/LPM observers and `UIScreen` cadence
 * inside `:streamify-modules:streamify-graphics`.
 */
@Composable
actual fun BindSovereignGraphicsEnvironment(enabled: Boolean) = Unit
