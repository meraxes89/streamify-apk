package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.maxrave.simpmusic.expect.ui.VaultDropTargetEffect
import com.maxrave.simpmusic.expect.ui.rememberVaultSourcePicker
import com.maxrave.simpmusic.ui.icon.Add
import com.maxrave.simpmusic.ui.icon.Delete
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultGateDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultPreviewDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultStorageSettingsDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultWorkspaceDestination
import com.maxrave.simpmusic.ui.theme.AppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.LocalAppWindowSizeClass
import com.maxrave.simpmusic.viewModel.SharedViewModel
import com.maxrave.simpmusic.viewModel.vault.VaultWorkspaceSection
import com.maxrave.simpmusic.viewModel.vault.VaultWorkspaceViewModel
import com.streamify.vault.api.TransferDirection
import com.streamify.vault.api.TransferStatus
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
    VaultDropTargetEffect { sources -> viewModel.enqueueUploads(sources) }

    var showCreateMenu by remember { mutableStateOf(false) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var showTransferCenter by rememberSaveable { mutableStateOf(false) }
    var renamingItem by remember { mutableStateOf<VaultItem?>(null) }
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

    val selectedCount = selectedFolderIds.size + selectedFileIds.size
    val inTrash = section == VaultWorkspaceSection.TRASH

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
                        .fillMaxHeight(),
            ) {
                val topContentPad = with(density) { headerHeightPx.toDp() }
                VaultItemBrowser(
                    items = items,
                    searchQuery = searchQuery,
                    onClearSearch = { viewModel.setSearchQuery("") },
                    isGridMode = isGridMode,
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
                        if (selectedCount > 0) {
                            viewModel.toggleSelection(item)
                        } else {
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
                    },
                    onItemLongClick = { item -> viewModel.toggleSelection(item) },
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
                    hazeState = hazeState,
                    searchQuery = searchQuery,
                    selectedCategory = selectedCategory,
                    sort = sort,
                    isGridMode = isGridMode,
                    selectedCount = selectedCount,
                    inTrash = inTrash,
                    breadcrumbs = breadcrumbs,
                    showInlineSectionChips = windowClass == AppWindowSizeClass.Compact,
                    activeSection = section,
                    syncStatus = syncStatus,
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
                    onLockVault = viewModel::lockVault,
                    onClearSelection = viewModel::clearSelection,
                    onTrashSelection = {
                        viewModel.moveToTrash(selectedFolderIds.toList(), selectedFileIds.toList())
                    },
                    onRestoreSelection = {
                        viewModel.restoreFromTrash(selectedFolderIds.toList(), selectedFileIds.toList())
                    },
                    onBreadcrumbClick = viewModel::navigateToBreadcrumb,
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
                AnimatedVisibility(visible = inspectedItem != null) {
                    inspectedItem?.let { item ->
                        Surface(
                            modifier = Modifier.width(316.dp).fillMaxHeight().padding(end = 12.dp, top = 12.dp, bottom = 12.dp),
                            shape = RoundedCornerShape(24.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            tonalElevation = 1.dp,
                        ) {
                            VaultInspectorContent(
                                item = item,
                                onClose = { viewModel.inspect(null) },
                                onOpenFolder = { folder ->
                                    viewModel.inspect(null)
                                    viewModel.openFolder(folder)
                                },
                                onPlayOfflineMedia = { file -> sharedViewModel.playVaultPrivateFile(file) },
                                onOpenInlinePreview = { file ->
                                    navController.navigate(VaultPreviewDestination(file.fileId))
                                },
                                onDownloadOffline = { file -> viewModel.enqueueDownloads(listOf(file.fileId)) },
                                onEvictOfflineCopy = { file -> viewModel.evictOfflineCopy(listOf(file.fileId)) },
                                onRename = { target -> renamingItem = target },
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
            }
        }
    }

    if (windowClass != AppWindowSizeClass.Expanded && inspectedItem != null) {
        val item = inspectedItem!!
        ModalBottomSheet(onDismissRequest = { viewModel.inspect(null) }) {
            VaultInspectorContent(
                item = item,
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
                onRename = { target -> renamingItem = target },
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
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
            )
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
        AlertDialog(
            onDismissRequest = { showEmptyTrashConfirm = false },
            title = { Text("Empty Trash Permanently?") },
            text = {
                Text(
                    "All trashed files and folders will be cryptographically erased by destroying their wrapped DEKs and purging local offline copies. This cannot be undone.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showEmptyTrashConfirm = false
                        viewModel.emptyTrash()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) {
                    Text("Empty Trash")
                }
            },
            dismissButton = {
                TextButton(onClick = { showEmptyTrashConfirm = false }) {
                    Text("Cancel")
                }
            },
        )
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
                                    ).clickable { selectedHex = hex },
                        )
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