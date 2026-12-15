package com.maxrave.simpmusic.di

import com.maxrave.simpmusic.ui.screen.vault.formatVaultSyncTime
import com.streamify.vault.api.VaultApi
import com.streamify.vault.api.VaultFolder
import com.streamify.vault.api.VaultInputSource
import com.streamify.vault.api.VaultItem
import com.streamify.vault.api.VaultUnlockState
import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.model.VaultUiQuery
import com.streamify.vault.ui.model.VaultUiQuota
import com.streamify.vault.ui.model.VaultUiSection
import com.streamify.vault.ui.model.VaultUiSort
import com.streamify.vault.ui.model.VaultUiTransfer
import com.streamify.vault.ui.model.toVaultSort
import com.streamify.vault.ui.model.toVaultUiItem
import com.streamify.vault.ui.model.toVaultUiQuota
import com.streamify.vault.ui.model.toVaultUiSyncLabel
import com.streamify.vault.ui.model.toVaultUiTransfer
import com.streamify.vault.ui.seam.VaultThumbnailProvider
import com.streamify.vault.ui.seam.VaultUiRepository
import com.streamify.vault.ui.seam.readVaultUiThumbBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * RFC-008 phase 2.1: production [VaultUiRepository] over the engine `VaultApi`.
 * Text/category filtering is applied locally over the section flows (the engine
 * search flow covers file names; folders pass through with their section), and
 * folders sort first for grid sections. Bulk-op failures throw (the VM captures
 * them into `errorMessage`); only [exportFile] surfaces `Result` verbatim.
 */
