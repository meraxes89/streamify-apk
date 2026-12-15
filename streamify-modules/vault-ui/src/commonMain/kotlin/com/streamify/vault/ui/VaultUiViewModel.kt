package com.streamify.vault.ui

import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.VaultInputSource
import com.streamify.vault.api.VaultUnlockState
import com.streamify.vault.ui.model.VaultSelectionState
import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.model.VaultUiQuery
import com.streamify.vault.ui.model.VaultUiQuota
import com.streamify.vault.ui.model.VaultUiSection
import com.streamify.vault.ui.model.VaultUiSort
import com.streamify.vault.ui.model.VaultUiTransfer
import com.streamify.vault.ui.seam.VaultUiRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class VaultUiScreen {
    BROWSE,
    TRANSFERS,
}

data class VaultUiState(
    val screen: VaultUiScreen = VaultUiScreen.BROWSE,
    val section: VaultUiSection = VaultUiSection.FILES,
    /** Breadcrumb stack root→current folder (empty = section root). */
    val folderPath: List<VaultUiItem> = emptyList(),
    val searchText: String = "",
    val category: MediaCategory? = null,
    val sort: VaultUiSort = VaultUiSort.NAME_ASC,
    val items: List<VaultUiItem> = emptyList(),
    val folders: List<VaultUiItem> = emptyList(),
    val selection: VaultSelectionState = VaultSelectionState(),
    val transfers: List<VaultUiTransfer> = emptyList(),
    val quota: VaultUiQuota? = null,
    val syncLabel: String? = null,
    /** Section-rail collapse (236dp ↔ 72dp); persisted by the host layer in phase 3. */
    val railCollapsed: Boolean = false,
    /** Grid vs list presentation (phase 2.2). */
    val isGridMode: Boolean = true,
    /** Grid cell-density index 0 (largest cells) .. 4 (smallest); see VaultFilesScreen zoom table. */
    val zoomIndex: Int = 2,
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
    /** A bulk operation (trash/move/download/…) is in flight; further bulk calls are dropped. */
    val bulkInFlight: Boolean = false,
    /** Vault locked: browse data cleared, host pops to the gate. */
    val isLocked: Boolean = false,
) {
    val folderId: String?
        get() = folderPath.lastOrNull()?.id

    val folderName: String?
        get() = folderPath.lastOrNull()?.name

    fun toQuery(): VaultUiQuery =
        VaultUiQuery(
            section = section,
            folderId = folderId,
            searchText = searchText,
            category = category,
            sort = sort,
        )
}

/**
 * Shell ViewModel: owns section/query/rail state, item/quota/sync/transfers
 * observation, lock clearing, and bulk-action delegation. Plain class (not
 * AndroidX ViewModel) so the module stays platform-free; the composeApp host
 * constructs it (restoring [initialState] after rotation/preview navigation)
 * and calls [onCleared].
 */
