package com.streamify.vault.api

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.firstOrNull

/**
 * UI-agnostic public facade for Streamify Vault V3.
 * Consumed by `composeApp` via Koin DI; hides all encryption, chunking,
 * packfile packing, and delta-sync internals.
 */
interface VaultApi {
    fun capabilities(): VaultCapabilities

    // 1. Keyring & Auto-Lock Lifecycle
    val autoLockTimeout: StateFlow<VaultAutoLockPolicy>

    val lockEvents: SharedFlow<VaultLockEvent>

    fun observeUnlockState(): StateFlow<VaultUnlockState>

    /**
     * Re-derives unlock state from local storage and updates [observeUnlockState]
     * (e.g. after sign-in). Default: re-emit the current observed value; `DefaultVaultApi`
     * overrides with the real keystore/cache check. On the port so UI code never needs to
     * downcast to the implementation (#642).
     */
    suspend fun refreshUnlockState(): VaultUnlockState = observeUnlockState().firstOrNull() ?: VaultUnlockState.LOCKED

    suspend fun setAutoLockPolicy(policy: VaultAutoLockPolicy)

    fun notifyAppBackgrounded()

    fun notifyAppForegrounded()

    suspend fun hasCachedDeviceCredential(): Boolean

    suspend fun unlockWithDeviceCredential(): Result<Unit>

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

    fun observeFolderQuotaBreakdown(folderId: String? = null): Flow<VaultQuotaSnapshot>

    /**
     * Point lookup by id for playback/thumbnail/deep-link resolution. Default
     * falls back to a blank recent search (bounded — fakes only); `DefaultVaultApi`
     * overrides with a catalog snapshot read. Added for the PR #651 review fixes
     * (recent-100 search misses silently failed older files).
     */
    suspend fun getFileById(fileId: String): VaultFile? =
        search("", null)
            .firstOrNull()
            ?.firstOrNull { it.fileId == fileId }

    /** Point lookup by id (deep-link folder resolution). Default null for fakes. */
    suspend fun getFolderById(folderId: String): VaultFolder? = null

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
    ): Result<List<RestoreOutcome>>

    suspend fun emptyTrash(): Result<Long>

    // 4. Resumable Transfers (64 MiB Chunks + <4 MiB Packfile Arena), Eviction & Previews
    suspend fun enqueueSourceUploads(
        sources: List<VaultInputSource>,
        targetFolderId: String?,
    ): Result<List<String>>

    suspend fun enqueueUploads(
        localPaths: List<String>,
        targetFolderId: String?,
    ): Result<List<String>> =
        enqueueSourceUploads(
            sources = localPaths.map { path -> VaultInputSource(platformHandle = path) },
            targetFolderId = targetFolderId,
        )

    suspend fun enqueueDownloads(fileIds: List<String>): Result<List<String>>

    suspend fun evictOfflineCopy(fileIds: List<String>): Result<Int>

    /**
     * Decrypts [fileId] (downloading it first when not offline-cached) and
     * streams the plaintext to a user-chosen [destination] — a SAF `content://`
     * URI on Android, a plain path on Desktop. This is the "download outside
     * Streamify" path; offline caching alone stays inside the private vault dir.
     * Default: unsupported (fakes and platforms without an export port).
     */
    suspend fun exportFile(
        fileId: String,
        destination: String,
    ): Result<Unit> = Result.failure(VaultError.UnsupportedPlatform())

    suspend fun pauseTransfer(transferId: String)

    suspend fun resumeTransfer(transferId: String)

    suspend fun cancelTransfer(transferId: String)

    fun observeTransfers(): Flow<List<TransferState>>

    suspend fun hydrateThumbnails(fileIds: List<String>): Result<Unit>

    suspend fun prepareInlinePreview(fileId: String): Result<InlinePreviewHandle>

    suspend fun closePreview(fileId: String)

    suspend fun acquirePlaybackLease(fileId: String)

    suspend fun releasePlaybackLease(fileId: String)

    /**
     * True when a decrypted local vault file still exists at [path] (guards stale
     * `local_offline_path` flags before playback/export). Default false for
     * fakes and unsupported platforms.
     */
    suspend fun localFileExists(path: String): Boolean = false

    // 5. Delta Sync
    fun observeSyncStatus(): Flow<VaultSyncStatus>

    suspend fun triggerSync(): Result<Unit>
}