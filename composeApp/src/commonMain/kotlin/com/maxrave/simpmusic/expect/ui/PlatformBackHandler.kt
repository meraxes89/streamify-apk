package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import com.streamify.navigation.BackLayer

@Composable
internal expect fun PlatformBackHandler(
    layer: BackLayer,
    enabled: Boolean,
    onBack: () -> Unit,
)

@Composable
internal expect fun BindNavigationBackHandler(
    navController: NavHostController,
)

