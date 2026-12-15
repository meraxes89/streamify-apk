package com.maxrave.simpmusic.di

import com.maxrave.simpmusic.ui.screen.vault.formatVaultSyncTime
import com.streamify.vault.api.VaultApi
import com.streamify.vault.api.VaultItem
import com.streamify.vault.api.VaultUnlockState
import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.model.VaultUiQuery
import com.streamify.vault.ui.model.VaultUiQuota
import com.streamify.vault.ui.model.VaultUiSection
import com.streamify.vault.ui.model.VaultUiTransfer
import com.streamify.vault.ui.model.toVaultSort
import com.streamify.vault.ui.model.toVaultUiItem
import com.streamify.vault.ui.model.toVaultUiQuota
import com.streamify.vault.ui.model.toVaultUiSyncLabel
import com.streamify.vault.ui.model.toVaultUiTransfer
import com.streamify.vault.ui.seam.VaultThumbnailProvider
import com.streamify.vault.ui.seam.VaultUiRepository
import com.streamify.vault.ui.seam.readVaultUiThumbBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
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
        val base =
            when (query.section) {
                VaultUiSection.FILES -> {
                    vaultApi.observeFolder(query.folderId, query.sort.toVaultSort())
                }
                VaultUiSection.RECENT -> {
                    vaultApi.observeRecent(RECENT_LIMIT)
                }
                VaultUiSection.STARRED -> {
                    vaultApi.observeStarred()
                }
                VaultUiSection.OFFLINE_READY -> {
                    vaultApi
                        .search("", null)
                        .map { files -> files.filter { it.isOfflineCached } }
                }
                VaultUiSection.TRASH -> {
                    vaultApi.observeTrash()
                }
            }
        return base
            .map { items ->
                var mapped = items.map { it.toVaultUiItem() }
                if (query.searchText.isNotBlank()) {
                    mapped = mapped.filter { it.name.contains(query.searchText, ignoreCase = true) }
                }
                if (query.category != null) {
                    mapped = mapped.filter { it.isFolder || it.category == query.category }
                }
                mapped.sortedByDescending { it.isFolder }
            }.flowOn(Dispatchers.Default)
    }

    override fun observeFolders(): Flow<List<VaultUiItem>> =
        vaultApi
            .observeFolder(null)
            .map { items ->
                items
                    .filter { it is VaultItem.Folder }
                    .map { it.toVaultUiItem() }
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

    override suspend fun importLocalFiles(
        paths: List<String>,
        targetFolderId: String?,
    ) {
        withContext(Dispatchers.Default) { vaultApi.enqueueUploads(paths, targetFolderId).getOrThrow() }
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
    override suspend fun thumbnailBytes(item: VaultUiItem): ByteArray? {
        // Decrypted thumbs must never render while the vault is locked
        // (auto-lock bypass found in review): the catalog is local-DB only,
        // so this gate is what actually keeps locked content off screen.
        if (vaultApi.observeUnlockState().value != VaultUnlockState.UNLOCKED) return null
        val localPath =
            item.localThumbPath
                ?: run {
                    withContext(Dispatchers.Default) { vaultApi.hydrateThumbnails(listOf(item.id)) }
                    vaultApi.getFileById(item.id)?.localThumbPath
                }
        return localPath?.let { path -> readVaultUiThumbBytes(path) }
    }
}