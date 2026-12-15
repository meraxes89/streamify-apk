package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavController
import com.maxrave.simpmusic.di.VaultThumbnailProviderAdapter
import com.maxrave.simpmusic.di.VaultUiRepositoryAdapter
import com.maxrave.simpmusic.expect.ui.fileSaverResult
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultGateDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultPreviewDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultWorkspaceDestination
import com.maxrave.simpmusic.viewModel.SharedViewModel
import com.streamify.vault.api.VaultApi
import com.streamify.vault.ui.VaultUiHost
import com.streamify.vault.ui.VaultUiViewModel
import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.model.toVaultUiItem
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Flag-gated host for the RFC-008 TeleDrive-based vault UI. Owns the plain-class
 * ViewModel's lifecycle (constructed here over the real VaultApi adapter, cleared
 * on dispose), the sequential per-file save-dialog export queue, preview
 * navigation to the existing preview screen, and quarantined playback via
 * [SharedViewModel.playVaultPrivateFile] (phase 2.8 integration seams).
 */
@Composable
fun VaultUiHostScreen(
    navController: NavController,
    modifier: Modifier = Modifier,
    initialFolderId: String? = null,
    sharedViewModel: SharedViewModel = koinInject(),
) {
    val vaultApi: VaultApi = koinInject()
    val viewModel =
        remember(vaultApi) {
            VaultUiViewModel(VaultUiRepositoryAdapter(vaultApi))
        }
    DisposableEffect(viewModel) {
        onDispose { viewModel.onCleared() }
    }
    LaunchedEffect(initialFolderId) {
        val folderId = initialFolderId ?: return@LaunchedEffect
        vaultApi.getFolderById(folderId)?.let { folder ->
            viewModel.openFolder(
                com.streamify.vault.api.VaultItem
                    .Folder(folder)
                    .toVaultUiItem(),
            )
        }
    }

    var exportQueue by remember { mutableStateOf<List<VaultUiItem>>(emptyList()) }
    val exportTarget = exportQueue.firstOrNull()
    val exportSaver =
        fileSaverResult(
            fileName = exportTarget?.name ?: "vault_export",
            mimeType = exportTarget?.mimeType ?: "application/octet-stream",
        ) { destinationUri ->
            val target = exportQueue.firstOrNull()
            exportQueue =
                if (destinationUri == null) {
                    emptyList()
                } else {
                    exportQueue.drop(1)
                }
            if (destinationUri != null && target != null) {
                viewModel.exportFile(target, destinationUri)
            }
        }
    LaunchedEffect(exportTarget?.id) {
        if (exportTarget != null) {
            exportSaver.launch()
        }
    }

    val thumbnailProvider =
        remember(vaultApi) {
            VaultThumbnailProviderAdapter(vaultApi)
        }
    val playScope = rememberCoroutineScope()
    VaultUiHost(
        viewModel = viewModel,
        thumbnailProvider = thumbnailProvider,
        onOpenPreview = { item ->
            navController.navigate(VaultPreviewDestination(item.id))
        },
        onPlayItem = { item ->
            playScope.launch {
                // Point lookup: a recent-100 search silently missed older files.
                vaultApi.getFileById(item.id)?.let { file ->
                    sharedViewModel.playVaultPrivateFile(file)
                }
            }
        },
        onVaultLocked = {
            navController.navigate(
                VaultGateDestination(targetFolderId = viewModel.uiState.value.folderId),
            ) {
                launchSingleTop = true
                popUpTo<VaultWorkspaceDestination> { inclusive = true }
            }
        },
        onExportItems = { files -> exportQueue = files },
        modifier = modifier,
    )
}