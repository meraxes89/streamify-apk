package com.streamify.vault.ui.shell

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.VaultInputSource
import com.streamify.vault.ui.VaultUiScreen
import com.streamify.vault.ui.VaultUiState
import com.streamify.vault.ui.VaultUiViewModel
import com.streamify.vault.ui.fake.FakeVaultThumbnailProvider
import com.streamify.vault.ui.files.VaultFilesScreen
import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.model.VaultUiSection
import com.streamify.vault.ui.model.VaultUiSort
import com.streamify.vault.ui.seam.VaultThumbnailProvider
import com.streamify.vault.ui.theme.VaultDimens
import com.streamify.vault.ui.theme.VaultTheme
import com.streamify.vault.ui.thumbnail.rememberVaultThumbnailLoader
import com.streamify.vault.ui.transfers.VaultTransfersScreen
import com.streamify.vault.ui.util.vaultSectionGlyph
import com.streamify.vault.ui.util.vaultSectionLabel

/**
 * Phase-1 host: themed shell that picks rail (≥600dp) vs bottom bar by width and
 * renders the files browser for the ViewModel's current section. The composeApp
 * wrapper (flag-gated) owns ViewModel lifecycle; this composable is stateless
 * below the ViewModel — collect state here, pass lambdas down.
 */
