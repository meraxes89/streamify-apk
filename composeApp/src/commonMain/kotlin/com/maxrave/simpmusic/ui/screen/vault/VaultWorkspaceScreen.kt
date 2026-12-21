package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.maxrave.simpmusic.expect.ui.PlatformBackHandler
import com.maxrave.simpmusic.expect.ui.VaultDropTargetEffect
import com.maxrave.simpmusic.expect.ui.fileSaverResult
import com.maxrave.simpmusic.expect.ui.rememberVaultFolderPicker
import com.maxrave.simpmusic.expect.ui.rememberVaultSourcePicker
import com.maxrave.simpmusic.ui.icon.Add
import com.maxrave.simpmusic.ui.icon.ArrowForwardIos
import com.maxrave.simpmusic.ui.icon.Delete
import com.maxrave.simpmusic.ui.icon.Memory
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultGateDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultPreviewDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultStorageSettingsDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultWorkspaceDestination
import com.maxrave.simpmusic.ui.theme.AppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.LocalAppWindowSizeClass
import com.maxrave.simpmusic.viewModel.SharedViewModel
import com.maxrave.simpmusic.viewModel.vault.VaultBreadcrumb
import com.maxrave.simpmusic.viewModel.vault.VaultWorkspaceSection
import com.maxrave.simpmusic.viewModel.vault.VaultWorkspaceViewModel
import com.streamify.vault.api.TransferDirection
import com.streamify.vault.api.TransferStatus
import com.streamify.vault.api.VaultFile
import com.streamify.vault.api.VaultFolder
import com.streamify.vault.api.VaultItem
import com.streamify.vault.api.VaultUnlockState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultWorkspaceScreen(
    innerPadding: PaddingValues,
    navController: NavController,
    initialFolderId: String? = null,
    viewModel: VaultWorkspaceViewModel = koinViewModel(),
    sharedViewModel: SharedViewModel = koinInject(),
) {
    val windowClass = LocalAppWindowSizeClass.current
    val density = LocalDensity.current
    val hazeState = rememberHazeState()
    val snackbarHostState = remember { SnackbarHostState() }
    val searchFocusRequester = remember { FocusRequester() }
    // Scroll states hoisted here (#642) so the header can freeze Haze blur while scrolling
    // and so grid/list positions survive mode toggles.
    val gridState = rememberLazyGridState()
    val listState = rememberLazyListState()
    val browserScrolling by remember(gridState, listState) {
        derivedStateOf { gridState.isScrollInProgress || listState.isScrollInProgress }
    }
    val hapticFeedback = LocalHapticFeedback.current

    val section by viewModel.section.collectAsStateWithLifecycle()
    val breadcrumbs by viewModel.breadcrumbs.collectAsStateWithLifecycle()
    val sort by viewModel.sort.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val selectedCategory by viewModel.selectedCategory.collectAsStateWithLifecycle()
    val isGridMode by viewModel.isGridMode.collectAsStateWithLifecycle()
    val selectedFolderIds by viewModel.selectedFolderIds.collectAsStateWithLifecycle()
    val selectedFileIds by viewModel.selectedFileIds.collectAsStateWithLifecycle()
    val inspectedItem by viewModel.inspectedItem.collectAsStateWithLifecycle()
    val items by viewModel.items.collectAsStateWithLifecycle()
    val quotaSnapshot by viewModel.quotaSnapshot.collectAsStateWithLifecycle()
    val transfers by viewModel.transfers.collectAsStateWithLifecycle()
    val unlockState by viewModel.unlockState.collectAsStateWithLifecycle()
    val syncStatus by viewModel.syncStatus.collectAsStateWithLifecycle()
    val lastStatusMessage by viewModel.lastStatusMessage.collectAsStateWithLifecycle()

    val sourcePicker = rememberVaultSourcePicker { sources -> viewModel.enqueueUploads(sources) }
    val folderPicker = rememberVaultFolderPicker { sources -> viewModel.enqueueUploads(sources) }
    VaultDropTargetEffect { sources -> viewModel.enqueueUploads(sources) }

    // "Save a copy outside Streamify" queue: one save dialog per file, sequential.
    // Cancelling a dialog aborts the rest of the queue.
    var exportQueue by remember { mutableStateOf<List<VaultFile>>(emptyList()) }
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
    LaunchedEffect(exportTarget?.fileId) {
        if (exportTarget != null) {
            exportSaver.launch()
        }
    }

    var showCreateMenu by remember { mutableStateOf(false) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var showTransferCenter by rememberSaveable { mutableStateOf(false) }
    var renamingItem by remember { mutableStateOf<VaultItem?>(null) }
    var showMoveSheet by remember { mutableStateOf(false) }
    var moveInspectorItem by remember { mutableStateOf<VaultItem?>(null) }
    var showEmptyTrashConfirm by remember { mutableStateOf(false) }
    var headerHeightPx by remember { mutableStateOf(0) }

    LaunchedEffect(initialFolderId) {
        if (initialFolderId != null) {
            viewModel.navigateToBreadcrumb(initialFolderId)
        }
    }

    LaunchedEffect(unlockState) {
        if (unlockState == VaultUnlockState.LOCKED || unlockState == VaultUnlockState.NOT_INITIALIZED) {
            navController.navigate(VaultGateDestination(targetFolderId = viewModel.currentFolderId.value)) {
                launchSingleTop = true
                popUpTo<VaultWorkspaceDestination> { inclusive = true }
            }
        }
    }

    LaunchedEffect(Unit) {
        val activeUploads =
            transfers.count {
                it.direction == TransferDirection.UPLOAD &&
                    (it.status == TransferStatus.RUNNING || it.status == TransferStatus.QUEUED)
            }
        val activeDownloads =
            transfers.count {
                it.direction == TransferDirection.DOWNLOAD &&
                    (it.status == TransferStatus.RUNNING || it.status == TransferStatus.QUEUED)
            }
        recordVaultScreenBreadcrumb(
            screenRoute = "VaultWorkspace",
            windowSizeClass = windowClass,
            unlockState = unlockState,
            activeUploadCount = activeUploads,
            activeDownloadCount = activeDownloads,
        )
    }

    // Persistent status (#642): collected as state (not the replay=0 SharedFlow) so a message
    // fired while this screen was not composed still shows on return. Cleared after showing.
    LaunchedEffect(lastStatusMessage) {
        val msg = lastStatusMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusMessage()
        }
    }

    // Desktop pointer modifiers (slice 6): tracked from preview key events at the
    // browser root; item clicks consult them for Ctrl+click toggle / Shift+click range.
    var shiftHeld by remember { mutableStateOf(false) }
    var ctrlHeld by remember { mutableStateOf(false) }

    val selectedCount = selectedFolderIds.size + selectedFileIds.size
    val inTrash = section == VaultWorkspaceSection.TRASH

    // Back exits selection mode first (Drive parity); only an empty selection navigates back.
    PlatformBackHandler(
        layer = com.streamify.navigation.BackLayer.SCREEN_MODE,
        enabled = selectedCount > 0,
        onBack = viewModel::clearSelection,
    )

    // Selection summary: total size of selected files (+ folder count; folders carry no size).
    val selectedSizeLabel =
        remember(items, selectedFolderIds, selectedFileIds) {
            val selectedFiles =
                items
                    .orEmpty()
                    .filterIsInstance<VaultItem.File>()
                    .map { it.file }
                    .filter { it.fileId in selectedFileIds }
            val parts = mutableListOf<String>()
            if (selectedFiles.isNotEmpty()) {
                parts += formatVaultBytes(selectedFiles.sumOf { it.sizeBytes })
            }
            if (selectedFolderIds.isNotEmpty()) {
                parts += "${selectedFolderIds.size} folder(s)"
            }
            parts.joinToString(" · ").takeIf { it.isNotEmpty() }
        }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            if (inTrash) {
                if (!items.isNullOrEmpty()) {
                    ExtendedFloatingActionButton(
                        onClick = { showEmptyTrashConfirm = true },
                        icon = { Icon(SimpIcons.Delete, contentDescription = null) },
                        text = { Text("Empty Trash") },
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(bottom = innerPadding.calculateBottomPadding()),
                    )
                }
            } else {
                Box(modifier = Modifier.padding(bottom = innerPadding.calculateBottomPadding())) {
                    ExtendedFloatingActionButton(
                        onClick = { showCreateMenu = true },
                        icon = { Icon(SimpIcons.Add, contentDescription = null) },
                        text = { Text("New") },
                    )
                    DropdownMenu(expanded = showCreateMenu, onDismissRequest = { showCreateMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("Upload Files") },
                            onClick = {
                                showCreateMenu = false
                                sourcePicker.launch()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Upload Folder") },
                            onClick = {
                                showCreateMenu = false
                                folderPicker.launch()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("New Folder") },
                            onClick = {
                                showCreateMenu = false
                                showCreateFolderDialog = true
                            },
                        )
                    }
                }
            }
        },
    ) { scaffoldPadding ->
        Row(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(scaffoldPadding),
        ) {
            if (windowClass != AppWindowSizeClass.Compact) {
                VaultQuickAccessRail(
                    activeSection = section,
                    quotaSnapshot = quotaSnapshot,
                    onSelectSection = viewModel::setSection,
                    onOpenStorageSettings = { navController.navigate(VaultStorageSettingsDestination) },
                )
            }

            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .onPreviewKeyEvent { event ->
                            when (event.key) {
                                Key.ShiftLeft, Key.ShiftRight -> shiftHeld = event.type == KeyEventType.KeyDown
                                Key.CtrlLeft, Key.CtrlRight, Key.MetaLeft, Key.MetaRight -> ctrlHeld = event.type == KeyEventType.KeyDown
                            }
                            // Desktop shortcuts (#642): Ctrl/Cmd+F focus search, Ctrl/Cmd+A
                            // select-all-visible (only when not editing search text — otherwise
                            // it must keep its text-selection meaning), Esc clears selection.
                            if (event.type != KeyEventType.KeyDown) {
                                return@onPreviewKeyEvent false
                            }
                            val modifierPressed = event.isCtrlPressed || event.isMetaPressed
                            when {
                                modifierPressed && event.key == Key.F -> {
                                    searchFocusRequester.requestFocus()
                                    true
                                }
                                modifierPressed && event.key == Key.A && searchQuery.isEmpty() -> {
                                    items?.let { viewModel.selectAllVisible(it) }
                                    true
                                }
                                event.key == Key.Escape && selectedCount > 0 -> {
                                    viewModel.clearSelection()
                                    true
                                }
                                else -> {
                                    false
                                }
                            }
                        },
            ) {
                val topContentPad = with(density) { headerHeightPx.toDp() }
                VaultItemBrowser(
                    items = items,
                    searchQuery = searchQuery,
                    onClearSearch = { viewModel.setSearchQuery("") },
                    isGridMode = isGridMode,
                    gridState = gridState,
                    listState = listState,
                    windowClass = windowClass,
                    selectedFolderIds = selectedFolderIds,
                    selectedFileIds = selectedFileIds,
                    inTrash = inTrash,
                    contentPadding =
                        PaddingValues(
                            top = topContentPad + 8.dp,
                            bottom = innerPadding.calculateBottomPadding() + 88.dp,
                        ),
                    onVisibleFileIdsSettled = viewModel::onVisibleFileIdsSettled,
                    onItemClick = { item ->
                        when {
                            shiftHeld && selectedCount > 0 -> {
                                viewModel.selectRange(item, items.orEmpty())
                            }
                            ctrlHeld || selectedCount > 0 -> {
                                viewModel.toggleSelection(item)
                            }
                            else -> {
                                when (item) {
                                    is VaultItem.Folder -> {
                                        if (inTrash) {
                                            viewModel.inspect(item)
                                        } else {
                                            viewModel.openFolder(item.folder)
                                        }
                                    }
                                    is VaultItem.File -> {
                                        viewModel.inspect(item)
                                    }
                                }
                            }
                        }
                    },
                    onItemLongClick = { item ->
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                        viewModel.toggleSelection(item)
                    },
                    onItemSecondaryClick = { item -> viewModel.inspect(item) },
                    onToggleStar = { item ->
                        viewModel.setStarred(
                            id = item.id,
                            isFolder = item is VaultItem.Folder,
                            starred = !item.isStarred,
                        )
                    },
                    modifier = Modifier.fillMaxSize().hazeSource(hazeState),
                )

                VaultFloatingSearchHeader(
                    state =
                        VaultHeaderState(
                            hazeState = hazeState,
                            searchQuery = searchQuery,
                            selectedCategory = selectedCategory,
                            sort = sort,
                            isGridMode = isGridMode,
                            selectedCount = selectedCount,
                            selectedSizeLabel = selectedSizeLabel,
                            inTrash = inTrash,
                            breadcrumbs = breadcrumbs,
                            showInlineSectionChips = windowClass == AppWindowSizeClass.Compact,
                            activeSection = section,
                            syncStatus = syncStatus,
                            resultCount = if (searchQuery.isBlank()) null else items?.size,
                            glassEnabled = rememberVaultUseGlass() && !browserScrolling,
                            searchFocusRequester = searchFocusRequester,
                        ),
                    actions =
                        VaultHeaderActions(
                            onSelectSection = viewModel::setSection,
                            onBack = {
                                if (breadcrumbs.size > 1 && section == VaultWorkspaceSection.HOME) {
                                    viewModel.navigateToBreadcrumb(breadcrumbs[breadcrumbs.lastIndex - 1].folderId)
                                } else {
                                    navController.popBackStack()
                                }
                            },
                            onSearchChange = viewModel::setSearchQuery,
                            onCategorySelect = viewModel::setCategory,
                            onSortChange = viewModel::setSort,
                            onToggleGrid = viewModel::toggleGridMode,
                            onSyncNow = viewModel::triggerSync,
                            onLockVault = {
                                hapticFeedback.performHapticFeedback(HapticFeedbackType.Confirm)
                                viewModel.lockVault()
                            },
                            onClearSelection = viewModel::clearSelection,
                            onTrashSelection = {
                                viewModel.moveToTrash(selectedFolderIds.toList(), selectedFileIds.toList())
                            },
                            onRestoreSelection = {
                                viewModel.restoreFromTrash(selectedFolderIds.toList(), selectedFileIds.toList())
                            },
                            onMoveSelection = { showMoveSheet = true },
                            onExportSelection = {
                                val files =
                                    items
                                        .orEmpty()
                                        .filterIsInstance<VaultItem.File>()
                                        .map { it.file }
                                        .filter { it.fileId in selectedFileIds }
                                if (files.isNotEmpty()) exportQueue = files
                            },
                            onDownloadSelection = { viewModel.enqueueDownloads(selectedFileIds.toList()) },
                            onEvictSelection = { viewModel.evictOfflineCopy(selectedFileIds.toList()) },
                            onSelectAllVisible = { viewModel.selectAllVisible(items.orEmpty()) },
                            onBreadcrumbClick = viewModel::navigateToBreadcrumb,
                        ),
                    modifier =
                        Modifier
                            .align(Alignment.TopCenter)
                            .onGloballyPositioned { headerHeightPx = it.size.height },
                )

                VaultFloatingTransferPill(
                    hazeState = hazeState,
                    transfers = transfers,
                    onClick = {
                        viewModel.inspect(null)
                        showTransferCenter = true
                    },
                    modifier =
                        Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 16.dp, bottom = innerPadding.calculateBottomPadding() + 16.dp),
                )
            }

            if (windowClass == AppWindowSizeClass.Expanded) {
                AnimatedVisibility(visible = showTransferCenter && inspectedItem == null) {
                    Surface(
                        modifier = Modifier.width(320.dp).fillMaxHeight().padding(end = 12.dp, top = 12.dp, bottom = 12.dp),
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        tonalElevation = 1.dp,
                    ) {
                        VaultTransferListContent(
                            transfers = transfers,
                            onClose = { showTransferCenter = false },
                            onPause = viewModel::pauseTransfer,
                            onResume = viewModel::resumeTransfer,
                            onCancel = viewModel::cancelTransfer,
                        )
                    }
                }
            }

            // Single inspector host for panel + sheet (#642): callbacks defined once, so the
            // two containers can no longer diverge (preview-dismiss handling differed).
            inspectedItem?.let { item ->
                VaultInspectorHost(
                    item = item,
                    windowClass = windowClass,
                    onClose = { viewModel.inspect(null) },
                    onOpenFolder = { folder ->
                        viewModel.inspect(null)
                        viewModel.openFolder(folder)
                    },
                    onPlayOfflineMedia = { file -> sharedViewModel.playVaultPrivateFile(file) },
                    onOpenInlinePreview = { file ->
                        viewModel.inspect(null)
                        navController.navigate(VaultPreviewDestination(file.fileId))
                    },
                    onDownloadOffline = { file -> viewModel.enqueueDownloads(listOf(file.fileId)) },
                    onEvictOfflineCopy = { file -> viewModel.evictOfflineCopy(listOf(file.fileId)) },
                    onExport = { file -> exportQueue = listOf(file) },
                    onRename = { target -> renamingItem = target },
                    onMove = { target ->
                        moveInspectorItem = target
                        showMoveSheet = true
                    },
                    onTrash = { target ->
                        viewModel.inspect(null)
                        when (target) {
                            is VaultItem.Folder -> viewModel.moveToTrash(listOf(target.id), emptyList())
                            is VaultItem.File -> viewModel.moveToTrash(emptyList(), listOf(target.id))
                        }
                    },
                    onRestore = { target ->
                        viewModel.inspect(null)
                        when (target) {
                            is VaultItem.Folder -> viewModel.restoreFromTrash(listOf(target.id), emptyList())
                            is VaultItem.File -> viewModel.restoreFromTrash(emptyList(), listOf(target.id))
                        }
                    },
                )
            }
        }
    }

    if (windowClass != AppWindowSizeClass.Expanded && showTransferCenter) {
        ModalBottomSheet(onDismissRequest = { showTransferCenter = false }) {
            VaultTransferListContent(
                transfers = transfers,
                onClose = { showTransferCenter = false },
                onPause = viewModel::pauseTransfer,
                onResume = viewModel::resumeTransfer,
                onCancel = viewModel::cancelTransfer,
                modifier = Modifier.fillMaxWidth().height(420.dp),
            )
        }
    }

    if (showMoveSheet) {
        VaultMoveFolderSheet(
            viewModel = viewModel,
            excludedFolderIds =
                selectedFolderIds +
                    listOfNotNull(
                        (moveInspectorItem as? VaultItem.Folder)?.id,
                    ),
            onDismiss = {
                showMoveSheet = false
                moveInspectorItem = null
            },
            onConfirm = { targetFolderId ->
                val inspectorItem = moveInspectorItem
                if (inspectorItem != null) {
                    when (inspectorItem) {
                        is VaultItem.Folder -> {
                            viewModel.moveItemsTo(listOf(inspectorItem.id), emptyList(), targetFolderId)
                        }
                        is VaultItem.File -> {
                            viewModel.moveItemsTo(emptyList(), listOf(inspectorItem.id), targetFolderId)
                        }
                    }
                    viewModel.inspect(null)
                } else {
                    viewModel.moveSelectionTo(targetFolderId)
                }
                showMoveSheet = false
                moveInspectorItem = null
            },
        )
    }

    if (showCreateFolderDialog) {
        CreateVaultFolderDialog(
            onDismiss = { showCreateFolderDialog = false },
            onCreate = { name, colorHex ->
                showCreateFolderDialog = false
                viewModel.createFolder(name, colorHex)
            },
        )
    }

    renamingItem?.let { target ->
        RenameVaultItemDialog(
            initialName = target.name,
            onDismiss = { renamingItem = null },
            onConfirm = { newName ->
                val isFolder = target is VaultItem.Folder
                val id = target.id
                renamingItem = null
                viewModel.renameItem(id, isFolder, newName)
            },
        )
    }

    if (showEmptyTrashConfirm) {
        VaultEmptyTrashConfirmDialog(
            onDismiss = { showEmptyTrashConfirm = false },
            onConfirm = {
                showEmptyTrashConfirm = false
                viewModel.emptyTrash()
            },
        )
    }
}

