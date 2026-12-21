package com.streamify.navigation

import androidx.compose.runtime.Composable

@Composable
actual fun InstallPlatformBackBridge(coordinator: BackPriorityCoordinator) {
    // WasmJS dispatches through WebBackHandlerRegistry -> coordinator.dispatchBack().
}