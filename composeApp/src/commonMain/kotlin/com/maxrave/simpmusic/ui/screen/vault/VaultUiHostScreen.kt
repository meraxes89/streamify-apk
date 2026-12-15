package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavController
import com.maxrave.simpmusic.di.VaultThumbnailProviderAdapter
import com.maxrave.simpmusic.di.VaultUiRepositoryAdapter
import com.maxrave.simpmusic.expect.ui.fileSaverResult
import com.maxrave.simpmusic.expect.ui.rememberVaultFolderPicker
import com.maxrave.simpmusic.expect.ui.rememberVaultSourcePicker
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultGateDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultPreviewDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultStorageSettingsDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultWorkspaceDestination
import com.maxrave.simpmusic.viewModel.SharedViewModel
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.VaultApi
import com.streamify.vault.ui.VaultUiScreen
import com.streamify.vault.ui.VaultUiState
import com.streamify.vault.ui.VaultUiViewModel
import com.streamify.vault.ui.model.VaultSelectionState
import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.model.VaultUiSection
import com.streamify.vault.ui.model.VaultUiSort
import com.streamify.vault.ui.model.toVaultUiItem
import com.streamify.vault.ui.shell.VaultUiHost
import com.streamify.vault.ui.util.sanitizeVaultExportFileName
import com.streamify.vault.ui.util.sanitizeVaultExportMimeType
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
    // Browse state survives leaving composition (preview navigation, rotation):
    // the plain-class VM is recreated from the saveable snapshot instead of
    // resetting to root, and its scope is only cancelled on final dispose.
    var restoreParts by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    val restoredState =
        restoreParts
            .takeIf { it.isNotEmpty() }
            ?.let { parts -> vaultUiStateFromRestoreParts(parts) }
    val viewModel =
        remember(vaultApi) {
            VaultUiViewModel(
                VaultUiRepositoryAdapter(vaultApi),
                initialState = restoredState ?: VaultUiState(),
            )
        }
    LaunchedEffect(viewModel) {
        viewModel.uiState.collect { state -> restoreParts = state.sanitizedForRestore().toRestoreParts() }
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
    val exportScope = rememberCoroutineScope()
    val exportSaver =
        fileSaverResult(
            fileName = sanitizeVaultExportFileName(exportTarget?.name ?: "vault_export"),
            mimeType = sanitizeVaultExportMimeType(exportTarget?.mimeType),
        ) { destinationUri ->
            val target = exportQueue.firstOrNull()
            if (destinationUri == null) {
                // Cancelled save: drop the whole queue (Android saver now calls
                // back null instead of never calling back — see FilePicker.android).
                exportQueue = emptyList()
            } else if (target != null) {
                // Advance only AFTER this export finishes: overlapping exports
                // of one file would race the same engine .part path.
                exportScope.launch {
                    viewModel.exportFile(target, destinationUri).join()
                    val current = exportQueue
                    val index =
                        current
                            .indexOfFirst { it === target }
                            .takeIf { it >= 0 }
                            ?: current.indexOfFirst { it.id == target.id }
                    if (index >= 0) {
                        exportQueue = current.toMutableList().apply { removeAt(index) }
                    }
                }
            }
        }
    LaunchedEffect(exportTarget?.id, exportQueue.size) {
        if (exportTarget != null) {
            exportSaver.launch()
        }
    }

    val thumbnailProvider =
        remember(vaultApi) {
            VaultThumbnailProviderAdapter(vaultApi)
        }
    val playScope = rememberCoroutineScope()
    val sourcePicker =
        rememberVaultSourcePicker { sources ->
            if (sources.isNotEmpty()) viewModel.importDroppedSources(sources)
        }
    val folderPicker =
        rememberVaultFolderPicker { sources ->
            if (sources.isNotEmpty()) viewModel.importDroppedSources(sources)
        }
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
        onAddFiles = { sourcePicker.launch() },
        onAddFolder = { folderPicker.launch() },
        onOpenStorageSettings = { navController.navigate(VaultStorageSettingsDestination) },
        modifier = modifier,
    )
}

/** Transient fields never survive a restore; catalog data re-emits from the engine. */
private fun VaultUiState.sanitizedForRestore(): VaultUiState =
    copy(
        items = emptyList(),
        folders = emptyList(),
        transfers = emptyList(),
        selection = VaultSelectionState(),
        quota = null,
        syncLabel = null,
        errorMessage = null,
        bulkInFlight = false,
        isLocked = false,
        isLoading = true,
    )

/**
 * Encodes browse state as saveable string parts: enums as names, booleans as
 * "0"/"1", zoom as digits, then folder-stack id/name/parentId triples. Lets
 * the plain-class VM survive preview navigation and rotation without an
 * AndroidX ViewModel in the vault-ui module (auto-saved List<String> state).
 */
private fun VaultUiState.toRestoreParts(): List<String> =
    buildList {
        add(screen.name)
        add(section.name)
        add(searchText)
        add(category?.name.orEmpty())
        add(sort.name)
        add(if (railCollapsed) "1" else "0")
        add(if (isGridMode) "1" else "0")
        add(zoomIndex.toString())
        folderPath.forEach { crumb ->
            add(crumb.id)
            add(crumb.name)
            add(crumb.parentId.orEmpty())
        }
    }

private fun vaultUiStateFromRestoreParts(parts: List<String>): VaultUiState =
    VaultUiState(
        screen = VaultUiScreen.entries.firstOrNull { it.name == parts.getOrNull(0) } ?: VaultUiScreen.BROWSE,
        section = VaultUiSection.entries.firstOrNull { it.name == parts.getOrNull(1) } ?: VaultUiSection.FILES,
        searchText = parts.getOrElse(2) { "" },
        category =
            parts
                .getOrElse(3) { "" }
                .takeIf { it.isNotEmpty() }
                ?.let { name -> MediaCategory.entries.firstOrNull { it.name == name } },
        sort = VaultUiSort.entries.firstOrNull { it.name == parts.getOrNull(4) } ?: VaultUiSort.NAME_ASC,
        railCollapsed = parts.getOrNull(5) == "1",
        isGridMode = parts.getOrNull(6) != "0",
        zoomIndex = parts.getOrNull(7)?.toIntOrNull() ?: 2,
        folderPath =
            parts
                .drop(8)
                .chunked(3)
                .map { triple ->
                    VaultUiItem(
                        id = triple.getOrElse(0) { "" },
                        name = triple.getOrElse(1) { "" },
                        isFolder = true,
                        category = MediaCategory.OTHER,
                        sizeBytes = 0L,
                        parentId = triple.getOrElse(2) { "" }.takeIf { it.isNotEmpty() },
                    )
                }.filter { it.id.isNotEmpty() },
    )