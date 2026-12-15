package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.maxrave.simpmusic.expect.ui.VerticalScrollBar
import com.maxrave.simpmusic.ui.icon.AddPhotoAlternate
import com.maxrave.simpmusic.ui.icon.CheckCircle
import com.maxrave.simpmusic.ui.icon.Close
import com.maxrave.simpmusic.ui.icon.Delete
import com.maxrave.simpmusic.ui.icon.Download
import com.maxrave.simpmusic.ui.icon.DownloadForOffline
import com.maxrave.simpmusic.ui.icon.Edit
import com.maxrave.simpmusic.ui.icon.Memory
import com.maxrave.simpmusic.ui.icon.Movie
import com.maxrave.simpmusic.ui.icon.MusicNote
import com.maxrave.simpmusic.ui.icon.PlayCircle
import com.maxrave.simpmusic.ui.icon.ReceiptLong
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.Star
import com.maxrave.simpmusic.ui.icon.StarBorder
import com.maxrave.simpmusic.ui.theme.AppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.typo
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.VaultFile
import com.streamify.vault.api.VaultFolder
import com.streamify.vault.api.VaultItem
import com.streamify.vault.api.VaultItemState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlin.time.Clock

internal fun vaultGridColumns(windowClass: AppWindowSizeClass): Int =
    when (windowClass) {
        AppWindowSizeClass.Compact -> 2
        AppWindowSizeClass.Medium -> 3
        AppWindowSizeClass.Expanded -> 4
    }

