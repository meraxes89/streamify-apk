package com.streamify.vault.data

import com.streamify.vault.api.InlinePreviewHandle
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.TransferState
import com.streamify.vault.api.VaultApi
import com.streamify.vault.api.VaultCapabilities
import com.streamify.vault.api.VaultError
import com.streamify.vault.api.VaultFile
import com.streamify.vault.api.VaultFolder
import com.streamify.vault.api.VaultItem
import com.streamify.vault.api.VaultQuotaBreakdown
import com.streamify.vault.api.VaultSort
import com.streamify.vault.api.VaultSyncStatus
import com.streamify.vault.api.VaultUnlockState
import com.streamify.vault.data.crypto.VaultKeyringEngine
import com.streamify.vault.data.local.VaultCatalogRepositoryImpl
import com.streamify.vault.data.remote.VaultMetadataPort
import com.streamify.vault.data.sync.VaultDeltaSyncEngine
import com.streamify.vault.data.transfer.ChainedTransferManager
import com.streamify.vault.data.transfer.ThumbnailAndPreviewManager
import com.streamify.vault.spi.PlatformVaultKeystore
import com.streamify.vault.spi.VaultAuthTokenPort
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * UI-agnostic production implementation of [VaultApi].
 * Coordinates keyring unlock state, SQLDelight reactive reads, Supabase RPC mutations,
 * delta sync, and resumable chunk/pack transfers without UI or player coupling.
 */
