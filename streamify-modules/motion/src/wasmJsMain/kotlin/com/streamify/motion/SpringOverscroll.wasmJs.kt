package com.streamify.motion

import androidx.compose.foundation.OverscrollEffect
import androidx.compose.runtime.Composable

@Composable
actual fun rememberPlatformOverscrollEffect(): OverscrollEffect? =
    rememberSpringOverscrollEffect()
