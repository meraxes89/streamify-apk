package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.maxrave.simpmusic.di.VaultThumbnailProviderAdapter
import com.maxrave.simpmusic.di.VaultUiRepositoryAdapter
import com.maxrave.simpmusic.expect.ui.fileSaverResult
import com.streamify.vault.api.VaultApi
import com.streamify.vault.ui.VaultUiHost
import com.streamify.vault.ui.VaultUiViewModel
import com.streamify.vault.ui.model.VaultUiItem
import org.koin.compose.koinInject

/**
 * Flag-gated host for the RFC-008 TeleDrive-based vault UI. Owns the plain-class
 * ViewModel's lifecycle (constructed here over the real VaultApi adapter, cleared
 * on dispose) and the sequential per-file save-dialog export queue (the platform
 * saver lives in composeApp expect/actuals, so exports are orchestrated here).
 */
@Composable
fun VaultUiHostScreen(modifier: Modifier = Modifier) {
    val vaultApi: VaultApi = koinInject()
    val viewModel =
        remember(vaultApi) {
            VaultUiViewModel(VaultUiRepositoryAdapter(vaultApi))
        }
    DisposableEffect(viewModel) {
        onDispose { viewModel.onCleared() }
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
    VaultUiHost(
        viewModel = viewModel,
        thumbnailProvider = thumbnailProvider,
        onExportItems = { files -> exportQueue = files },
        modifier = modifier,
    )
}