/** Placeholder rows shown while the first items emission is in flight (items == null). */
@Composable
private fun VaultBrowserSkeleton(
    isGridMode: Boolean,
    windowClass: AppWindowSizeClass,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize()) {
        if (isGridMode) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(vaultGridColumns(windowClass)),
                contentPadding = contentPadding,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            ) {
                items(12) {
                    Box(
                        modifier =
                            Modifier
                                .height(168.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = contentPadding,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            ) {
                items(10) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(64.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun VaultItemBrowser(
    items: List<VaultItem>?,
    isGridMode: Boolean,
    windowClass: AppWindowSizeClass,
    gridState: LazyGridState,
    listState: LazyListState,
    selectedFolderIds: Set<String>,
    selectedFileIds: Set<String>,
    inTrash: Boolean,
    contentPadding: PaddingValues,
    onVisibleFileIdsSettled: (List<String>) -> Unit,
    onItemClick: (VaultItem) -> Unit,
    onItemLongClick: (VaultItem) -> Unit,
    onToggleStar: (VaultItem) -> Unit,
    modifier: Modifier = Modifier,
    searchQuery: String = "",
    onClearSearch: () -> Unit = {},
    onItemSecondaryClick: (VaultItem) -> Unit = {},
) {
    if (items == null) {
        VaultBrowserSkeleton(
            isGridMode = isGridMode,
            windowClass = windowClass,
            contentPadding = contentPadding,
            modifier = modifier,
        )
        return
    }

    if (items.isEmpty()) {
        Box(
            modifier = modifier.fillMaxSize().padding(contentPadding),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    SimpIcons.Memory,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(40.dp),
                )
                if (searchQuery.isNotBlank()) {
                    Text(
                        text = "No results for \"$searchQuery\"",
                        style = typo().titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "Check the spelling or try a different search.",
                        style = typo().bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = onClearSearch) {
                        Text("Clear search")
                    }
                } else {
                    Text(
                        text = if (inTrash) "Trash is empty" else "No files here yet",
                        style = typo().titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!inTrash) {
                        Text(
                            text = "Upload files or create an encrypted folder to get started.",
                            style = typo().bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        return
    }

    if (isGridMode) {
        ObserveVisibleGridFiles(gridState, items, onVisibleFileIdsSettled)

        val columns = vaultGridColumns(windowClass)

        Box(modifier = modifier.fillMaxSize()) {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(columns),
                contentPadding = contentPadding,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            ) {
                items(
                    items,
                    key = { it.id },
                    contentType = { if (it is VaultItem.Folder) "folder" else "file" },
                ) { item ->
                    val selected =
                        when (item) {
                            is VaultItem.Folder -> item.id in selectedFolderIds
                            is VaultItem.File -> item.id in selectedFileIds
                        }
                    VaultGridCard(
                        item = item,
                        selected = selected,
                        highlightQuery = searchQuery,
                        onClick = { onItemClick(item) },
                        onLongClick = { onItemLongClick(item) },
                        onSecondaryClick = { onItemSecondaryClick(item) },
                        onToggleStar = { onToggleStar(item) },
                    )
                }
            }
            VerticalScrollBar(
                scrollState = gridState,
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }
    } else {
        LaunchedEffect(listState, items) {
            // Map by stable item key, not index (#642): indices shift during delta-sync inserts.
            val fileIdsByKey =
                items.mapNotNull { (it as? VaultItem.File)?.let { file -> file.id to file.file.fileId } }.toMap()
            snapshotFlow {
                if (listState.isScrollInProgress) {
                    null
                } else {
                    listState.layoutInfo.visibleItemsInfo.mapNotNull { info -> fileIdsByKey[info.key] }
                }
            }.filterNotNull()
                .distinctUntilChanged()
                .collect { visibleIds ->
                    onVisibleFileIdsSettled(visibleIds)
                }
        }

        Box(modifier = modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                contentPadding = contentPadding,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            ) {
                items(
                    items,
                    key = { it.id },
                    contentType = { if (it is VaultItem.Folder) "folder" else "file" },
                ) { item ->
                    val selected =
                        when (item) {
                            is VaultItem.Folder -> item.id in selectedFolderIds
                            is VaultItem.File -> item.id in selectedFileIds
                        }
                    VaultListRow(
                        item = item,
                        selected = selected,
                        highlightQuery = searchQuery,
                        onClick = { onItemClick(item) },
                        onLongClick = { onItemLongClick(item) },
                        onSecondaryClick = { onItemSecondaryClick(item) },
                        onToggleStar = { onToggleStar(item) },
                    )
                }
            }
            VerticalScrollBar(
                scrollState = listState,
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }
    }
}

@Composable
private fun ObserveVisibleGridFiles(
    gridState: LazyGridState,
    items: List<VaultItem>,
    onVisibleFileIdsSettled: (List<String>) -> Unit,
) {
    LaunchedEffect(gridState, items) {
        // Map by stable item key, not index (#642): indices shift during delta-sync inserts.
        val fileIdsByKey =
            items.mapNotNull { (it as? VaultItem.File)?.let { file -> file.id to file.file.fileId } }.toMap()
        snapshotFlow {
            if (gridState.isScrollInProgress) {
                null
            } else {
                gridState.layoutInfo.visibleItemsInfo.mapNotNull { info -> fileIdsByKey[info.key] }
            }
        }.filterNotNull()
            .distinctUntilChanged()
            .collect { visibleIds ->
                onVisibleFileIdsSettled(visibleIds)
            }
    }
}

/**
 * Thumbnail with category-icon placeholder/error (never a blank box) and a memory-cache key
 * of fileId:version so a regenerated thumbnail at the same path cannot serve stale pixels.
 * contentDescription is null: card semantics describe the item (see vaultItemSummary).
 */
@Composable
private fun VaultThumbImage(
    file: VaultFile,
    modifier: Modifier = Modifier,
) {
    val context = LocalPlatformContext.current
    val path = file.localThumbPath.orEmpty()
    val request =
        remember(path, file.fileId, file.version, context) {
            ImageRequest
                .Builder(context)
                .data(path)
                .memoryCacheKey("${file.fileId}:${file.version}")
                .crossfade(150)
                .build()
        }
    AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        placeholder = rememberVectorPainter(categoryIcon(file.mediaCategory)),
        error = rememberVectorPainter(categoryIcon(file.mediaCategory)),
        modifier = modifier,
    )
}

/** One-line TalkBack summary for a card ("photo.jpg, Images, 2 MB, offline, starred"). */
private fun vaultItemSummary(item: VaultItem): String =
    when (item) {
        is VaultItem.Folder -> {
            buildString {
                append(item.name)
                append(", folder")
                if (item.isStarred) append(", starred")
            }
        }
        is VaultItem.File -> {
            val file = item.file
            buildString {
                append(file.name)
                append(", ")
                append(categoryDisplayName(file.mediaCategory))
                append(", ")
                append(formatVaultBytes(file.sizeBytes))
                if (file.isOfflineCached) append(", offline")
                if (file.isStarred) append(", starred")
            }
        }
    }

/**
 * Desktop secondary-click (right-click) inspect. CMP common `detectTapGestures`
 * has no `onSecondaryClick` (deferred from #642), but raw pointer events expose
 * buttons/pointer type in commonMain. Observes without consuming, so the
 * co-located click/long-press handling is unaffected; mouse pointers only.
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VaultGridCard(
    item: VaultItem,
    selected: Boolean,
    highlightQuery: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onSecondaryClick: () -> Unit,
    onToggleStar: () -> Unit,
) {
    val containerColor =
        if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        }
    val borderModifier =
        if (selected) {
            Modifier.border(1.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(20.dp))
        } else {
            Modifier
        }

    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .then(borderModifier)
                .clip(RoundedCornerShape(20.dp))
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .vaultSecondaryClickInspect(item.id, onSecondaryClick),
        shape = RoundedCornerShape(20.dp),
        color = containerColor,
        tonalElevation = if (selected) 3.dp else 1.dp,
    ) {
        when (item) {
            is VaultItem.Folder -> {
                val folderTint = vaultFolderIconTint(item.folder.colorHex, MaterialTheme.colorScheme.primary)
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(folderTint.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(SimpIcons.Memory, contentDescription = null, tint = folderTint, modifier = Modifier.size(22.dp))
                        }
                        IconButton(onClick = onToggleStar, modifier = Modifier.size(28.dp)) {
                            Icon(
                                if (item.isStarred) SimpIcons.Star else SimpIcons.StarBorder,
                                contentDescription = "Star folder",
                                tint = if (item.isStarred) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    Column(
                        modifier =
                            Modifier.semantics(mergeDescendants = true) {
                                contentDescription = vaultItemSummary(item)
                                if (selected) stateDescription = "Selected"
                            },
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = highlightVaultMatch(item.name, highlightQuery),
                            style = typo().titleSmall.copy(fontWeight = FontWeight.Medium),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Encrypted Folder",
                            style = typo().labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            is VaultItem.File -> {
                val file = item.file
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(104.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!file.localThumbPath.isNullOrBlank()) {
                            VaultThumbImage(file = file, modifier = Modifier.fillMaxSize())
                        } else {
                            Icon(
                                categoryIcon(file.mediaCategory),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(32.dp),
                            )
                        }
                        if (file.isOfflineCached) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp),
                            ) {
                                Text(
                                    text = "Offline",
                                    style = typo().labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = highlightVaultMatch(file.name, highlightQuery),
                            style = typo().bodyMedium.copy(fontWeight = FontWeight.Medium),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .semantics {
                                        contentDescription = vaultItemSummary(item)
                                        if (selected) stateDescription = "Selected"
                                    },
                        )
                        IconButton(onClick = onToggleStar, modifier = Modifier.size(26.dp)) {
                            Icon(
                                if (file.isStarred) SimpIcons.Star else SimpIcons.StarBorder,
                                contentDescription = "Star file",
                                tint = if (file.isStarred) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    Text(
                        text = "${formatVaultBytes(file.sizeBytes)} · ${categoryDisplayName(file.mediaCategory)}",
                        style = typo().labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VaultListRow(
    item: VaultItem,
    selected: Boolean,
    highlightQuery: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onSecondaryClick: () -> Unit,
    onToggleStar: () -> Unit,
) {
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .vaultSecondaryClickInspect(item.id, onSecondaryClick),
        shape = RoundedCornerShape(14.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (item) {
                is VaultItem.Folder -> {
                    val tint = vaultFolderIconTint(item.folder.colorHex, MaterialTheme.colorScheme.primary)
                    Box(
                        modifier =
                            Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(tint.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(SimpIcons.Memory, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
                    }
                    Column(
                        modifier =
                            Modifier
                                .weight(1f)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = vaultItemSummary(item)
                                    if (selected) stateDescription = "Selected"
                                },
                    ) {
                        Text(
                            highlightVaultMatch(item.name, highlightQuery),
                            style = typo().bodyMedium.copy(fontWeight = FontWeight.Medium),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text("Folder", style = typo().labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                is VaultItem.File -> {
                    val file = item.file
                    Box(
                        modifier =
                            Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!file.localThumbPath.isNullOrBlank()) {
                            VaultThumbImage(file = file, modifier = Modifier.fillMaxSize())
                        } else {
                            Icon(categoryIcon(file.mediaCategory), contentDescription = null, modifier = Modifier.size(20.dp))
                        }
                    }
                    Column(
                        modifier =
                            Modifier
                                .weight(1f)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = vaultItemSummary(item)
                                    if (selected) stateDescription = "Selected"
                                },
                    ) {
                        Text(
                            highlightVaultMatch(file.name, highlightQuery),
                            style = typo().bodyMedium.copy(fontWeight = FontWeight.Medium),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${formatVaultBytes(file.sizeBytes)} · ${if (file.isOfflineCached) "Offline Ready" else "Cloud Only"}",
                            style = typo().labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            IconButton(onClick = onToggleStar, modifier = Modifier.size(32.dp)) {
                Icon(
                    if (item.isStarred) SimpIcons.Star else SimpIcons.StarBorder,
                    contentDescription = "Star",
                    tint = if (item.isStarred) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/** Shared Empty-Trash confirmation (workspace + settings had drifted copies, #642). */
@Composable
internal fun VaultEmptyTrashConfirmDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Empty Trash Permanently?") },
        text = {
            Text(
                "All trashed files and folders will be cryptographically erased by destroying their wrapped DEKs and purging local offline copies. This cannot be undone.",
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) {
                Text("Empty Trash")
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
internal fun VaultInspectorContent(
    item: VaultItem,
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
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxHeight().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Inspector",
                style = typo().titleSmall.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            IconButton(onClick = onClose) {
                Icon(SimpIcons.Close, contentDescription = "Close inspector")
            }
        }

        when (item) {
            is VaultItem.Folder -> {
                val folder = item.folder
                Text(folder.name, style = typo().titleMedium.copy(fontWeight = FontWeight.SemiBold))
                Text(
                    text = "State: ${folder.state.name}",
                    style = typo().bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Created: ${formatVaultDate(folder.createdAtEpochMs)}",
                    style = typo().bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Modified: ${formatVaultDate(folder.updatedAtEpochMs)}",
                    style = typo().bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                folder.trashedAtEpochMs?.let { trashedAt ->
                    val nowMs = Clock.System.now().toEpochMilliseconds()
                    Text(
                        text = "Trashed: ${formatVaultDate(trashedAt)} (${relativeVaultAge(trashedAt, nowMs)})",
                        style = typo().bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                HorizontalDivider()
                if (folder.state == VaultItemState.TRASHED) {
                    Button(onClick = { onRestore(item) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Restore Folder")
                    }
                } else {
                    Button(onClick = { onOpenFolder(folder) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Open Folder")
                    }
                    OutlinedButton(onClick = { onRename(item) }, modifier = Modifier.fillMaxWidth()) {
                        Icon(SimpIcons.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Rename")
                    }
                    TextButton(onClick = { onMove(item) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Move")
                    }
                    TextButton(onClick = { onTrash(item) }, modifier = Modifier.fillMaxWidth()) {
                        Icon(SimpIcons.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Move to Trash", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            is VaultItem.File -> {
                val file = item.file
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(148.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!file.localThumbPath.isNullOrBlank()) {
                        VaultThumbImage(file = file, modifier = Modifier.fillMaxSize())
                    } else {
                        Icon(categoryIcon(file.mediaCategory), contentDescription = null, modifier = Modifier.size(44.dp))
                    }
                }

                Text(file.name, style = typo().titleMedium.copy(fontWeight = FontWeight.SemiBold))

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Size: ${formatVaultBytes(file.sizeBytes)}", style = typo().bodySmall)
                        Text("Type: ${file.mimeType}", style = typo().bodySmall)
                        Text(
                            "Chunks: ${file.chunkCount} (${if (file.sizeBytes < 4_194_304L) "Packfile Arena" else "64 MiB chunks"})",
                            style = typo().bodySmall,
                        )
                        Text("Created: ${formatVaultDate(file.createdAtEpochMs)}", style = typo().bodySmall)
                        Text("Modified: ${formatVaultDate(file.updatedAtEpochMs)}", style = typo().bodySmall)
                        Text("Version: ${file.version}", style = typo().bodySmall)
                        file.lastOpenedAtEpochMs?.let { lastOpened ->
                            Text("Last opened: ${formatVaultDate(lastOpened)}", style = typo().bodySmall)
                        }
                        file.trashedAtEpochMs?.let { trashedAt ->
                            val nowMs = Clock.System.now().toEpochMilliseconds()
                            Text(
                                text = "Trashed: ${formatVaultDate(trashedAt)} (${relativeVaultAge(trashedAt, nowMs)})",
                                style = typo().bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(
                                SimpIcons.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text("XChaCha20-Poly1305 · BLAKE3 ${file.blake3Hex.take(10)}…", style = typo().labelSmall)
                        }
                    }
                }

                if (file.state == VaultItemState.TRASHED) {
                    Button(onClick = { onRestore(item) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Restore File")
                    }
                } else {
                    val isMedia = file.mediaCategory == MediaCategory.AUDIO || file.mediaCategory == MediaCategory.VIDEO
                    if (isMedia) {
                        if (file.isOfflineCached) {
                            Button(onClick = { onPlayOfflineMedia(file) }, modifier = Modifier.fillMaxWidth()) {
                                Icon(SimpIcons.PlayCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Play in Streamify")
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    SimpIcons.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = "Private playback — secure vault quarantine",
                                    style = typo().labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            Button(onClick = { onDownloadOffline(file) }, modifier = Modifier.fillMaxWidth()) {
                                Icon(SimpIcons.DownloadForOffline, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Download to Play")
                            }
                        }
                    } else if ((file.isOfflineCached || file.sizeBytes <= 16L * 1024L * 1024L) &&
                        (file.mediaCategory == MediaCategory.IMAGE || file.mediaCategory == MediaCategory.DOCUMENT)
                    ) {
                        Button(onClick = { onOpenInlinePreview(file) }, modifier = Modifier.fillMaxWidth()) {
                            Text("Open Inline Preview")
                        }
                    }

                    if (file.isOfflineCached) {
                        OutlinedButton(onClick = { onEvictOfflineCopy(file) }, modifier = Modifier.fillMaxWidth()) {
                            Text("Remove Offline Download")
                        }
                    } else if (!isMedia) {
                        OutlinedButton(onClick = { onDownloadOffline(file) }, modifier = Modifier.fillMaxWidth()) {
                            Icon(SimpIcons.DownloadForOffline, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Download Offline")
                        }
                    }

                    OutlinedButton(onClick = { onExport(file) }, modifier = Modifier.fillMaxWidth()) {
                        Icon(SimpIcons.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Save a copy outside Streamify")
                    }

                    OutlinedButton(onClick = { onRename(item) }, modifier = Modifier.fillMaxWidth()) {
                        Icon(SimpIcons.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Rename")
                    }
                    TextButton(onClick = { onMove(item) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Move")
                    }
                    TextButton(onClick = { onTrash(item) }, modifier = Modifier.fillMaxWidth()) {
                        Icon(SimpIcons.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Move to Trash", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

internal fun categoryIcon(category: MediaCategory): ImageVector =
    when (category) {
        MediaCategory.VIDEO -> SimpIcons.Movie
        MediaCategory.AUDIO -> SimpIcons.MusicNote
        MediaCategory.IMAGE -> SimpIcons.AddPhotoAlternate
        MediaCategory.DOCUMENT -> SimpIcons.ReceiptLong
        MediaCategory.ARCHIVE, MediaCategory.OTHER -> SimpIcons.Memory
    }