class VaultUiRepositoryAdapter(
    private val vaultApi: VaultApi,
) : VaultUiRepository {
    override fun observeUnlockState(): Flow<VaultUnlockState> = vaultApi.observeUnlockState()

    override fun observeItems(query: VaultUiQuery): Flow<List<VaultUiItem>> {
        val searching = query.searchText.isNotBlank()
        val globalSearch = searching && query.section != VaultUiSection.TRASH
        val base: Flow<List<VaultItem>> =
            when {
                globalSearch -> {
                    // Engine FTS over file names (old-workspace parity): search
                    // is vault-wide, not slice-local; category rides the query.
                    vaultApi.search(query.searchText, query.category).map { files ->
                        val mapped = files.map { VaultItem.File(it) }
                        if (query.section == VaultUiSection.OFFLINE_READY) {
                            mapped.filter { it.file.isOfflineCached }
                        } else {
                            mapped
                        }
                    }
                }

                else -> {
                    when (query.section) {
                        VaultUiSection.FILES -> {
                            vaultApi.observeFolder(query.folderId, query.sort.toVaultSort())
                        }

                        VaultUiSection.RECENT -> {
                            vaultApi
                                .observeRecent(RECENT_LIMIT)
                                .map { files -> files.map { VaultItem.File(it) } }
                        }

                        VaultUiSection.STARRED -> {
                            vaultApi.observeStarred()
                        }

                        VaultUiSection.OFFLINE_READY -> {
                            vaultApi
                                .search("", null)
                                .map { files ->
                                    files
                                        .filter { it.isOfflineCached }
                                        .map { VaultItem.File(it) }
                                }
                        }

                        VaultUiSection.TRASH -> {
                            vaultApi.observeTrash()
                        }
                    }
                }
            }
        return base
            .map { items ->
                var mapped = items.map { it.toVaultUiItem() }
                if (searching && query.section == VaultUiSection.TRASH) {
                    mapped = mapped.filter { it.name.contains(query.searchText, ignoreCase = true) }
                }
                if (!globalSearch && query.category != null) {
                    mapped = mapped.filter { it.isFolder || it.category == query.category }
                }
                // User sort applies in FILES and over global search results;
                // engine sections (RECENT etc.) keep their intrinsic order.
                val sorted =
                    if (query.section == VaultUiSection.FILES || globalSearch) {
                        mapped.applyVaultUiSort(query.sort)
                    } else {
                        mapped
                    }
                sorted.sortedByDescending { it.isFolder }
            }.flowOn(Dispatchers.Default)
    }

    private fun List<VaultUiItem>.applyVaultUiSort(sort: VaultUiSort): List<VaultUiItem> =
        when (sort) {
            VaultUiSort.NAME_ASC -> sortedBy { it.name.lowercase() }
            VaultUiSort.NAME_DESC -> sortedByDescending { it.name.lowercase() }
            VaultUiSort.MODIFIED_DESC -> sortedByDescending { it.updatedAtEpochMs }
            VaultUiSort.SIZE_DESC -> sortedByDescending { it.sizeBytes }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeFolders(): Flow<List<VaultUiItem>> =
        vaultApi.observeFolder(null).flatMapLatest { rootItems ->
            val rootFolders = rootItems.filterIsInstance<VaultItem.Folder>().map { it.folder }
            if (rootFolders.isEmpty()) {
                flowOf(emptyList())
            } else {
                combine(rootFolders.map { folderTreeFlow(it) }) { lists -> lists.flatMap { it } }
            }
        }

    /** Pre-order DFS of a subtree (self, then descendants) for the move picker. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun folderTreeFlow(folder: VaultFolder): Flow<List<VaultUiItem>> =
        vaultApi.observeFolder(folder.folderId).flatMapLatest { children ->
            val childFolders = children.filterIsInstance<VaultItem.Folder>().map { it.folder }
            val self = flowOf(listOf(VaultItem.Folder(folder).toVaultUiItem()))
            if (childFolders.isEmpty()) {
                self
            } else {
                combine(listOf(self) + childFolders.map { folderTreeFlow(it) }) { parts ->
                    parts.flatMap { it }
                }
            }
        }

    override fun observeQuota(): Flow<VaultUiQuota?> =
        vaultApi
            .observeFolderQuotaBreakdown(null)
            .map { it.toVaultUiQuota() }

    override fun observeSyncLabel(): Flow<String?> =
        vaultApi
            .observeSyncStatus()
            .map { status ->
                status.toVaultUiSyncLabel { ms -> formatVaultSyncTime(ms) }
            }

    override fun observeTransfers(): Flow<List<VaultUiTransfer>> =
        vaultApi
            .observeTransfers()
            .map { transfers -> transfers.map { it.toVaultUiTransfer() } }

    override suspend fun setStarred(
        itemId: String,
        isFolder: Boolean,
        starred: Boolean,
    ) {
        withContext(Dispatchers.Default) { vaultApi.setStarred(itemId, isFolder, starred).getOrThrow() }
    }

    override suspend fun moveToTrash(
        folderIds: List<String>,
        fileIds: List<String>,
    ) {
        withContext(Dispatchers.Default) { vaultApi.moveToTrash(folderIds, fileIds).getOrThrow() }
    }

    override suspend fun restoreFromTrash(
        folderIds: List<String>,
        fileIds: List<String>,
    ) {
        withContext(Dispatchers.Default) { vaultApi.restoreFromTrash(folderIds, fileIds).getOrThrow() }
    }

    override suspend fun enqueueDownloads(fileIds: List<String>) {
        withContext(Dispatchers.Default) { vaultApi.enqueueDownloads(fileIds).getOrThrow() }
    }

    override suspend fun evictOfflineCopy(fileIds: List<String>) {
        withContext(Dispatchers.Default) { vaultApi.evictOfflineCopy(fileIds).getOrThrow() }
    }

    override suspend fun moveItems(
        folderIds: List<String>,
        fileIds: List<String>,
        targetFolderId: String?,
    ) {
        withContext(Dispatchers.Default) { vaultApi.moveItems(folderIds, fileIds, targetFolderId).getOrThrow() }
    }

    override suspend fun pauseTransfer(transferId: String) {
        withContext(Dispatchers.Default) { vaultApi.pauseTransfer(transferId) }
    }

    override suspend fun resumeTransfer(transferId: String) {
        withContext(Dispatchers.Default) { vaultApi.resumeTransfer(transferId) }
    }

    override suspend fun cancelTransfer(transferId: String) {
        withContext(Dispatchers.Default) { vaultApi.cancelTransfer(transferId) }
    }

    override suspend fun exportFile(
        fileId: String,
        destination: String,
    ): Result<Unit> = withContext(Dispatchers.Default) { vaultApi.exportFile(fileId, destination) }

    override suspend fun importSources(
        sources: List<VaultInputSource>,
        targetFolderId: String?,
    ) {
        withContext(Dispatchers.Default) { vaultApi.enqueueSourceUploads(sources, targetFolderId).getOrThrow() }
    }

    override suspend fun createFolder(
        name: String,
        parentId: String?,
    ) {
        withContext(Dispatchers.Default) { vaultApi.createFolder(parentId, name).getOrThrow() }
    }

    override suspend fun renameItem(
        itemId: String,
        isFolder: Boolean,
        newName: String,
    ) {
        withContext(Dispatchers.Default) { vaultApi.renameItem(itemId, isFolder, newName).getOrThrow() }
    }

    override suspend fun emptyTrash() {
        withContext(Dispatchers.Default) { vaultApi.emptyTrash().getOrThrow() }
    }

    private companion object {
        const val RECENT_LIMIT = 50
    }
}

/**
 * Decrypted-thumbnail provider (phase 2.6): serves the engine's local thumbnail
 * file bytes, hydrating first when the item has no local thumb yet.
 */
class VaultThumbnailProviderAdapter(
    private val vaultApi: VaultApi,
) : VaultThumbnailProvider {
    private val mutex = Mutex()
    private val inFlight = mutableMapOf<String, CompletableDeferred<ByteArray?>>()
    private val misses = mutableSetOf<String>()

    override suspend fun thumbnailBytes(item: VaultUiItem): ByteArray? {
        // Decrypted thumbs must never render while the vault is locked
        // (auto-lock bypass found in review): the catalog is local-DB only,
        // so this gate is what actually keeps locked content off screen.
        if (vaultApi.observeUnlockState().value != VaultUnlockState.UNLOCKED) return null
        val key = "${item.id}:v${item.updatedAtEpochMs}"
        if (mutex.withLock { key in misses }) return null
        val (owned, deferred) =
            mutex.withLock {
                val existing = inFlight[key]
                if (existing != null) {
                    false to existing
                } else {
                    val created = CompletableDeferred<ByteArray?>()
                    inFlight[key] = created
                    true to created
                }
            }
        if (!owned) return deferred.await()
        try {
            val result = loadThumbnail(item)
            if (result == null) {
                mutex.withLock { misses += key }
            }
            deferred.complete(result)
            return result
        } catch (e: CancellationException) {
            deferred.completeExceptionally(e)
            throw e
        } catch (e: Throwable) {
            deferred.completeExceptionally(e)
            throw e
        } finally {
            mutex.withLock {
                if (inFlight[key] === deferred) inFlight.remove(key)
            }
        }
    }

    private suspend fun loadThumbnail(item: VaultUiItem): ByteArray? {
        val localPath =
            item.localThumbPath
                ?: run {
                    withContext(Dispatchers.Default) { vaultApi.hydrateThumbnails(listOf(item.id)) }
                    vaultApi.getFileById(item.id)?.localThumbPath
                }
        return localPath?.let { path -> readVaultUiThumbBytes(path) }
    }
}