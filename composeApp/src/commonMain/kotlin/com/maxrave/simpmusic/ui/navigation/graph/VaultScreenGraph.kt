package com.maxrave.simpmusic.ui.navigation.graph

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.toRoute
import com.maxrave.simpmusic.di.VaultUiFeatureFlags
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultGateDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultPreviewDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultStorageSettingsDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultWorkspaceDestination
import com.maxrave.simpmusic.ui.screen.vault.VaultGateScreen
import com.maxrave.simpmusic.ui.screen.vault.VaultPreviewScreen
import com.maxrave.simpmusic.ui.screen.vault.VaultStorageSettingsScreen
import com.maxrave.simpmusic.ui.screen.vault.VaultUiHostScreen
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
        // RFC-008: TeleDrive-based UI behind a flag (default on since phase 3.4 cutover;
        // false falls back to the pre-TeleDrive workspace).
        val newUiEnabled by VaultUiFeatureFlags.vaultNewUiEnabled.collectAsStateWithLifecycle()
        if (newUiEnabled) {
            VaultUiHostScreen(
                navController = navController,
                modifier = Modifier.padding(LocalNavInnerPadding.current),
                initialFolderId = data.folderId,
            )
        } else {
            VaultWorkspaceScreen(
                innerPadding = LocalNavInnerPadding.current,
                navController = navController,
                initialFolderId = data.folderId,
            )
        }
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