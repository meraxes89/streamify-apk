package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.mapSaver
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
import com.streamify.vault.ui.VaultUiHost
import com.streamify.vault.ui.VaultUiScreen
import com.streamify.vault.ui.VaultUiState
import com.streamify.vault.ui.VaultUiViewModel
import com.streamify.vault.ui.model.VaultSelectionState
import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.model.VaultUiSection
import com.streamify.vault.ui.model.VaultUiSort
import com.streamify.vault.ui.model.toVaultUiItem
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
    var restoredState by rememberSaveable(saver = vaultUiRestoreSaver) {
        mutableStateOf<VaultUiState?>(null)
    }
    val viewModel =
        remember(vaultApi) {
            VaultUiViewModel(
                VaultUiRepositoryAdapter(vaultApi),
                initialState = restoredState ?: VaultUiState(),
            )
        }
    LaunchedEffect(viewModel) {
        viewModel.uiState.collect { restoredState = it.sanitizedForRestore() }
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
 * Saveable snapshot of browse state (enums as names, folder stack flattened to
 * id/name/parentId triples). Lets the plain-class VM survive preview navigation
 * and rotation without an AndroidX ViewModel in the vault-ui module.
 */
private val vaultUiRestoreSaver =
    mapSaver<VaultUiState?>(
        save = { state ->
            state?.let { state ->
                mapOf(
                    "screen" to state.screen.name,
                    "section" to state.section.name,
                    "search" to state.searchText,
                    "category" to state.category?.name,
                    "sort" to state.sort.name,
                    "rail" to state.railCollapsed,
                    "grid" to state.isGridMode,
                    "zoom" to state.zoomIndex,
                    "path" to state.folderPath.flatMap { listOf(it.id, it.name, it.parentId.orEmpty()) },
                )
            } ?: emptyMap()
        },
        restore = restore@{ saved ->
            if (saved.isEmpty()) return@restore null
            val pathParts = (saved["path"] as? List<*>)?.map { it.toString() }.orEmpty()
            VaultUiState(
                screen = enumOrDefault<VaultUiScreen>(saved["screen"], VaultUiScreen.BROWSE),
                section = enumOrDefault<VaultUiSection>(saved["section"], VaultUiSection.FILES),
                folderPath =
                    pathParts
                        .chunked(3)
                        .map { parts ->
                            VaultUiItem(
                                id = parts.getOrElse(0) { "" },
                                name = parts.getOrElse(1) { "" },
                                isFolder = true,
                                category = MediaCategory.OTHER,
                                sizeBytes = 0L,
                                parentId = parts.getOrElse(2) { "" }.takeIf { it.isNotEmpty() },
                            )
                        }.filter { it.id.isNotEmpty() },
                searchText = saved["search"] as? String ?: "",
                category = (saved["category"] as? String)?.let { name -> enumOrNull<MediaCategory>(name) },
                sort = enumOrDefault<VaultUiSort>(saved["sort"], VaultUiSort.NAME_ASC),
                railCollapsed = saved["rail"] as? Boolean ?: false,
                isGridMode = saved["grid"] as? Boolean ?: true,
                zoomIndex = saved["zoom"] as? Int ?: 2,
            )
        },
    )

private inline fun <reified T : Enum<T>> enumOrDefault(
    saved: Any?,
    default: T,
): T = enumOrNull<T>(saved as? String) ?: default

private inline fun <reified T : Enum<T>> enumOrNull(name: String?): T? = name?.let { runCatching { enumValueOf<T>(it) }.getOrNull() }