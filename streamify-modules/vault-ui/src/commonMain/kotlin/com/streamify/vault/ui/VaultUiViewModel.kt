package com.streamify.vault.ui

import com.streamify.vault.api.MediaCategory
import com.streamify.vault.ui.model.VaultSelectionState
import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.model.VaultUiQuery
import com.streamify.vault.ui.model.VaultUiQuota
import com.streamify.vault.ui.model.VaultUiSection
import com.streamify.vault.ui.model.VaultUiSort
import com.streamify.vault.ui.model.VaultUiTransfer
import com.streamify.vault.ui.seam.VaultUiRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
    val folderId: String? = null,
    val folderName: String? = null,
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
) {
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
 * observation, and bulk-action delegation. Plain class (not AndroidX ViewModel)
 * so the module stays platform-free; the composeApp host constructs it via Koin
 * and calls [onCleared].
 */
class VaultUiViewModel(
    private val repository: VaultUiRepository,
    dispatcher: CoroutineDispatcher = Dispatchers.Main,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private val _uiState = MutableStateFlow(VaultUiState())
    val uiState: StateFlow<VaultUiState> = _uiState.asStateFlow()

    private var itemsJob: Job? = null

    init {
        refreshItems()
        scope.launch {
            repository.observeQuota().collect { quota ->
                _uiState.update { it.copy(quota = quota) }
            }
        }
        scope.launch {
            repository.observeSyncLabel().collect { label ->
                _uiState.update { it.copy(syncLabel = label) }
            }
        }
        scope.launch {
            repository.observeTransfers().collect { transfers ->
                _uiState.update { it.copy(transfers = transfers) }
            }
        }
        scope.launch {
            repository.observeFolders().collect { folders ->
                _uiState.update { it.copy(folders = folders) }
            }
        }
    }

    fun setScreen(screen: VaultUiScreen) {
        _uiState.update { it.copy(screen = screen) }
    }

    fun selectSection(section: VaultUiSection) {
        if (_uiState.value.section == section) return
        _uiState.update {
            it.copy(section = section, folderId = null, folderName = null, selection = VaultSelectionState(), isLoading = true)
        }
        refreshItems()
    }

    fun setSearchText(text: String) {
        _uiState.update { it.copy(searchText = text) }
        refreshItems()
    }

    fun setCategory(category: MediaCategory?) {
        _uiState.update { it.copy(category = category) }
        refreshItems()
    }

    fun setSort(sort: VaultUiSort) {
        _uiState.update { it.copy(sort = sort) }
        refreshItems()
    }

    fun openFolder(item: VaultUiItem) {
        if (!item.isFolder) return
        _uiState.update {
            it.copy(folderId = item.id, folderName = item.name, selection = VaultSelectionState(), isLoading = true)
        }
        refreshItems()
    }

    fun navigateToRoot() {
        _uiState.update {
            it.copy(folderId = null, folderName = null, selection = VaultSelectionState(), isLoading = true)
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
        scope.launch {
            runCatching {
                selectedItems.forEach { repository.setStarred(it.id, it.isFolder, starred) }
            }.onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun trashSelection() {
        val selection = _uiState.value.selection
        if (!selection.isActive) return
        scope.launch {
            runCatching { repository.moveToTrash(selection.folderIds.toList(), selection.fileIds.toList()) }
                .onSuccess { clearSelection() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun restoreSelection() {
        val selection = _uiState.value.selection
        if (!selection.isActive) return
        scope.launch {
            runCatching { repository.restoreFromTrash(selection.folderIds.toList(), selection.fileIds.toList()) }
                .onSuccess { clearSelection() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun downloadSelection() {
        val fileIds =
            _uiState.value.selection.fileIds
                .toList()
        enqueueDownloads(fileIds)
    }

    fun evictSelection() {
        val fileIds =
            _uiState.value.selection.fileIds
                .toList()
        evictOfflineCopy(fileIds)
    }

    fun moveSelectionTo(targetFolderId: String?) {
        val selection = _uiState.value.selection
        if (!selection.isActive) return
        scope.launch {
            runCatching {
                repository.moveItems(selection.folderIds.toList(), selection.fileIds.toList(), targetFolderId)
            }.onSuccess { clearSelection() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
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
            runCatching { repository.setStarred(item.id, item.isFolder, starred = !item.isStarred) }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun moveToTrash(
        folderIds: List<String>,
        fileIds: List<String>,
    ) {
        scope.launch {
            runCatching { repository.moveToTrash(folderIds, fileIds) }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun restoreFromTrash(
        folderIds: List<String>,
        fileIds: List<String>,
    ) {
        scope.launch {
            runCatching { repository.restoreFromTrash(folderIds, fileIds) }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun enqueueDownloads(fileIds: List<String>) {
        if (fileIds.isEmpty()) return
        scope.launch {
            runCatching { repository.enqueueDownloads(fileIds) }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun evictOfflineCopy(fileIds: List<String>) {
        if (fileIds.isEmpty()) return
        scope.launch {
            runCatching { repository.evictOfflineCopy(fileIds) }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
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
        enqueueDownloads(listOf(item.id))
    }

    fun evictItem(item: VaultUiItem) {
        evictOfflineCopy(listOf(item.id))
    }

    fun moveItemTo(
        item: VaultUiItem,
        targetFolderId: String?,
    ) {
        scope.launch {
            runCatching {
                if (item.isFolder) {
                    repository.moveItems(listOf(item.id), emptyList(), targetFolderId)
                } else {
                    repository.moveItems(emptyList(), listOf(item.id), targetFolderId)
                }
            }.onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun moveItems(
        folderIds: List<String>,
        fileIds: List<String>,
        targetFolderId: String?,
    ) {
        scope.launch {
            runCatching { repository.moveItems(folderIds, fileIds, targetFolderId) }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun exportFile(
        item: VaultUiItem,
        destination: String,
    ) {
        scope.launch {
            repository
                .exportFile(item.id, destination)
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun importDroppedFiles(paths: List<String>) {
        if (paths.isEmpty()) return
        val targetFolderId = _uiState.value.folderId
        scope.launch {
            runCatching { repository.importLocalFiles(paths, targetFolderId) }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.message) } }
        }
    }

    fun pauseTransfer(transferId: String) {
        scope.launch { runCatching { repository.pauseTransfer(transferId) } }
    }

    fun resumeTransfer(transferId: String) {
        scope.launch { runCatching { repository.resumeTransfer(transferId) } }
    }

    fun cancelTransfer(transferId: String) {
        scope.launch { runCatching { repository.cancelTransfer(transferId) } }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun onCleared() {
        scope.cancel()
    }

    private fun refreshItems() {
        itemsJob?.cancel()
        val query = _uiState.value.toQuery()
        itemsJob =
            scope.launch {
                repository.observeItems(query).collect { items ->
                    _uiState.update { it.copy(items = items, isLoading = false) }
                }
            }
    }

    private companion object {
        const val MAX_ZOOM_INDEX = 4
    }
}