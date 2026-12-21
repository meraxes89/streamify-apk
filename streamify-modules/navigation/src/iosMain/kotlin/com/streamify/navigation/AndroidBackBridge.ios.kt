package com.streamify.navigation

import androidx.compose.runtime.Composable

@Composable
actual fun InstallPlatformBackBridge(coordinator: BackPriorityCoordinator) {
    // iOS dispatches through IosBackHandlerRegistry -> coordinator.dispatchBack().
}