@Composable
fun VaultUiHost(
    viewModel: VaultUiViewModel,
    thumbnailProvider: VaultThumbnailProvider = FakeVaultThumbnailProvider(),
    onOpenPreview: (VaultUiItem) -> Unit = {},
    onPlayItem: (VaultUiItem) -> Unit = {},
    onExportItems: (List<VaultUiItem>) -> Unit = {},
    onVaultLocked: () -> Unit = {},
    onAddFiles: () -> Unit = {},
    onAddFolder: () -> Unit = {},
    onOpenStorageSettings: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val imageLoader = rememberVaultThumbnailLoader(thumbnailProvider)
    LaunchedEffect(state.isLocked) {
        if (state.isLocked) {
            // Decrypted thumbnails must not survive a lock in the memory cache.
            imageLoader.memoryCache?.clear()
            onVaultLocked()
        }
    }
    VaultTheme {
        Column(modifier = modifier.fillMaxSize()) {
            state.errorMessage?.let { message ->
                VaultErrorBanner(message = message, onDismiss = viewModel::clearError)
            }
            VaultUiShell(
                state = state,
                onSectionSelected = viewModel::selectSection,
                onToggleRailCollapsed = viewModel::toggleRailCollapsed,
                onToggleStarred = viewModel::toggleStarred,
                onOpenFolder = viewModel::openFolder,
                onNavigateUp = viewModel::navigateUp,
                onOpenPreview = onOpenPreview,
                onPlayItem = onPlayItem,
                onDownloadItem = viewModel::downloadItem,
                onEvictItem = viewModel::evictItem,
                onTrashItem = viewModel::trashItem,
                onRestoreItem = viewModel::restoreItem,
                onMoveItemTo = viewModel::moveItemTo,
                onToggleGridMode = viewModel::toggleGridMode,
                onZoomIn = viewModel::zoomIn,
                onZoomOut = viewModel::zoomOut,
                onToggleSelection = viewModel::toggleSelection,
                onSelectRangeTo = viewModel::selectRangeTo,
                onClearSelection = viewModel::clearSelection,
                onSelectAllVisible = viewModel::selectAllVisible,
                onStarSelection = viewModel::starSelection,
                onDownloadSelection = viewModel::downloadSelection,
                onExportItems = onExportItems,
                onTrashSelection = viewModel::trashSelection,
                onRestoreSelection = viewModel::restoreSelection,
                onMoveSelectionTo = viewModel::moveSelectionTo,
                onSearchTextChange = viewModel::setSearchText,
                onCategorySelected = viewModel::setCategory,
                onSortSelected = viewModel::setSort,
                onOpenTransfers = { viewModel.setScreen(VaultUiScreen.TRANSFERS) },
                onCloseTransfers = { viewModel.setScreen(VaultUiScreen.BROWSE) },
                onPauseTransfer = viewModel::pauseTransfer,
                onResumeTransfer = viewModel::resumeTransfer,
                onCancelTransfer = viewModel::cancelTransfer,
                onDropSources = viewModel::importDroppedSources,
                onRenameItem = { item, name -> viewModel.renameItem(item, name) },
                onCreateFolder = viewModel::createFolder,
                onEmptyTrash = viewModel::emptyTrash,
                onAddFiles = onAddFiles,
                onAddFolder = onAddFolder,
                onOpenStorageSettings = onOpenStorageSettings,
                onNavigateToCrumb = viewModel::navigateToCrumb,
                imageLoader = imageLoader,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun VaultErrorBanner(
    message: String,
    onDismiss: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier
                    .padding(horizontal = VaultDimens.lg, vertical = VaultDimens.xs)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.semantics { contentDescription = "Dismiss error" },
            ) {
                Text(text = "Dismiss")
            }
        }
    }
}

@Composable
fun VaultUiShell(
    state: VaultUiState,
    onSectionSelected: (VaultUiSection) -> Unit,
    onToggleRailCollapsed: () -> Unit,
    onToggleStarred: (VaultUiItem) -> Unit,
    onOpenFolder: (VaultUiItem) -> Unit = {},
    onNavigateUp: () -> Unit = {},
    onOpenPreview: (VaultUiItem) -> Unit = {},
    onPlayItem: (VaultUiItem) -> Unit = {},
    onDownloadItem: (VaultUiItem) -> Unit = {},
    onEvictItem: (VaultUiItem) -> Unit = {},
    onTrashItem: (VaultUiItem) -> Unit = {},
    onRestoreItem: (VaultUiItem) -> Unit = {},
    onMoveItemTo: (VaultUiItem, String?) -> Unit = { _, _ -> },
    onToggleGridMode: () -> Unit = {},
    onZoomIn: () -> Unit = {},
    onZoomOut: () -> Unit = {},
    onToggleSelection: (VaultUiItem) -> Unit = {},
    onSelectRangeTo: (VaultUiItem) -> Unit = {},
    onClearSelection: () -> Unit = {},
    onSelectAllVisible: () -> Unit = {},
    onStarSelection: () -> Unit = {},
    onDownloadSelection: () -> Unit = {},
    onExportItems: (List<VaultUiItem>) -> Unit = {},
    onTrashSelection: () -> Unit = {},
    onRestoreSelection: () -> Unit = {},
    onMoveSelectionTo: (String?) -> Unit = {},
    onSearchTextChange: (String) -> Unit = {},
    onCategorySelected: (MediaCategory?) -> Unit = {},
    onSortSelected: (VaultUiSort) -> Unit = {},
    onOpenTransfers: () -> Unit = {},
    onCloseTransfers: () -> Unit = {},
    onPauseTransfer: (String) -> Unit = {},
    onResumeTransfer: (String) -> Unit = {},
    onCancelTransfer: (String) -> Unit = {},
    onDropSources: (List<VaultInputSource>) -> Unit = {},
    onRenameItem: (VaultUiItem, String) -> Unit = { _, _ -> },
    onCreateFolder: (String) -> Unit = {},
    onEmptyTrash: () -> Unit = {},
    onAddFiles: () -> Unit = {},
    onAddFolder: () -> Unit = {},
    onOpenStorageSettings: () -> Unit = {},
    onNavigateToCrumb: (Int) -> Unit = {},
    imageLoader: ImageLoader? = null,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = modifier.fillMaxSize(),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useRail = maxWidth >= 600.dp
            Row(modifier = Modifier.fillMaxSize()) {
                if (useRail) {
                    VaultSectionRail(
                        section = state.section,
                        collapsed = state.railCollapsed,
                        quota = state.quota,
                        onSectionSelected = onSectionSelected,
                        onToggleCollapsed = onToggleRailCollapsed,
                    )
                }
                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    if (state.screen == VaultUiScreen.TRANSFERS) {
                        VaultTransfersScreen(
                            transfers = state.transfers,
                            onBack = onCloseTransfers,
                            onPause = onPauseTransfer,
                            onResume = onResumeTransfer,
                            onCancel = onCancelTransfer,
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        VaultFilesScreen(
                            state = state,
                            onToggleStarred = onToggleStarred,
                            onOpenFolder = onOpenFolder,
                            onNavigateUp = onNavigateUp,
                            onOpenPreview = onOpenPreview,
                            onPlayItem = onPlayItem,
                            onDownloadItem = onDownloadItem,
                            onEvictItem = onEvictItem,
                            onTrashItem = onTrashItem,
                            onRestoreItem = onRestoreItem,
                            onMoveItemTo = onMoveItemTo,
                            onToggleGridMode = onToggleGridMode,
                            onZoomIn = onZoomIn,
                            onZoomOut = onZoomOut,
                            onToggleSelection = onToggleSelection,
                            onSelectRangeTo = onSelectRangeTo,
                            onClearSelection = onClearSelection,
                            onSelectAllVisible = onSelectAllVisible,
                            onStarSelection = onStarSelection,
                            onDownloadSelection = onDownloadSelection,
                            onExportItems = onExportItems,
                            onTrashSelection = onTrashSelection,
                            onRestoreSelection = onRestoreSelection,
                            onMoveSelectionTo = onMoveSelectionTo,
                            onSearchTextChange = onSearchTextChange,
                            onCategorySelected = onCategorySelected,
                            onSortSelected = onSortSelected,
                            onOpenTransfers = onOpenTransfers,
                            onDropSources = onDropSources,
                            onRenameItem = onRenameItem,
                            onCreateFolder = onCreateFolder,
                            onEmptyTrash = onEmptyTrash,
                            onAddFiles = onAddFiles,
                            onAddFolder = onAddFolder,
                            onOpenStorageSettings = onOpenStorageSettings,
                            onNavigateToCrumb = onNavigateToCrumb,
                            imageLoader = imageLoader,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (!useRail) {
                        VaultBottomBar(
                            section = state.section,
                            onSectionSelected = onSectionSelected,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultBottomBar(
    section: VaultUiSection,
    onSectionSelected: (VaultUiSection) -> Unit,
) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        VaultUiSection.entries.forEach { entry ->
            NavigationBarItem(
                selected = entry == section,
                onClick = { onSectionSelected(entry) },
                icon = { Text(text = vaultSectionGlyph(entry)) },
                label = { Text(text = vaultSectionLabel(entry)) },
            )
        }
    }
}