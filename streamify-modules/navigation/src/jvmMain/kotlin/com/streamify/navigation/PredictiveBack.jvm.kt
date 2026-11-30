package com.streamify.navigation

import androidx.compose.runtime.Composable

@Composable
actual fun PlatformPredictiveBackHandler(
    enabled: Boolean,
    onProgress: (Float) -> Unit,
    onCancel: () -> Unit,
    onCommit: () -> Unit,
) {
    LocalFallbackBackHandler.current?.invoke(enabled, onCommit)
}
