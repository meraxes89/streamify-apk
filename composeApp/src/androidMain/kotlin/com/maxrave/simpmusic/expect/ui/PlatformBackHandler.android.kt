package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import com.streamify.navigation.BackLayer
import com.streamify.navigation.CoordinatorBackHandler

@Composable
internal actual fun PlatformBackHandler(
    layer: BackLayer,
    enabled: Boolean,
    onBack: () -> Unit,
) {
    CoordinatorBackHandler(layer = layer, enabled = enabled, onBack = onBack)
}

@Composable
internal actual fun BindNavigationBackHandler(
    navController: NavHostController,
) {
}

