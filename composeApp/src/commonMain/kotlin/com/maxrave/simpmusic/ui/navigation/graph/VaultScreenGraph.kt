package com.maxrave.simpmusic.ui.navigation.graph

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.toRoute
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultGateDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultPreviewDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultStorageSettingsDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultWorkspaceDestination
import com.maxrave.simpmusic.ui.screen.vault.VaultGateScreen
import com.maxrave.simpmusic.ui.screen.vault.VaultPreviewScreen
import com.maxrave.simpmusic.ui.screen.vault.VaultStorageSettingsScreen
import com.maxrave.simpmusic.ui.screen.vault.VaultWorkspaceScreen
import com.streamify.navigation.streamifyComposable

@ExperimentalMaterial3Api
fun NavGraphBuilder.vaultScreenGraph(navController: NavController) {
    streamifyComposable<VaultGateDestination> { entry ->
        val data = entry.toRoute<VaultGateDestination>()
        VaultGateScreen(
            navController = navController,
            targetFolderId = data.targetFolderId,
        )
    }
    streamifyComposable<VaultWorkspaceDestination> { entry ->
        val data = entry.toRoute<VaultWorkspaceDestination>()
        VaultWorkspaceScreen(
            innerPadding = LocalNavInnerPadding.current,
            navController = navController,
            initialFolderId = data.folderId,
        )
    }
    streamifyComposable<VaultPreviewDestination> { entry ->
        val data = entry.toRoute<VaultPreviewDestination>()
        VaultPreviewScreen(
            navController = navController,
            fileId = data.fileId,
        )
    }
    streamifyComposable<VaultStorageSettingsDestination> {
        VaultStorageSettingsScreen(
            innerPadding = LocalNavInnerPadding.current,
            navController = navController,
        )
    }
}