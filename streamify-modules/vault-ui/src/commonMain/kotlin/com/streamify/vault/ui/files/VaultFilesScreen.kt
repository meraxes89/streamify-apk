package com.streamify.vault.ui.files

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.VaultInputSource
import com.streamify.vault.ui.VaultUiState
import com.streamify.vault.ui.model.VaultClickAction
import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.model.VaultUiSection
import com.streamify.vault.ui.model.VaultUiSort
import com.streamify.vault.ui.model.vaultClickAction
import com.streamify.vault.ui.seam.vaultDragDropImport
import com.streamify.vault.ui.shell.VaultGridScrollbar
import com.streamify.vault.ui.shell.VaultListScrollbar
import com.streamify.vault.ui.theme.VaultDimens
import com.streamify.vault.ui.theme.vaultCategoryTone
import com.streamify.vault.ui.thumbnail.VaultThumbnailRequest
import com.streamify.vault.ui.util.formatVaultUiBytes
import com.streamify.vault.ui.util.vaultCategoryLabel
import com.streamify.vault.ui.util.vaultSectionLabel

/** Grid cell minimum sizes per zoom index (0 = largest cells, 4 = smallest). */
private val ZOOM_MIN_SIZES: List<Dp> = listOf(176.dp, 148.dp, 124.dp, 104.dp, 88.dp)

/**
 * Files browser: sticky opaque header (search placeholder + sync line +
 * breadcrumb + category chips in ONE `surfaceContainerHigh` surface, in layout
 * flow — never overlaying content) above a grid or list. Long-press enters
 * selection (single shared controller in the VM); the header swaps to the
 * selection bar while active. Shift-range/secondary-click land in phase 3.1.
 */
