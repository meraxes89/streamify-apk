package com.streamify.navigation

import androidx.compose.runtime.Composable

@Composable
actual fun InstallPlatformBackBridge(coordinator: BackPriorityCoordinator) {
    // Desktop dispatches through DesktopBackHandlerRegistry -> coordinator.dispatchBack().
}