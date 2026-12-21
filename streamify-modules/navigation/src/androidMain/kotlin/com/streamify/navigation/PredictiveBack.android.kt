package com.streamify.navigation

import androidx.compose.runtime.Composable

@Composable
actual fun PlatformPredictiveBackHandler(
    layer: BackLayer,
    enabled: Boolean,
    onProgress: (Float) -> Unit,
    onCancel: () -> Unit,
    onCommit: () -> Unit,
) {
    CoordinatorPredictiveBackHandler(
        layer = layer,
        enabled = enabled,
        onProgress = onProgress,
        onCancel = onCancel,
        onCommit = onCommit,
    )
}