/**
 * Inspector container switching (#642): Expanded shows the 3-pane side panel, everything
 * else a ModalBottomSheet. One callback set for both, defined by the caller.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VaultInspectorHost(
    item: VaultItem,
    windowClass: AppWindowSizeClass,
    onClose: () -> Unit,
    onOpenFolder: (VaultFolder) -> Unit,
    onPlayOfflineMedia: (VaultFile) -> Unit,
    onOpenInlinePreview: (VaultFile) -> Unit,
    onDownloadOffline: (VaultFile) -> Unit,
    onEvictOfflineCopy: (VaultFile) -> Unit,
    onExport: (VaultFile) -> Unit,
    onRename: (VaultItem) -> Unit,
    onMove: (VaultItem) -> Unit,
    onTrash: (VaultItem) -> Unit,
    onRestore: (VaultItem) -> Unit,
) {
    if (windowClass == AppWindowSizeClass.Expanded) {
        Surface(
            modifier = Modifier.width(316.dp).fillMaxHeight().padding(end = 12.dp, top = 12.dp, bottom = 12.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 1.dp,
        ) {
            VaultInspectorContent(
                item = item,
                onClose = onClose,
                onOpenFolder = onOpenFolder,
                onPlayOfflineMedia = onPlayOfflineMedia,
                onOpenInlinePreview = onOpenInlinePreview,
                onDownloadOffline = onDownloadOffline,
                onEvictOfflineCopy = onEvictOfflineCopy,
                onExport = onExport,
                onRename = onRename,
                onMove = onMove,
                onTrash = onTrash,
                onRestore = onRestore,
            )
        }
    } else {
        ModalBottomSheet(onDismissRequest = onClose) {
            VaultInspectorContent(
                item = item,
                onClose = onClose,
                onOpenFolder = onOpenFolder,
                onPlayOfflineMedia = onPlayOfflineMedia,
                onOpenInlinePreview = onOpenInlinePreview,
                onDownloadOffline = onDownloadOffline,
                onEvictOfflineCopy = onEvictOfflineCopy,
                onExport = onExport,
                onRename = onRename,
                onMove = onMove,
                onTrash = onTrash,
                onRestore = onRestore,
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
            )
        }
    }
}

@Composable
private fun CreateVaultFolderDialog(
    onDismiss: () -> Unit,
    onCreate: (name: String, colorHex: String?) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    val palette = listOf(null, "#4F86F7", "#34A853", "#FBBC04", "#EA4335", "#9C27B0")
    var selectedHex by rememberSaveable { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Encrypted Folder") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Folder name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    palette.forEach { hex ->
                        val color = parseVaultColorHex(hex, MaterialTheme.colorScheme.primary)
                        val isSelected = selectedHex == hex
                        // 48dp hit target (#642) around the 28dp visual swatch.
                        Box(
                            modifier =
                                Modifier
                                    .size(48.dp)
                                    .clickable { selectedHex = hex },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(color)
                                        .then(
                                            if (isSelected) {
                                                Modifier.border(2.5.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                            } else {
                                                Modifier
                                            },
                                        ),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(name, selectedHex) },
                enabled = name.isNotBlank(),
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

/**
 * Folder-tree picker for Move (#642 P0-3). [excludedFolderIds] are the folders being moved
 * themselves (a folder cannot be moved into itself); the backend re-validates cycle safety.
 * "New folder here" creates the destination inline via the workspace VM.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VaultMoveFolderSheet(
    viewModel: VaultWorkspaceViewModel,
    excludedFolderIds: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (String?) -> Unit,
) {
    var pickerPath by remember { mutableStateOf(listOf(VaultBreadcrumb(null, "Vault Home"))) }
    val pickerFolderId = pickerPath.last().folderId
    var folders by remember { mutableStateOf(emptyList<VaultFolder>()) }
    var showNewFolder by remember { mutableStateOf(false) }

    LaunchedEffect(pickerFolderId) {
        viewModel.foldersIn(pickerFolderId).collect { all ->
            folders = all.filter { it.folderId !in excludedFolderIds }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Move to",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            )

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                pickerPath.forEachIndexed { idx, crumb ->
                    TextButton(onClick = { pickerPath = pickerPath.take(idx + 1) }) {
                        Text(crumb.label, fontWeight = if (idx == pickerPath.lastIndex) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }

            if (folders.isEmpty()) {
                Text(
                    text = "No folders here",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            folders.forEach { folder ->
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                pickerPath = pickerPath + VaultBreadcrumb(folder.folderId, folder.name)
                            }.padding(horizontal = 12.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        SimpIcons.Memory,
                        contentDescription = null,
                        tint = vaultFolderIconTint(folder.colorHex, MaterialTheme.colorScheme.primary),
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = folder.name,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        SimpIcons.ArrowForwardIos,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { showNewFolder = true }) {
                    Text("New folder here")
                }
                Button(onClick = { onConfirm(pickerFolderId) }) {
                    Text("Move here")
                }
            }
        }
    }

    if (showNewFolder) {
        CreateVaultFolderDialog(
            onDismiss = { showNewFolder = false },
            onCreate = { name, colorHex ->
                showNewFolder = false
                viewModel.createFolder(name, colorHex, parentId = pickerFolderId)
            },
        )
    }
}

@Composable
private fun RenameVaultItemDialog(
    initialName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name) },
                enabled = name.isNotBlank(),
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}