@Composable
fun VaultFilesScreen(
    state: VaultUiState,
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
    onDropSources: (List<VaultInputSource>) -> Unit = {},
    imageLoader: ImageLoader? = null,
    modifier: Modifier = Modifier,
) {
    var showMoveDialog by remember { mutableStateOf(false) }
    var inspectedItem by remember { mutableStateOf<VaultUiItem?>(null) }
    var showInspectorMove by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val listState = rememberLazyListState()
    // Desktop pointer parity (phase 3.1): held modifiers tracked from preview key
    // events (never consumed — search-field text selection keeps working).
    var shiftHeld by remember { mutableStateOf(false) }
    var ctrlHeld by remember { mutableStateOf(false) }
    var focusedIndex by remember { mutableIntStateOf(0) }
    val visibleItems = state.items

    LaunchedEffect(state.section, state.folderId, state.searchText, state.category) {
        focusedIndex = 0
    }
    LaunchedEffect(visibleItems.size) {
        val last = (visibleItems.size - 1).coerceAtLeast(0)
        if (focusedIndex > last) focusedIndex = last
    }
    DisposableEffect(Unit) {
        onDispose {
            shiftHeld = false
            ctrlHeld = false
        }
    }
    LaunchedEffect(focusedIndex, state.isGridMode) {
        if (visibleItems.isNotEmpty()) {
            val target = focusedIndex.coerceIn(0, visibleItems.lastIndex)
            if (state.isGridMode) {
                gridState.scrollToItem(target)
            } else {
                listState.scrollToItem(target)
            }
        }
    }

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .onFocusChanged { focus ->
                    if (!focus.isFocused) {
                        shiftHeld = false
                        ctrlHeld = false
                    }
                }.vaultDragDropImport(onDropSources)
                .onPreviewKeyEvent { event ->
                    when (event.key) {
                        Key.ShiftLeft, Key.ShiftRight -> shiftHeld = event.type == KeyEventType.KeyDown
                        Key.CtrlLeft, Key.CtrlRight, Key.MetaLeft, Key.MetaRight -> ctrlHeld = event.type == KeyEventType.KeyDown
                    }
                    false
                },
    ) {
        if (state.selection.isActive) {
            VaultSelectionBar(
                state = state,
                onClearSelection = onClearSelection,
                onSelectAllVisible = onSelectAllVisible,
                onStarSelection = onStarSelection,
                onDownloadSelection = onDownloadSelection,
                onExportSelection = {
                    val files = state.items.filter { state.selection.isSelected(it) && !it.isFolder }
                    onExportItems(files)
                },
                onTrashSelection = onTrashSelection,
                onRestoreSelection = onRestoreSelection,
                onMoveSelection = { showMoveDialog = true },
            )
        } else {
            VaultFilesHeader(
                section = state.section,
                folderName = state.folderName,
                syncLabel = state.syncLabel,
                isGridMode = state.isGridMode,
                searchText = state.searchText,
                category = state.category,
                sort = state.sort,
                onSearchTextChange = onSearchTextChange,
                onCategorySelected = onCategorySelected,
                onSortSelected = onSortSelected,
                onOpenTransfers = onOpenTransfers,
                onNavigateUp = onNavigateUp,
                onToggleGridMode = onToggleGridMode,
                onZoomIn = onZoomIn,
                onZoomOut = onZoomOut,
            )
        }
        when {
            state.isLoading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            visibleItems.isEmpty() -> {
                VaultFilesEmptyState(section = state.section, searchText = state.searchText)
            }
            state.isGridMode -> {
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Adaptive(minSize = ZOOM_MIN_SIZES[state.zoomIndex]),
                        contentPadding = PaddingValues(VaultDimens.lg),
                        horizontalArrangement = Arrangement.spacedBy(VaultDimens.md),
                        verticalArrangement = Arrangement.spacedBy(VaultDimens.md),
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .focusable()
                                .onPreviewKeyEvent { event ->
                                    val columns =
                                        gridState.layoutInfo.visibleItemsInfo
                                            .maxOfOrNull { it.spanIndex }
                                            ?.plus(1) ?: 1
                                    handleVaultNavKey(
                                        event = event,
                                        columns = columns,
                                        itemCount = visibleItems.size,
                                        focusedIndex = focusedIndex,
                                        onMoveFocus = { focusedIndex = it },
                                        onActivate = {
                                            visibleItems.getOrNull(focusedIndex)?.let { item ->
                                                handleItemClick(item, state, false, false, onToggleSelection, onSelectRangeTo, onOpenFolder) {
                                                    inspectedItem =
                                                        it
                                                }
                                            }
                                        },
                                        onToggleFocused = {
                                            visibleItems.getOrNull(focusedIndex)?.let { onToggleSelection(it) }
                                        },
                                    )
                                },
                    ) {
                        itemsIndexed(
                            visibleItems,
                            key = { _, item -> item.id },
                            contentType = { _, item -> if (item.isFolder) "folder" else "file" },
                        ) { index, item ->
                            VaultItemCell(
                                item = item,
                                selected = state.selection.isSelected(item),
                                focused = index == focusedIndex,
                                imageLoader = imageLoader,
                                onToggleStarred = { onToggleStarred(item) },
                                onClick = {
                                    handleItemClick(
                                        item = item,
                                        state = state,
                                        shiftHeld = shiftHeld,
                                        ctrlHeld = ctrlHeld,
                                        onToggleSelection = onToggleSelection,
                                        onSelectRangeTo = onSelectRangeTo,
                                        onOpenFolder = onOpenFolder,
                                        onInspect = { inspectedItem = it },
                                    )
                                },
                                onLongClick = { onToggleSelection(item) },
                                onSecondaryInspect = { inspectedItem = item },
                            )
                        }
                    }
                    VaultGridScrollbar(
                        state = gridState,
                        totalItems = visibleItems.size,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
            else -> {
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(VaultDimens.lg),
                        verticalArrangement = Arrangement.spacedBy(VaultDimens.sm),
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .focusable()
                                .onPreviewKeyEvent { event ->
                                    handleVaultNavKey(
                                        event = event,
                                        columns = 1,
                                        itemCount = visibleItems.size,
                                        focusedIndex = focusedIndex,
                                        onMoveFocus = { focusedIndex = it },
                                        onActivate = {
                                            visibleItems.getOrNull(focusedIndex)?.let { item ->
                                                handleItemClick(item, state, false, false, onToggleSelection, onSelectRangeTo, onOpenFolder) {
                                                    inspectedItem =
                                                        it
                                                }
                                            }
                                        },
                                        onToggleFocused = {
                                            visibleItems.getOrNull(focusedIndex)?.let { onToggleSelection(it) }
                                        },
                                    )
                                },
                    ) {
                        itemsIndexed(
                            visibleItems,
                            key = { _, item -> item.id },
                            contentType = { _, item -> if (item.isFolder) "folder" else "file" },
                        ) { index, item ->
                            VaultListRow(
                                item = item,
                                selected = state.selection.isSelected(item),
                                focused = index == focusedIndex,
                                imageLoader = imageLoader,
                                onToggleStarred = { onToggleStarred(item) },
                                onClick = {
                                    handleItemClick(
                                        item = item,
                                        state = state,
                                        shiftHeld = shiftHeld,
                                        ctrlHeld = ctrlHeld,
                                        onToggleSelection = onToggleSelection,
                                        onSelectRangeTo = onSelectRangeTo,
                                        onOpenFolder = onOpenFolder,
                                        onInspect = { inspectedItem = it },
                                    )
                                },
                                onLongClick = { onToggleSelection(item) },
                                onSecondaryInspect = { inspectedItem = item },
                            )
                        }
                    }
                    VaultListScrollbar(
                        state = listState,
                        totalItems = visibleItems.size,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
        }
    }

    if (showMoveDialog) {
        VaultMoveDialog(
            folders = state.folders,
            selectedFolderIds = state.selection.folderIds,
            onDismiss = { showMoveDialog = false },
            onPick = { targetFolderId ->
                showMoveDialog = false
                onMoveSelectionTo(targetFolderId)
            },
        )
    }

    inspectedItem?.let { item ->
        VaultInspectorSheet(
            item = item,
            onDismiss = { inspectedItem = null },
            onPlay = {
                inspectedItem = null
                onPlayItem(item)
            },
            onOpenPreview = {
                inspectedItem = null
                onOpenPreview(item)
            },
            onDownloadOffline = {
                inspectedItem = null
                onDownloadItem(item)
            },
            onEvictOffline = {
                inspectedItem = null
                onEvictItem(item)
            },
            onExport = {
                inspectedItem = null
                onExportItems(listOf(item))
            },
            onMove = { showInspectorMove = true },
            onTrash = {
                inspectedItem = null
                onTrashItem(item)
            },
            onRestore = {
                inspectedItem = null
                onRestoreItem(item)
            },
        )
    }

    if (showInspectorMove) {
        val item = inspectedItem
        VaultMoveDialog(
            folders = state.folders,
            selectedFolderIds = if (item != null && item.isFolder) setOf(item.id) else emptySet(),
            onDismiss = { showInspectorMove = false },
            onPick = { targetFolderId ->
                showInspectorMove = false
                if (item != null) {
                    inspectedItem = null
                    onMoveItemTo(item, targetFolderId)
                }
            },
        )
    }
}

private fun handleItemClick(
    item: VaultUiItem,
    state: VaultUiState,
    shiftHeld: Boolean,
    ctrlHeld: Boolean,
    onToggleSelection: (VaultUiItem) -> Unit,
    onSelectRangeTo: (VaultUiItem) -> Unit,
    onOpenFolder: (VaultUiItem) -> Unit,
    onInspect: (VaultUiItem) -> Unit,
) {
    when (vaultClickAction(state.selection.isActive, shiftHeld, ctrlHeld)) {
        VaultClickAction.RANGE_SELECT -> {
            onSelectRangeTo(item)
        }
        VaultClickAction.TOGGLE_SELECTION -> {
            onToggleSelection(item)
        }
        VaultClickAction.INSPECT_OR_OPEN -> {
            if (item.isFolder) {
                onOpenFolder(item)
            } else {
                onInspect(item)
            }
        }
    }
}

@Composable
private fun VaultSelectionBar(
    state: VaultUiState,
    onClearSelection: () -> Unit,
    onSelectAllVisible: () -> Unit,
    onStarSelection: () -> Unit,
    onDownloadSelection: () -> Unit,
    onExportSelection: () -> Unit,
    onTrashSelection: () -> Unit,
    onRestoreSelection: () -> Unit,
    onMoveSelection: () -> Unit,
) {
    val inTrash = state.section == VaultUiSection.TRASH
    val summary =
        buildString {
            append("${state.selection.count} selected")
            val bytes = state.selection.selectedBytes(state.items)
            if (bytes > 0L) {
                append(" · ${formatVaultUiBytes(bytes)}")
            }
            if (state.selection.folderIds.isNotEmpty()) {
                append(" · ${state.selection.folderIds.size} folder(s)")
            }
        }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
        shadowElevation = 3.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = VaultDimens.sm, vertical = VaultDimens.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(VaultDimens.xxs),
        ) {
            TextButton(
                onClick = onClearSelection,
                modifier = Modifier.semantics { contentDescription = "Clear selection" },
            ) {
                Text(text = "✕")
            }
            Text(
                text = summary,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(onClick = onSelectAllVisible) {
                Text(text = "All")
            }
            if (inTrash) {
                TextButton(onClick = onRestoreSelection) {
                    Text(text = "Restore")
                }
            } else {
                TextButton(onClick = onMoveSelection) {
                    Text(text = "Move")
                }
                TextButton(onClick = onStarSelection) {
                    Text(text = "Star")
                }
                TextButton(onClick = onDownloadSelection) {
                    Text(text = "Offline")
                }
                TextButton(onClick = onExportSelection) {
                    Text(text = "Export")
                }
                TextButton(onClick = onTrashSelection) {
                    Text(text = "Trash")
                }
            }
        }
    }
}

