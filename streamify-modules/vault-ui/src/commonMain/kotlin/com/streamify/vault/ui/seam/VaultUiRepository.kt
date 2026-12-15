package com.streamify.vault.ui.seam

import com.streamify.vault.api.VaultInputSource
import com.streamify.vault.api.VaultUnlockState
import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.model.VaultUiQuery
import com.streamify.vault.ui.model.VaultUiQuota
import com.streamify.vault.ui.model.VaultUiTransfer
import kotlinx.coroutines.flow.Flow

/**
 * Backend seam for the vault-ui module. Phase 1 shipped the fake; phase 2
 * implements this over the engine's `VaultApi` in composeApp. All browse data
 * flows through a single [VaultUiQuery] so filtering/sorting stays in one place.
 */
interface VaultUiRepository {
    /** Lock lifecycle; the VM clears browse state and the host pops to the gate on LOCKED. */
    fun observeUnlockState(): Flow<VaultUnlockState>

    fun observeItems(query: VaultUiQuery): Flow<List<VaultUiItem>>

    /** Folders at the vault root (move-picker source; phase 2.3). */
    fun observeFolders(): Flow<List<VaultUiItem>>

    /** Null while loading (quota card renders its loading row). */
    fun observeQuota(): Flow<VaultUiQuota?>

    /** Human sync status line ("Synced 12:58" / failure), null when idle. */
    fun observeSyncLabel(): Flow<String?>

    fun observeTransfers(): Flow<List<VaultUiTransfer>>

    suspend fun setStarred(
        itemId: String,
        isFolder: Boolean,
        starred: Boolean,
    )

    suspend fun moveToTrash(
        folderIds: List<String>,
        fileIds: List<String>,
    )

    suspend fun restoreFromTrash(
        folderIds: List<String>,
        fileIds: List<String>,
    )

    suspend fun enqueueDownloads(fileIds: List<String>)

    suspend fun evictOfflineCopy(fileIds: List<String>)

    suspend fun moveItems(
        folderIds: List<String>,
        fileIds: List<String>,
        targetFolderId: String?,
    )

    suspend fun pauseTransfer(transferId: String)

    suspend fun resumeTransfer(transferId: String)

    suspend fun cancelTransfer(transferId: String)

    /**
     * Decrypts [fileId] to a user-chosen [destination] (SAF `content://` or plain
     * path, interpreted by the engine's export port). See `VaultApi.exportFile`.
     */
    suspend fun exportFile(
        fileId: String,
        destination: String,
    ): Result<Unit>

    /**
     * Imports picker/drag-and-drop sources into [targetFolderId]. Sources carry
     * relative paths for folder picks/drops (engine recreates the structure);
     * this replaced the paths-only import that flattened dropped directories
     * into a single unreadable "file".
     */
    suspend fun importSources(
        sources: List<VaultInputSource>,
        targetFolderId: String?,
    )

    suspend fun createFolder(
        name: String,
        parentId: String?,
    )

    suspend fun renameItem(
        itemId: String,
        isFolder: Boolean,
        newName: String,
    )

    suspend fun emptyTrash()
}

/**
 * Thumbnail seam (phase 2.6: Coil fetcher serving decrypted bytes with a versioned
 * cache key, viewport-throttled). Returns null for "no thumbnail".
 */
interface VaultThumbnailProvider {
    suspend fun thumbnailBytes(item: VaultUiItem): ByteArray?
}