class DefaultVaultApi(
    private val vaultCapabilities: VaultCapabilities,
    private val authTokenPort: VaultAuthTokenPort,
    private val keystore: PlatformVaultKeystore,
    private val keyringEngine: VaultKeyringEngine,
    private val metadata: VaultMetadataPort,
    private val catalog: VaultCatalogRepositoryImpl,
    private val syncEngine: VaultDeltaSyncEngine,
    private val transferManager: ChainedTransferManager,
    private val previewManager: ThumbnailAndPreviewManager,
) : VaultApi {
    private val keyMutex = Mutex()
    private var umkInMemory: ByteArray? = null

    private val unlockStateFlow =
        MutableStateFlow(
            if (!vaultCapabilities.supported) {
                VaultUnlockState.UNSUPPORTED
            } else {
                VaultUnlockState.LOCKED
            },
        )

    override fun capabilities(): VaultCapabilities = vaultCapabilities

    override fun observeUnlockState(): Flow<VaultUnlockState> = unlockStateFlow.asStateFlow()

    /**
     * Checks local keystore cache or remote keyring initialization state and updates
     * [observeUnlockState] (e.g. after sign-in or app launch).
     */
    suspend fun refreshUnlockState(): VaultUnlockState {
        if (!vaultCapabilities.supported) {
            unlockStateFlow.value = VaultUnlockState.UNSUPPORTED
            return VaultUnlockState.UNSUPPORTED
        }
        val userId = authTokenPort.currentUserId()
        if (userId.isNullOrBlank()) {
            lockVault()
            return VaultUnlockState.LOCKED
        }

        keyMutex.withLock {
            if (umkInMemory != null) {
                unlockStateFlow.value = VaultUnlockState.UNLOCKED
                return VaultUnlockState.UNLOCKED
            }
            val cached = keystore.loadCachedUmk(userId)
            if (cached != null && cached.size == 32) {
                umkInMemory = cached
                unlockStateFlow.value = VaultUnlockState.UNLOCKED
                return VaultUnlockState.UNLOCKED
            }
        }

        val remoteKeys = metadata.fetchUserVaultKeys().getOrNull()
        val state = if (remoteKeys == null) VaultUnlockState.NOT_INITIALIZED else VaultUnlockState.LOCKED
        unlockStateFlow.value = state
        return state
    }

    override suspend fun setupVaultPassphrase(passphrase: String): Result<String> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        val userId =
            authTokenPort.currentUserId()
                ?: return Result.failure(VaultError.Unauthenticated())

        return try {
            val bundle = keyringEngine.createKeyring(userId, passphrase)
            metadata.upsertUserVaultKeys(bundle.record).getOrThrow()
            keystore.cacheUmk(userId, bundle.umk)
            setInMemoryUmk(bundle.umk)
            runCatching { syncEngine.syncNow() }
            Result.success(bundle.recoveryPhrase)
        } catch (err: VaultError) {
            Result.failure(err)
        } catch (t: Throwable) {
            Result.failure(VaultError.Network(t.message ?: "Failed to initialize vault keyring", t))
        }
    }

    override suspend fun unlockVault(passphrase: String): Result<Unit> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        val userId =
            authTokenPort.currentUserId()
                ?: return Result.failure(VaultError.Unauthenticated())

        return try {
            val remoteRecord = metadata.fetchUserVaultKeys().getOrThrow()
            if (remoteRecord == null) {
                unlockStateFlow.value = VaultUnlockState.NOT_INITIALIZED
                return Result.failure(VaultError.VaultLocked("Vault passphrase has not been set up yet"))
            }
            val umk = keyringEngine.unwrapUmkWithPassphrase(remoteRecord, passphrase)
            keystore.cacheUmk(userId, umk)
            setInMemoryUmk(umk)
            runCatching { syncEngine.syncNow() }
            Result.success(Unit)
        } catch (err: VaultError) {
            Result.failure(err)
        } catch (t: Throwable) {
            Result.failure(VaultError.CryptoTampered(t.message ?: "Unlock failed", t))
        }
    }

    override suspend fun unlockWithRecoveryKey(recoveryPhrase: String): Result<Unit> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        val userId =
            authTokenPort.currentUserId()
                ?: return Result.failure(VaultError.Unauthenticated())

        return try {
            val remoteRecord = metadata.fetchUserVaultKeys().getOrThrow()
            if (remoteRecord == null) {
                unlockStateFlow.value = VaultUnlockState.NOT_INITIALIZED
                return Result.failure(VaultError.VaultLocked("Vault has not been initialized"))
            }
            val umk = keyringEngine.unwrapUmkWithRecoveryKey(remoteRecord, recoveryPhrase)
            keystore.cacheUmk(userId, umk)
            setInMemoryUmk(umk)
            runCatching { syncEngine.syncNow() }
            Result.success(Unit)
        } catch (err: VaultError) {
            Result.failure(err)
        } catch (t: Throwable) {
            Result.failure(VaultError.CryptoTampered(t.message ?: "Recovery unlock failed", t))
        }
    }

    override suspend fun lockVault() {
        keyMutex.withLock {
            umkInMemory?.fill(0)
            umkInMemory = null
            if (vaultCapabilities.supported) {
                unlockStateFlow.value = VaultUnlockState.LOCKED
            }
        }
    }

    internal fun currentUmkSnapshot(): ByteArray? = umkInMemory?.copyOf()

    override fun observeFolder(
        folderId: String?,
        sort: VaultSort,
    ): Flow<List<VaultItem>> = catalog.observeFolder(folderId, sort)

    override fun observeRecent(limit: Int): Flow<List<VaultFile>> = catalog.observeRecent(limit)

    override fun observeStarred(): Flow<List<VaultItem>> = catalog.observeStarred()

    override fun observeTrash(): Flow<List<VaultItem>> = catalog.observeTrash()

    override fun search(
        query: String,
        category: MediaCategory?,
    ): Flow<List<VaultFile>> = catalog.search(query, category)

    override fun observeQuota(): Flow<VaultQuotaBreakdown> = catalog.observeQuota()

    override suspend fun createFolder(
        parentId: String?,
        name: String,
        colorHex: String?,
    ): Result<VaultFolder> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        return metadata.createFolder(parentId, name, colorHex).map { dto ->
            runCatching { syncEngine.syncNow() }
            dto.toDomain()
        }
    }

    override suspend fun renameItem(
        id: String,
        isFolder: Boolean,
        newName: String,
    ): Result<Unit> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        return metadata.renameItem(id, isFolder, newName).also {
            if (it.isSuccess) runCatching { syncEngine.syncNow() }
        }
    }

    override suspend fun moveItems(
        folderIds: List<String>,
        fileIds: List<String>,
        targetFolderId: String?,
    ): Result<Unit> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        return metadata.moveItems(folderIds, fileIds, targetFolderId).also {
            if (it.isSuccess) runCatching { syncEngine.syncNow() }
        }
    }

    override suspend fun setStarred(
        id: String,
        isFolder: Boolean,
        starred: Boolean,
    ): Result<Unit> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        return metadata.setStarred(id, isFolder, starred).also {
            if (it.isSuccess) runCatching { syncEngine.syncNow() }
        }
    }

    override suspend fun moveToTrash(
        folderIds: List<String>,
        fileIds: List<String>,
    ): Result<Unit> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        for (folderId in folderIds) {
            val res = metadata.trashFolderRecursive(folderId)
            if (res.isFailure) return res
        }
        if (fileIds.isNotEmpty()) {
            val res = metadata.trashFiles(fileIds)
            if (res.isFailure) return res
        }
        runCatching { syncEngine.syncNow() }
        return Result.success(Unit)
    }

    override suspend fun restoreFromTrash(
        folderIds: List<String>,
        fileIds: List<String>,
    ): Result<Unit> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        return metadata.restoreItems(folderIds, fileIds).also {
            if (it.isSuccess) runCatching { syncEngine.syncNow() }
        }
    }

    override suspend fun emptyTrash(): Result<Long> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        return metadata.emptyTrash().also {
            if (it.isSuccess) runCatching { syncEngine.syncNow() }
        }
    }

    override suspend fun enqueueUploads(
        localPaths: List<String>,
        targetFolderId: String?,
    ): Result<List<String>> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        val umk =
            currentUmkSnapshot()
                ?: return Result.failure(VaultError.VaultLocked())
        return try {
            transferManager.enqueueUploads(localPaths, targetFolderId, umk)
        } finally {
            umk.fill(0)
        }
    }

    override suspend fun enqueueDownloads(fileIds: List<String>): Result<List<String>> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        val umk =
            currentUmkSnapshot()
                ?: return Result.failure(VaultError.VaultLocked())
        umk.fill(0)
        return transferManager.enqueueDownloads(fileIds)
    }

    override suspend fun pauseTransfer(transferId: String) = transferManager.pauseTransfer(transferId)

    override suspend fun resumeTransfer(transferId: String) = transferManager.resumeTransfer(transferId)

    override suspend fun cancelTransfer(transferId: String) = transferManager.cancelTransfer(transferId)

    override fun observeTransfers(): Flow<List<TransferState>> = transferManager.observeTransfers()

    override suspend fun hydrateThumbnails(fileIds: List<String>): Result<Unit> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        val umk =
            currentUmkSnapshot()
                ?: return Result.failure(VaultError.VaultLocked())
        return try {
            previewManager.hydrateThumbnails(fileIds, umk)
        } finally {
            umk.fill(0)
        }
    }

    override suspend fun prepareInlinePreview(fileId: String): Result<InlinePreviewHandle> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        val umk =
            currentUmkSnapshot()
                ?: return Result.failure(VaultError.VaultLocked())
        return try {
            previewManager.prepareInlinePreview(fileId, umk)
        } finally {
            umk.fill(0)
        }
    }

    override suspend fun closePreview(fileId: String) = previewManager.closePreview(fileId)

    override fun observeSyncStatus(): Flow<VaultSyncStatus> = syncEngine.syncStatus

    override suspend fun triggerSync(): Result<Unit> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        return syncEngine.syncNow()
    }

    private suspend fun setInMemoryUmk(umk: ByteArray) {
        keyMutex.withLock {
            umkInMemory?.fill(0)
            umkInMemory = umk.copyOf()
            unlockStateFlow.value = VaultUnlockState.UNLOCKED
        }
    }
}