@Composable
private fun VaultMoveDialog(
    folders: List<VaultUiItem>,
    selectedFolderIds: Set<String>,
    onDismiss: () -> Unit,
    onPick: (String?) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = "Move to folder") },
        text = {
            Column {
                TextButton(onClick = { onPick(null) }, modifier = Modifier.fillMaxWidth()) {
                    Text(text = "My Vault (root)")
                }
                folders
                    .filter { it.id !in selectedFolderIds }
                    .forEach { folder ->
                        TextButton(
                            onClick = { onPick(folder.id) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(text = folder.name)
                        }
                    }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "Cancel")
            }
        },
    )
}

@Composable
private fun VaultFilesHeader(
    section: VaultUiSection,
    folderName: String?,
    syncLabel: String?,
    isGridMode: Boolean,
    searchText: String,
    category: MediaCategory?,
    sort: VaultUiSort,
    onSearchTextChange: (String) -> Unit,
    onCategorySelected: (MediaCategory?) -> Unit,
    onSortSelected: (VaultUiSort) -> Unit,
    onOpenTransfers: () -> Unit,
    onNavigateUp: () -> Unit,
    onToggleGridMode: () -> Unit,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
) {
    var showSortMenu by remember { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
        shadowElevation = 3.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = VaultDimens.lg, vertical = VaultDimens.sm),
            verticalArrangement = Arrangement.spacedBy(VaultDimens.sm),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (folderName != null) {
                    TextButton(
                        onClick = onNavigateUp,
                        modifier = Modifier.semantics { contentDescription = "Up one level" },
                    ) {
                        Text(text = "‹")
                    }
                }
                OutlinedTextField(
                    value = searchText,
                    onValueChange = onSearchTextChange,
                    placeholder = { Text(text = "Search Vault offline...") },
                    singleLine = true,
                    shape = RoundedCornerShape(28.dp),
                    colors =
                        TextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                    modifier =
                        Modifier
                            .weight(1f)
                            .semantics { contentDescription = "Search Vault" },
                )
                Box {
                    TextButton(onClick = { showSortMenu = true }) {
                        Text(text = "Sort")
                    }
                    DropdownMenu(
                        expanded = showSortMenu,
                        onDismissRequest = { showSortMenu = false },
                    ) {
                        VaultUiSort.entries.forEach { option ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text =
                                            if (option == sort) {
                                                vaultSortLabel(option) + " ✓"
                                            } else {
                                                vaultSortLabel(option)
                                            },
                                    )
                                },
                                onClick = {
                                    showSortMenu = false
                                    onSortSelected(option)
                                },
                            )
                        }
                    }
                }
                TextButton(onClick = onOpenTransfers) {
                    Text(text = "Transfers")
                }
                TextButton(
                    onClick = onToggleGridMode,
                    modifier =
                        Modifier.semantics {
                            contentDescription = if (isGridMode) "Switch to list view" else "Switch to grid view"
                        },
                ) {
                    Text(text = if (isGridMode) "List" else "Grid")
                }
                TextButton(
                    onClick = onZoomOut,
                    modifier = Modifier.semantics { contentDescription = "Zoom out" },
                ) {
                    Text(text = "−")
                }
                TextButton(
                    onClick = onZoomIn,
                    modifier = Modifier.semantics { contentDescription = "Zoom in" },
                ) {
                    Text(text = "+")
                }
            }
            if (syncLabel != null) {
                Text(
                    text = syncLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "My Vault",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "  ›  ",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = folderName ?: vaultSectionLabel(section),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(VaultDimens.sm),
            ) {
                MediaCategory.entries.forEach { entry ->
                    FilterChip(
                        selected = category == entry,
                        onClick = { onCategorySelected(if (category == entry) null else entry) },
                        label = { Text(vaultCategoryLabel(entry)) },
                    )
                }
            }
        }
    }
}

