package com.streamify.vault.api

import kotlinx.coroutines.flow.Flow

/**
 * UI-agnostic public facade for Streamify Vault V3.
 * Consumed by `composeApp` via Koin DI; hides all encryption, chunking,
 * packfile packing, and delta-sync internals.
 */
interface VaultApi {
    fun capabilities(): VaultCapabilities

    // 1. Keyring Lifecycle
    fun observeUnlockState(): Flow<VaultUnlockState>

    suspend fun setupVaultPassphrase(passphrase: String): Result<String> // Returns 24-word recovery phrase

    suspend fun unlockVault(passphrase: String): Result<Unit>

    suspend fun unlockWithRecoveryKey(recoveryPhrase: String): Result<Unit>

    suspend fun lockVault()

    // 2. Reactive Local Catalog & Drive Views (SQLDelight + FTS5)
    fun observeFolder(
        folderId: String?,
        sort: VaultSort = VaultSort.NAME_ASC,
    ): Flow<List<VaultItem>>

    fun observeRecent(limit: Int = 50): Flow<List<VaultFile>>

    fun observeStarred(): Flow<List<VaultItem>>

    fun observeTrash(): Flow<List<VaultItem>>

    fun search(
        query: String,
        category: MediaCategory? = null,
    ): Flow<List<VaultFile>>

    fun observeQuota(): Flow<VaultQuotaBreakdown>

    // 3. Folder & File Mutations
    suspend fun createFolder(
        parentId: String?,
        name: String,
        colorHex: String? = null,
    ): Result<VaultFolder>

    suspend fun renameItem(
        id: String,
        isFolder: Boolean,
        newName: String,
    ): Result<Unit>

    suspend fun moveItems(
        folderIds: List<String>,
        fileIds: List<String>,
        targetFolderId: String?,
    ): Result<Unit>

    suspend fun setStarred(
        id: String,
        isFolder: Boolean,
        starred: Boolean,
    ): Result<Unit>

    suspend fun moveToTrash(
        folderIds: List<String>,
        fileIds: List<String>,
    ): Result<Unit>

    suspend fun restoreFromTrash(
        folderIds: List<String>,
        fileIds: List<String>,
    ): Result<Unit>

    suspend fun emptyTrash(): Result<Long>

    // 4. Resumable Transfers (64 MiB Chunks + <4 MiB Packfile Arena) & Previews
    suspend fun enqueueUploads(
        localPaths: List<String>,
        targetFolderId: String?,
    ): Result<List<String>>

    suspend fun enqueueDownloads(fileIds: List<String>): Result<List<String>>

    suspend fun pauseTransfer(transferId: String)

    suspend fun resumeTransfer(transferId: String)

    suspend fun cancelTransfer(transferId: String)

    fun observeTransfers(): Flow<List<TransferState>>

    suspend fun hydrateThumbnails(fileIds: List<String>): Result<Unit>

    suspend fun prepareInlinePreview(fileId: String): Result<InlinePreviewHandle>

    suspend fun closePreview(fileId: String)

    // 5. Delta Sync
    fun observeSyncStatus(): Flow<VaultSyncStatus>

    suspend fun triggerSync(): Result<Unit>
}