class VaultUiViewModel(
    private val repository: VaultUiRepository,
    dispatcher: CoroutineDispatcher = Dispatchers.Main,
    initialState: VaultUiState = VaultUiState(),
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private val _uiState = MutableStateFlow(initialState)
    val uiState: StateFlow<VaultUiState> = _uiState.asStateFlow()

    private var itemsJob: Job? = null
    private var searchJob: Job? = null

    init {
        refreshItems()
        launchCollecting(
            flow = { repository.observeQuota() },
            onEach = { quota -> _uiState.update { it.copy(quota = quota) } },
        )
        launchCollecting(
            flow = { repository.observeSyncLabel() },
            onEach = { label -> _uiState.update { it.copy(syncLabel = label) } },
        )
        launchCollecting(
            flow = { repository.observeTransfers() },
            onEach = { transfers -> _uiState.update { it.copy(transfers = transfers) } },
        )
        launchCollecting(
            flow = { repository.observeFolders() },
            onEach = { folders -> _uiState.update { it.copy(folders = folders) } },
        )
        launchCollecting(
            flow = { repository.observeUnlockState() },
            onEach = { unlock ->
                when (unlock) {
                    VaultUnlockState.LOCKED, VaultUnlockState.NOT_INITIALIZED -> {
                        itemsJob?.cancel()
                        _uiState.update {
                            it.copy(
                                isLocked = true,
                                items = emptyList(),
                                selection = VaultSelectionState(),
                                isLoading = false,
                                errorMessage = null,
                            )
                        }
                    }
                    VaultUnlockState.UNLOCKED -> {
                        val wasLocked = _uiState.value.isLocked
                        _uiState.update { it.copy(isLocked = false) }
                        if (wasLocked) refreshItems()
                    }
                    else -> {
                        Unit
                    }
                }
            },
        )
    }

    fun setScreen(screen: VaultUiScreen) {
        _uiState.update { it.copy(screen = screen) }
    }

    fun selectSection(section: VaultUiSection) {
        // Re-tapping the current section resets to its root (clears any folder
        // stack); a different section swaps the query. Selection always clears.
        _uiState.update {
            it.copy(
                section = section,
                folderPath = emptyList(),
                selection = VaultSelectionState(),
                isLoading = true,
            )
        }
        refreshItems()
    }

    fun setSearchText(text: String) {
        if (text == _uiState.value.searchText) return
        // Selection clears immediately: ids filtered out of view must never
        // stay actionable (the old workspace had the same phantom-id guard).
        _uiState.update { it.copy(searchText = text, selection = VaultSelectionState()) }
        searchJob?.cancel()
        searchJob =
            scope.launch {
                delay(SEARCH_DEBOUNCE_MS)
                refreshItems()
            }
    }

    fun setCategory(category: MediaCategory?) {
        _uiState.update { it.copy(category = category, selection = VaultSelectionState()) }
        refreshItems()
    }

    fun setSort(sort: VaultUiSort) {
        _uiState.update { it.copy(sort = sort) }
        refreshItems()
    }

    fun openFolder(item: VaultUiItem) {
        if (!item.isFolder) return
        _uiState.update { cur ->
            val currentPath =
                if (cur.section == VaultUiSection.FILES) cur.folderPath else emptyList()
            val newPath =
                when {
                    // Descending one level (root case: both parents null).
                    currentPath.lastOrNull()?.id == item.parentId -> {
                        currentPath + item
                    }
                    // Re-opening an ancestor (e.g. from search results): truncate to it.
                    currentPath.any { it.id == item.id } -> {
                        currentPath.takeWhile { it.id != item.id } + item
                    }
                    // Jumped from a section/search: start a fresh stack at this folder.
                    else -> {
                        listOf(item)
                    }
                }
            cur.copy(
                section = VaultUiSection.FILES,
                folderPath = newPath,
                searchText = "",
                category = null,
                selection = VaultSelectionState(),
                isLoading = true,
            )
        }
        refreshItems()
    }

    fun navigateToRoot() {
        _uiState.update {
            it.copy(folderPath = emptyList(), selection = VaultSelectionState(), isLoading = true)
        }
        refreshItems()
    }

    /** Pops one breadcrumb level (header ‹). */
    fun navigateUp() {
        _uiState.update { cur ->
            cur.copy(
                folderPath = cur.folderPath.dropLast(1),
                selection = VaultSelectionState(),
                isLoading = true,
            )
        }
        refreshItems()
    }

    /** Breadcrumb tap: index -1 = section root, otherwise truncate to that crumb. */
    fun navigateToCrumb(index: Int) {
        _uiState.update { cur ->
            cur.copy(
                folderPath = if (index < 0) emptyList() else cur.folderPath.take(index + 1),
                searchText = "",
                category = null,
                selection = VaultSelectionState(),
                isLoading = true,
            )
        }
        refreshItems()
    }

    fun toggleSelection(item: VaultUiItem) {
        _uiState.update { it.copy(selection = it.selection.toggled(item)) }
    }

    fun selectRangeTo(target: VaultUiItem) {
        _uiState.update { it.copy(selection = it.selection.ranged(target, it.items)) }
    }

    fun selectAllVisible() {
        _uiState.update { it.copy(selection = it.selection.selectedAll(it.items)) }
    }

    fun clearSelection() {
        _uiState.update { it.copy(selection = VaultSelectionState()) }
    }

    /** Stars every selected item, or unstars all when everything selected is already starred. */
    fun starSelection() {
        val state = _uiState.value
        val selectedItems = state.items.filter { state.selection.isSelected(it) }
        if (selectedItems.isEmpty()) return
        val starred = selectedItems.any { !it.isStarred }
        launchBulk {
            selectedItems.forEach { repository.setStarred(it.id, it.isFolder, starred) }
        }
    }

    fun trashSelection() {
        val selection = _uiState.value.selection
        if (!selection.isActive) return
        val folderIds = selection.folderIds.toList()
        val fileIds = selection.fileIds.toList()
        launchBulk(capturedFolderIds = folderIds.toSet(), capturedFileIds = fileIds.toSet()) {
            repository.moveToTrash(folderIds, fileIds)
        }
    }

    fun restoreSelection() {
        val selection = _uiState.value.selection
        if (!selection.isActive) return
        val folderIds = selection.folderIds.toList()
        val fileIds = selection.fileIds.toList()
        launchBulk(capturedFolderIds = folderIds.toSet(), capturedFileIds = fileIds.toSet()) {
            repository.restoreFromTrash(folderIds, fileIds)
        }
    }

    fun downloadSelection() {
        enqueueDownloads(
            _uiState.value.selection.fileIds
                .toList(),
        )
    }

    fun evictSelection() {
        evictOfflineCopy(
            _uiState.value.selection.fileIds
                .toList(),
        )
    }

    fun moveSelectionTo(targetFolderId: String?) {
        val selection = _uiState.value.selection
        if (!selection.isActive) return
        val folderIds = selection.folderIds.toList()
        val fileIds = selection.fileIds.toList()
        launchBulk(capturedFolderIds = folderIds.toSet(), capturedFileIds = fileIds.toSet()) {
            repository.moveItems(folderIds, fileIds, targetFolderId)
        }
    }

    fun toggleGridMode() {
        _uiState.update { it.copy(isGridMode = !it.isGridMode) }
    }

    fun zoomIn() {
        _uiState.update { it.copy(zoomIndex = (it.zoomIndex + 1).coerceAtMost(MAX_ZOOM_INDEX)) }
    }

    fun zoomOut() {
        _uiState.update { it.copy(zoomIndex = (it.zoomIndex - 1).coerceAtLeast(0)) }
    }

    fun setRailCollapsed(collapsed: Boolean) {
        _uiState.update { it.copy(railCollapsed = collapsed) }
    }

    fun toggleRailCollapsed() {
        _uiState.update { it.copy(railCollapsed = !it.railCollapsed) }
    }

    fun toggleStarred(item: VaultUiItem) {
        scope.launch {
            try {
                repository.setStarred(item.id, item.isFolder, starred = !item.isStarred)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                reportError(e)
            }
        }
    }

    fun moveToTrash(
        folderIds: List<String>,
        fileIds: List<String>,
    ) {
        launchBulk { repository.moveToTrash(folderIds, fileIds) }
    }

    fun restoreFromTrash(
        folderIds: List<String>,
        fileIds: List<String>,
    ) {
        launchBulk { repository.restoreFromTrash(folderIds, fileIds) }
    }

    fun enqueueDownloads(fileIds: List<String>) {
        if (fileIds.isEmpty()) return
        launchBulk { repository.enqueueDownloads(fileIds) }
    }

    fun evictOfflineCopy(fileIds: List<String>) {
        if (fileIds.isEmpty()) return
        launchBulk { repository.evictOfflineCopy(fileIds) }
    }

    fun trashItem(item: VaultUiItem) {
        if (item.isFolder) {
            moveToTrash(listOf(item.id), emptyList())
        } else {
            moveToTrash(emptyList(), listOf(item.id))
        }
    }

    fun restoreItem(item: VaultUiItem) {
        if (item.isFolder) {
            restoreFromTrash(listOf(item.id), emptyList())
        } else {
            restoreFromTrash(emptyList(), listOf(item.id))
        }
    }

    fun downloadItem(item: VaultUiItem) {
        // Folders have no offline copy; the engine call would fail on the id.
        if (item.isFolder) return
        enqueueDownloads(listOf(item.id))
    }

    fun evictItem(item: VaultUiItem) {
        if (item.isFolder) return
        evictOfflineCopy(listOf(item.id))
    }

    fun moveItemTo(
        item: VaultUiItem,
        targetFolderId: String?,
    ) {
        launchBulk {
            if (item.isFolder) {
                repository.moveItems(listOf(item.id), emptyList(), targetFolderId)
            } else {
                repository.moveItems(emptyList(), listOf(item.id), targetFolderId)
            }
        }
    }

    fun moveItems(
        folderIds: List<String>,
        fileIds: List<String>,
        targetFolderId: String?,
    ) {
        launchBulk { repository.moveItems(folderIds, fileIds, targetFolderId) }
    }

    /**
     * Fire-and-forget export launched on the VM scope; returns the [Job] so the
     * host's save-dialog queue can await completion before advancing.
     */
    fun exportFile(
        item: VaultUiItem,
        destination: String,
    ): Job =
        scope.launch {
            try {
                repository
                    .exportFile(item.id, destination)
                    .onFailure { err -> reportError(err) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                reportError(e)
            }
        }

    fun importDroppedSources(sources: List<VaultInputSource>) {
        if (sources.isEmpty()) return
        if (sources.size > MAX_IMPORT_SOURCES) {
            reportError(
                IllegalArgumentException(
                    "Too many files at once — importing the first $MAX_IMPORT_SOURCES",
                ),
            )
        }
        val capped = sources.take(MAX_IMPORT_SOURCES)
        val targetFolderId = _uiState.value.folderId
        launchBulk {
            repository.importSources(capped, targetFolderId)
        }
    }

    fun createFolder(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val parentId = _uiState.value.folderId
        launchBulk { repository.createFolder(trimmed, parentId) }
    }

    fun renameItem(
        item: VaultUiItem,
        newName: String,
    ) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        launchBulk { repository.renameItem(item.id, item.isFolder, trimmed) }
    }

    fun emptyTrash() {
        launchBulk { repository.emptyTrash() }
    }

    fun pauseTransfer(transferId: String) {
        launchTransferControl { repository.pauseTransfer(transferId) }
    }

    fun resumeTransfer(transferId: String) {
        launchTransferControl { repository.resumeTransfer(transferId) }
    }

    fun cancelTransfer(transferId: String) {
        launchTransferControl { repository.cancelTransfer(transferId) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun onCleared() {
        scope.cancel()
    }

    /**
     * Runs [block] as a guarded bulk op: dropped while another bulk op is in
     * flight, failures surface via [reportError], and on success only the ids
     * captured at launch are removed from the (possibly newer) selection.
     */
    private fun launchBulk(
        capturedFolderIds: Set<String> = emptySet(),
        capturedFileIds: Set<String> = emptySet(),
        block: suspend () -> Unit,
    ) {
        if (_uiState.value.bulkInFlight) return
        _uiState.update { it.copy(bulkInFlight = true) }
        scope.launch {
            try {
                block()
                if (capturedFolderIds.isNotEmpty() || capturedFileIds.isNotEmpty()) {
                    _uiState.update { cur ->
                        cur.copy(
                            selection =
                                cur.selection.copy(
                                    folderIds = cur.selection.folderIds - capturedFolderIds,
                                    fileIds = cur.selection.fileIds - capturedFileIds,
                                ),
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                reportError(e)
            } finally {
                _uiState.update { it.copy(bulkInFlight = false) }
            }
        }
    }

    private fun launchTransferControl(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                reportError(e)
            }
        }
    }

    private fun reportError(err: Throwable) {
        _uiState.update { it.copy(errorMessage = err.message ?: err.toString()) }
    }

    /** Collects [flow], surfacing failures and retrying briefly instead of dying silently. */
    private fun <T> launchCollecting(
        flow: () -> Flow<T>,
        onEach: (T) -> Unit,
    ) {
        scope.launch {
            var attempt = 0
            while (true) {
                try {
                    flow().collect(onEach)
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    reportError(e)
                    attempt++
                    if (attempt >= MAX_COLLECT_ATTEMPTS) break
                    delay(RETRY_DELAY_MS * attempt)
                }
            }
        }
    }

    private fun refreshItems() {
        itemsJob?.cancel()
        val query = _uiState.value.toQuery()
        itemsJob =
            scope.launch {
                try {
                    repository.observeItems(query).collect { items ->
                        _uiState.update { cur ->
                            cur.copy(
                                items = items,
                                isLoading = false,
                                selection = cur.selection.prunedTo(items),
                            )
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    reportError(e)
                    _uiState.update { it.copy(isLoading = false) }
                }
            }
    }

    private companion object {
        const val MAX_ZOOM_INDEX = 4
        const val SEARCH_DEBOUNCE_MS = 200L
        const val MAX_COLLECT_ATTEMPTS = 3
        const val RETRY_DELAY_MS = 500L
        const val MAX_IMPORT_SOURCES = 10_000
    }
}