private fun vaultSortLabel(sort: VaultUiSort): String =
    when (sort) {
        VaultUiSort.NAME_ASC -> "Name A–Z"
        VaultUiSort.NAME_DESC -> "Name Z–A"
        VaultUiSort.MODIFIED_DESC -> "Newest first"
        VaultUiSort.SIZE_DESC -> "Largest first"
    }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VaultItemCell(
    item: VaultUiItem,
    selected: Boolean,
    focused: Boolean = false,
    imageLoader: ImageLoader?,
    onToggleStarred: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onSecondaryInspect: () -> Unit = {},
) {
    val tone = vaultCategoryTone(item.category, MaterialTheme.colorScheme)
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(20.dp)
    val borderModifier =
        when {
            focused -> Modifier.border(2.5.dp, MaterialTheme.colorScheme.primary, shape)
            selected -> Modifier.border(1.5.dp, MaterialTheme.colorScheme.primary, shape)
            else -> Modifier
        }
    Surface(
        shape = shape,
        color =
            when {
                selected -> MaterialTheme.colorScheme.primaryContainer
                isHovered -> MaterialTheme.colorScheme.surfaceContainerHigh
                else -> MaterialTheme.colorScheme.surfaceContainerLow
            },
        modifier =
            Modifier
                .fillMaxWidth()
                .then(borderModifier)
                .clip(shape)
                .hoverable(interactionSource)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .vaultSecondaryClickInspect(item.id, onSecondaryInspect)
                .semantics(mergeDescendants = true) {
                    if (selected) {
                        stateDescription = "Selected"
                    }
                },
    ) {
        Column(modifier = Modifier.padding(VaultDimens.md)) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(1.4f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(tone.container),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = vaultItemMonogram(item),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = tone.content,
                )
                if (imageLoader != null && item.thumbKey != null) {
                    AsyncImage(
                        model = VaultThumbnailRequest(item),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        imageLoader = imageLoader,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Spacer(Modifier.height(VaultDimens.sm))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onToggleStarred,
                    modifier =
                        Modifier.semantics {
                            contentDescription = if (item.isStarred) "Unstar ${item.name}" else "Star ${item.name}"
                        },
                ) {
                    Text(
                        text = if (item.isStarred) "★" else "☆",
                        style = MaterialTheme.typography.titleMedium,
                        color =
                            if (item.isStarred) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                    )
                }
            }
            Text(
                text = vaultItemMeta(item),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VaultListRow(
    item: VaultUiItem,
    selected: Boolean,
    focused: Boolean = false,
    imageLoader: ImageLoader?,
    onToggleStarred: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onSecondaryInspect: () -> Unit = {},
) {
    val tone = vaultCategoryTone(item.category, MaterialTheme.colorScheme)
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    Surface(
        shape = RoundedCornerShape(14.dp),
        color =
            when {
                selected -> MaterialTheme.colorScheme.primaryContainer
                isHovered -> MaterialTheme.colorScheme.surfaceContainerHigh
                else -> MaterialTheme.colorScheme.surfaceContainerLow
            },
        modifier =
            Modifier
                .fillMaxWidth()
                .then(
                    if (focused) {
                        Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(14.dp))
                    } else {
                        Modifier
                    },
                ).hoverable(interactionSource)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .vaultSecondaryClickInspect(item.id, onSecondaryInspect)
                .semantics(mergeDescendants = true) {
                    if (selected) {
                        stateDescription = "Selected"
                    }
                },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = VaultDimens.md, vertical = VaultDimens.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(VaultDimens.md),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(tone.container),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = vaultItemMonogram(item),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = tone.content,
                    maxLines = 1,
                )
                if (imageLoader != null && item.thumbKey != null) {
                    AsyncImage(
                        model = VaultThumbnailRequest(item),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        imageLoader = imageLoader,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = vaultItemMeta(item),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            TextButton(
                onClick = onToggleStarred,
                modifier =
                    Modifier.semantics {
                        contentDescription = if (item.isStarred) "Unstar ${item.name}" else "Star ${item.name}"
                    },
            ) {
                Text(
                    text = if (item.isStarred) "★" else "☆",
                    style = MaterialTheme.typography.titleMedium,
                    color =
                        if (item.isStarred) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }
        }
    }
}

@Composable
private fun VaultFilesEmptyState(
    section: VaultUiSection,
    searchText: String = "",
) {
    val (title, body) =
        if (searchText.isNotBlank()) {
            "No results for \"$searchText\"" to "Check the spelling or try a different search."
        } else {
            when (section) {
                VaultUiSection.FILES -> "No files here yet" to "Upload files or create an encrypted folder to get started."
                VaultUiSection.RECENT -> "No recent files" to "Files you open or upload will show up here."
                VaultUiSection.STARRED -> "No starred files yet" to "Star files to pin them here for quick access."
                VaultUiSection.OFFLINE_READY -> "No offline files yet" to "Download files to make them available offline."
                VaultUiSection.TRASH -> "Trash is empty" to "Trashed files stay here for 30 days before permanent deletion."
            }
        }
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier =
                    Modifier
                        .size(72.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = vaultSectionLabel(section).take(1),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(VaultDimens.md))
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            )
            Spacer(Modifier.height(VaultDimens.xs))
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** "5.2 MB · Video · Offline" — offline badge as text suffix (never color-alone). */
private fun vaultItemMeta(item: VaultUiItem): String {
    val base =
        if (item.isFolder) {
            vaultCategoryLabel(item.category)
        } else {
            "${formatVaultUiBytes(item.sizeBytes)} · ${vaultCategoryLabel(item.category)}"
        }
    return if (item.isOfflineCached) "$base · Offline" else base
}

private fun vaultItemMonogram(item: VaultUiItem): String {
    if (item.isFolder) {
        return item.name
            .split(' ', '_', '-')
            .filter { it.isNotBlank() }
            .take(2)
            .joinToString("") { it.take(1) }
            .uppercase()
            .ifBlank { "▭" }
    }
    val ext = item.name.substringAfterLast('.', "").uppercase()
    return ext.ifBlank { vaultCategoryLabel(item.category).take(3).uppercase() }
}

/**
 * Desktop secondary-click (right-click) inspect. CMP common `combinedClickable`
 * has no secondary param; raw pointer events expose buttons in commonMain.
 * Observes without consuming — click/long-press handling is unaffected.
 */
private fun Modifier.vaultSecondaryClickInspect(
    itemId: String,
    onSecondaryClick: () -> Unit,
): Modifier =
    pointerInput(itemId) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull()
                if (event.type == PointerEventType.Press &&
                    change?.type == PointerType.Mouse &&
                    event.buttons.isSecondaryPressed
                ) {
                    onSecondaryClick()
                }
            }
        }
    }

