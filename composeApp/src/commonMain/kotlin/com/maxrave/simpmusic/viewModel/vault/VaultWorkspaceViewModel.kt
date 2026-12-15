package com.maxrave.simpmusic.viewModel.vault

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.maxrave.simpmusic.di.VaultUiFeatureFlags
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.RestoreOutcome
import com.streamify.vault.api.TransferState
import com.streamify.vault.api.VaultApi
import com.streamify.vault.api.VaultFile
import com.streamify.vault.api.VaultFolder
import com.streamify.vault.api.VaultInputSource
import com.streamify.vault.api.VaultItem
import com.streamify.vault.api.VaultQuotaSnapshot
import com.streamify.vault.api.VaultSort
import com.streamify.vault.api.VaultSyncStatus
import com.streamify.vault.api.VaultUnlockState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class VaultWorkspaceSection {
    HOME,
    RECENT,
    STARRED,
    OFFLINE,
    TRASH,
}

data class VaultBreadcrumb(
    val folderId: String?,
    val label: String,
)

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class VaultWorkspaceViewModel(
    private val vaultApi: VaultApi,
) : ViewModel() {
    private val _section = MutableStateFlow(VaultWorkspaceSection.HOME)
    val section: StateFlow<VaultWorkspaceSection> = _section.asStateFlow()

    private val _currentFolderId = MutableStateFlow<String?>(null)
    val currentFolderId: StateFlow<String?> = _currentFolderId.asStateFlow()

    private val _breadcrumbs = MutableStateFlow(listOf(VaultBreadcrumb(null, "My Vault")))
    val breadcrumbs: StateFlow<List<VaultBreadcrumb>> = _breadcrumbs.asStateFlow()

    private val _sort = MutableStateFlow(VaultSort.NAME_ASC)
    val sort: StateFlow<VaultSort> = _sort.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedCategory = MutableStateFlow<MediaCategory?>(null)
    val selectedCategory: StateFlow<MediaCategory?> = _selectedCategory.asStateFlow()

    private val _isGridMode = MutableStateFlow(true)
    val isGridMode: StateFlow<Boolean> = _isGridMode.asStateFlow()

    private val _selectedFolderIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedFolderIds: StateFlow<Set<String>> = _selectedFolderIds.asStateFlow()

    private val _selectedFileIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedFileIds: StateFlow<Set<String>> = _selectedFileIds.asStateFlow()

    // Anchor for shift-range selection: the last item a plain click/long-press selected.
    private val _selectionAnchorId = MutableStateFlow<String?>(null)
    val selectionAnchorId: StateFlow<String?> = _selectionAnchorId.asStateFlow()

    private val _inspectedItem = MutableStateFlow<VaultItem?>(null)
    val inspectedItem: StateFlow<VaultItem?> = _inspectedItem.asStateFlow()

    private val _statusMessages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val statusMessages: SharedFlow<String> = _statusMessages.asSharedFlow()

    // Persistent copy of the latest status message: the SharedFlow above is replay=0, so
    // messages fired while no Vault screen is collecting would vanish. UI collects this
    // StateFlow, shows the message once, then calls clearStatusMessage().
    private val _lastStatusMessage = MutableStateFlow<String?>(null)
    val lastStatusMessage: StateFlow<String?> = _lastStatusMessage.asStateFlow()

    fun clearStatusMessage() {
        _lastStatusMessage.value = null
    }

    private fun emitStatus(message: String) {
        _lastStatusMessage.value = message
        _statusMessages.tryEmit(message)
    }

    private var thumbHydrationJob: Job? = null

    val unlockState: StateFlow<VaultUnlockState> = vaultApi.observeUnlockState()

    val transfers: StateFlow<List<TransferState>> =
        vaultApi
            .observeTransfers()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000L),
                initialValue = emptyList(),
            )

    val syncStatus: StateFlow<VaultSyncStatus> =
        vaultApi
            .observeSyncStatus()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000L),
                initialValue = VaultSyncStatus.Idle,
            )

    // Null = still loading (issue #642): the UI shows a skeleton instead of flashing
    // "No files here yet" / "0 B of 0 B" while the first emission is in flight.
    val quotaSnapshot: StateFlow<VaultQuotaSnapshot?> =
        _currentFolderId
            .flatMapLatest { folderId -> vaultApi.observeFolderQuotaBreakdown(folderId) }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000L),
                initialValue = null,
            )

    // Debounced search (#642): _searchQuery still drives the text field instantly, but the
    // catalog pipeline only re-subscribes 200 ms after typing settles, instead of tearing
    // down the FTS query on every keystroke.
    private val debouncedSearchQuery: Flow<String> =
        _searchQuery.debounce(SEARCH_DEBOUNCE_MS).distinctUntilChanged()

    val items: StateFlow<List<VaultItem>?> =
        combine(
            _section,
            _currentFolderId,
            _sort,
            debouncedSearchQuery,
            _selectedCategory,
        ) { sec, folderId, sortOrder, query, category ->
            QueryParams(sec, folderId, sortOrder, query.trim(), category)
        }.flatMapLatest { params ->
            when {
                params.query.isNotEmpty() || params.category != null -> {
                    vaultApi.search(params.query, params.category).map { files ->
                        files.map { VaultItem.File(it) }
                    }
                }
                params.section == VaultWorkspaceSection.RECENT -> {
                    vaultApi.observeRecent(limit = 50).map { files ->
                        files.map { VaultItem.File(it) }
                    }
                }
                params.section == VaultWorkspaceSection.STARRED -> {
                    vaultApi.observeStarred()
                }
                params.section == VaultWorkspaceSection.OFFLINE -> {
                    vaultApi.search("", null).map { files ->
                        files.filter { it.isOfflineCached }.map { VaultItem.File(it) }
                    }
                }
                params.section == VaultWorkspaceSection.TRASH -> {
                    vaultApi.observeTrash()
                }
                else -> {
                    vaultApi.observeFolder(params.folderId, params.sort)
                }
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = null,
        )

    fun setSection(section: VaultWorkspaceSection) {
        _section.value = section
        clearSelection()
        if (section == VaultWorkspaceSection.HOME) {
            _currentFolderId.value = null
            _breadcrumbs.value = listOf(VaultBreadcrumb(null, "My Vault"))
        }
    }

    fun openFolder(folder: VaultFolder) {
        _section.value = VaultWorkspaceSection.HOME
        _searchQuery.value = ""
        _selectedCategory.value = null
        _currentFolderId.value = folder.folderId
        clearSelection()
        val existingIdx = _breadcrumbs.value.indexOfFirst { it.folderId == folder.folderId }
        _breadcrumbs.value =
            if (existingIdx >= 0) {
                _breadcrumbs.value.take(existingIdx + 1)
            } else {
                _breadcrumbs.value + VaultBreadcrumb(folder.folderId, folder.name)
            }
    }

    fun navigateToBreadcrumb(folderId: String?) {
        _section.value = VaultWorkspaceSection.HOME
        _currentFolderId.value = folderId
        clearSelection()
        val idx = _breadcrumbs.value.indexOfFirst { it.folderId == folderId }
        if (idx >= 0) {
            _breadcrumbs.value = _breadcrumbs.value.take(idx + 1)
        } else {
            _breadcrumbs.value = listOf(VaultBreadcrumb(null, "My Vault"))
        }
    }

    fun setSort(sort: VaultSort) {
        _sort.value = sort
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setCategory(category: MediaCategory?) {
        _selectedCategory.value = category
        // Category chips stay visible during selection; switching the pipeline to
        // files-only search would otherwise leave phantom ids targeted by bulk actions.
        clearSelection()
    }

    fun toggleGridMode() {
        _isGridMode.update { !it }
    }

    fun inspect(item: VaultItem?) {
        _inspectedItem.value = item
    }

    fun toggleSelection(item: VaultItem) {
        when (item) {
            is VaultItem.Folder -> {
                _selectedFolderIds.update { current ->
                    if (item.id in current) current - item.id else current + item.id
                }
            }
            is VaultItem.File -> {
                _selectedFileIds.update { current ->
                    if (item.id in current) current - item.id else current + item.id
                }
            }
        }
        val nowSelected =
            when (item) {
                is VaultItem.Folder -> item.id in _selectedFolderIds.value
                is VaultItem.File -> item.id in _selectedFileIds.value
            }
        if (nowSelected) {
            _selectionAnchorId.value = item.id
        }
    }

    /**
     * Shift-click range selection (desktop): selects the visible span between the
     * anchor (last plain-selected item) and [target], unioned with the current
     * selection. Falls back to a plain toggle when no anchor is visible.
     */
    fun selectRange(
        target: VaultItem,
        visibleItems: List<VaultItem>,
    ) {
        val anchorIndex = visibleItems.indexOfFirst { it.id == _selectionAnchorId.value }
        val targetIndex = visibleItems.indexOfFirst { it.id == target.id }
        if (anchorIndex < 0 || targetIndex < 0) {
            toggleSelection(target)
            return
        }
        val from = minOf(anchorIndex, targetIndex)
        val to = maxOf(anchorIndex, targetIndex)
        val range = visibleItems.subList(from, to + 1)
        _selectedFolderIds.update { current ->
            current + range.filterIsInstance<VaultItem.Folder>().map { it.id }
        }
        _selectedFileIds.update { current ->
            current + range.filterIsInstance<VaultItem.File>().map { it.id }
        }
    }

    /** Selects every currently visible item (keyboard Ctrl/Cmd+A, #642; selection-bar menu). */
    fun selectAllVisible(items: List<VaultItem>) {
        _selectedFolderIds.value = items.filterIsInstance<VaultItem.Folder>().map { it.id }.toSet()
        _selectedFileIds.value = items.filterIsInstance<VaultItem.File>().map { it.id }.toSet()
        _selectionAnchorId.value = items.firstOrNull()?.id
    }

    fun clearSelection() {
        _selectedFolderIds.value = emptySet()
        _selectedFileIds.value = emptySet()
        _selectionAnchorId.value = null
    }

    /**
     * Viewport-debounced thumbnail hydration: waits 120 ms after scroll settles,
     * caps each batch at 24 IDs, and cancels stale requests on fast flings.
     */
    fun onVisibleFileIdsSettled(visibleFileIds: List<String>) {
        thumbHydrationJob?.cancel()
        if (!VaultUiFeatureFlags.vaultThumbHydrationEnabled.value) return
        val batch = visibleFileIds.distinct().take(MAX_THUMB_HYDRATION_BATCH)
        if (batch.isEmpty()) return
        thumbHydrationJob =
            viewModelScope.launch {
                delay(THUMB_HYDRATION_DEBOUNCE_MS)
                vaultApi.hydrateThumbnails(batch)
            }
    }

    fun createFolder(
        name: String,
        colorHex: String? = null,
        parentId: String? = _currentFolderId.value,
    ) {
        if (name.isBlank()) return
        viewModelScope.launch {
            vaultApi
                .createFolder(parentId, name.trim(), colorHex)
                .onFailure { emitStatus(it.message ?: "Failed to create folder") }
        }
    }

    fun renameItem(
        id: String,
        isFolder: Boolean,
        newName: String,
    ) {
        if (newName.isBlank()) return
        viewModelScope.launch {
            vaultApi
                .renameItem(id, isFolder, newName.trim())
                .onFailure { emitStatus(it.message ?: "Rename failed") }
        }
    }

    /**
     * Folder list for an arbitrary parent (the Move picker), independent of the workspace's
     * own navigation folder. Emits again when the catalog changes, so folders created from
     * the picker appear without a manual refresh.
     */
    fun foldersIn(folderId: String?): Flow<List<VaultFolder>> =
        vaultApi.observeFolder(folderId, VaultSort.NAME_ASC).map { items ->
            items.filterIsInstance<VaultItem.Folder>().map { it.folder }
        }

    fun moveSelectionTo(targetFolderId: String?) {
        moveItemsTo(
            _selectedFolderIds.value.toList(),
            _selectedFileIds.value.toList(),
            targetFolderId,
        )
    }

    fun moveItemsTo(
        folderIds: List<String>,
        fileIds: List<String>,
        targetFolderId: String?,
    ) {
        if (folderIds.isEmpty() && fileIds.isEmpty()) return
        viewModelScope.launch {
            vaultApi
                .moveItems(folderIds, fileIds, targetFolderId)
                .onSuccess { clearSelection() }
                .onFailure { emitStatus(it.message ?: "Move failed") }
        }
    }

    fun setStarred(
        id: String,
        isFolder: Boolean,
        starred: Boolean,
    ) {
        viewModelScope.launch {
            vaultApi
                .setStarred(id, isFolder, starred)
                .onFailure { emitStatus(it.message ?: "Star update failed") }
        }
    }

    fun enqueueUploads(sources: List<VaultInputSource>) {
        if (sources.isEmpty()) return
        viewModelScope.launch {
            vaultApi
                .enqueueSourceUploads(sources, _currentFolderId.value)
                .onFailure { emitStatus(it.message ?: "Upload failed to start") }
        }
    }

    fun enqueueDownloads(fileIds: List<String>) {
        if (fileIds.isEmpty()) return
        viewModelScope.launch {
            vaultApi
                .enqueueDownloads(fileIds)
                .onFailure { emitStatus(it.message ?: "Download failed to start") }
        }
    }

    fun evictOfflineCopy(fileIds: List<String>) {
        if (fileIds.isEmpty()) return
        viewModelScope.launch {
            vaultApi
                .evictOfflineCopy(fileIds)
                .onSuccess { count ->
                    if (count > 0) emitStatus("Removed $count offline download(s)")
                }.onFailure { err ->
                    emitStatus(err.message ?: "Cannot remove offline copy right now")
                }
        }
    }

    /** Streams the decrypted file to a user-chosen destination (download outside Streamify). */
    fun exportFile(
        file: VaultFile,
        destination: String,
    ) {
        viewModelScope.launch {
            vaultApi
                .exportFile(file.fileId, destination)
                .onSuccess { emitStatus("Exported ${file.name}") }
                .onFailure { err ->
                    emitStatus(err.message ?: "Export failed")
                }
        }
    }

    fun moveToTrash(
        folderIds: List<String>,
        fileIds: List<String>,
    ) {
        if (folderIds.isEmpty() && fileIds.isEmpty()) return
        viewModelScope.launch {
            vaultApi
                .moveToTrash(folderIds, fileIds)
                .onSuccess {
                    clearSelection()
                    emitStatus("Moved to Trash")
                }.onFailure { err ->
                    emitStatus(err.message ?: "Failed to move to Trash")
                }
        }
    }

    fun restoreFromTrash(
        folderIds: List<String>,
        fileIds: List<String>,
    ) {
        if (folderIds.isEmpty() && fileIds.isEmpty()) return
        viewModelScope.launch {
            vaultApi
                .restoreFromTrash(folderIds, fileIds)
                .onSuccess { outcomes ->
                    clearSelection()
                    val rehomed = outcomes.filterIsInstance<RestoreOutcome.RehomedToRoot>()
                    val message =
                        when {
                            rehomed.size == 1 -> "Restored to Vault Home as ${rehomed.single().finalName}"
                            rehomed.isNotEmpty() -> "Restored ${outcomes.size} item(s) (${rehomed.size} rehomed to Vault Home)"
                            outcomes.size == 1 -> "Restored ${outcomes.single().finalName}"
                            else -> "Restored ${outcomes.size} item(s)"
                        }
                    emitStatus(message)
                }.onFailure { err ->
                    emitStatus(err.message ?: "Restore failed")
                }
        }
    }

    fun emptyTrash() {
        viewModelScope.launch {
            vaultApi
                .emptyTrash()
                .onSuccess {
                    clearSelection()
                    emitStatus("Trash emptied permanently")
                }.onFailure { err ->
                    emitStatus(err.message ?: "Failed to empty Trash")
                }
        }
    }

    fun pauseTransfer(transferId: String) {
        viewModelScope.launch { vaultApi.pauseTransfer(transferId) }
    }

    fun resumeTransfer(transferId: String) {
        viewModelScope.launch { vaultApi.resumeTransfer(transferId) }
    }

    fun cancelTransfer(transferId: String) {
        viewModelScope.launch { vaultApi.cancelTransfer(transferId) }
    }

    fun triggerSync() {
        viewModelScope.launch {
            vaultApi
                .triggerSync()
                .onFailure { emitStatus(it.message ?: "Sync failed") }
        }
    }

    fun lockVault() {
        viewModelScope.launch { vaultApi.lockVault() }
    }

    private data class QueryParams(
        val section: VaultWorkspaceSection,
        val folderId: String?,
        val sort: VaultSort,
        val query: String,
        val category: MediaCategory?,
    )

    companion object {
        private const val THUMB_HYDRATION_DEBOUNCE_MS = 120L
        private const val MAX_THUMB_HYDRATION_BATCH = 24
        private const val SEARCH_DEBOUNCE_MS = 200L
    }
}