/** Arrow/Home/End focus movement + Enter/Space activation for grid/list (phase 3.3). */
private fun handleVaultNavKey(
    event: KeyEvent,
    columns: Int,
    itemCount: Int,
    focusedIndex: Int,
    onMoveFocus: (Int) -> Unit,
    onActivate: () -> Unit,
    onToggleFocused: () -> Unit,
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    val last = (itemCount - 1).coerceAtLeast(0)
    return when (event.key) {
        Key.DirectionDown -> {
            onMoveFocus((focusedIndex + columns).coerceAtMost(last))
            true
        }
        Key.DirectionUp -> {
            onMoveFocus((focusedIndex - columns).coerceAtLeast(0))
            true
        }
        Key.DirectionRight -> {
            onMoveFocus((focusedIndex + 1).coerceAtMost(last))
            true
        }
        Key.DirectionLeft -> {
            onMoveFocus((focusedIndex - 1).coerceAtLeast(0))
            true
        }
        Key.Home -> {
            onMoveFocus(0)
            true
        }
        Key.End -> {
            onMoveFocus(last)
            true
        }
        Key.Enter, Key.NumPadEnter -> {
            onActivate()
            true
        }
        Key.Space -> {
            onToggleFocused()
            true
        }
        else -> {
            false
        }
    }
}