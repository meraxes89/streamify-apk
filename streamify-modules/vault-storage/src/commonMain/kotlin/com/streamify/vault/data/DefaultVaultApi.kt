package com.streamify.vault.data

import com.streamify.vault.api.InlinePreviewHandle
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.RestoreOutcome
import com.streamify.vault.api.TransferState
import com.streamify.vault.api.VaultApi
import com.streamify.vault.api.VaultAutoLockPolicy
import com.streamify.vault.api.VaultCapabilities
import com.streamify.vault.api.VaultError
import com.streamify.vault.api.VaultFile
import com.streamify.vault.api.VaultFolder
import com.streamify.vault.api.VaultInputSource
import com.streamify.vault.api.VaultItem
import com.streamify.vault.api.VaultItemState
import com.streamify.vault.api.VaultLockEvent
import com.streamify.vault.api.VaultLockReason
import com.streamify.vault.api.VaultQuotaBreakdown
import com.streamify.vault.api.VaultQuotaSnapshot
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
import com.streamify.vault.spi.VaultExportPort
import com.streamify.vault.spi.VaultLocalFileStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.TimeSource

/**
 * UI-agnostic production implementation of [VaultApi].
 * Coordinates keyring unlock state, monotonic background auto-lock timers, SQLDelight reactive reads,
 * Supabase RPC mutations, delta sync, zero-copy uploads, offline eviction, and ephemeral previews
 * without UI or player coupling.
 */
class DefaultVaultApi(
    private val vaultCapabilities: VaultCapabilities,
    private val authTokenPort: VaultAuthTokenPort,
    private val keystore: PlatformVaultKeystore,
    private val keyringEngine: VaultKeyringEngine,
    private val sessionKeyHolder: VaultSessionKeyHolder,
    private val metadata: VaultMetadataPort,
    private val catalog: VaultCatalogRepositoryImpl,
    private val syncEngine: VaultDeltaSyncEngine,
    private val transferManager: ChainedTransferManager,
    private val previewManager: ThumbnailAndPreviewManager,
    private val leaseRegistry: VaultLeaseRegistry = VaultLeaseRegistry(),
    private val fileStore: VaultLocalFileStore? = null,
    private val exportPort: VaultExportPort? = null,
    ioDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val monotonicNowMs: () -> Long = defaultMonotonicClock(),
    private val nowEpochMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : VaultApi {
    private val autoLockScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val _autoLockTimeout = MutableStateFlow(VaultAutoLockPolicy.FIVE_MINUTES)
    override val autoLockTimeout: StateFlow<VaultAutoLockPolicy> = _autoLockTimeout.asStateFlow()

    private val _lockEvents = MutableSharedFlow<VaultLockEvent>(extraBufferCapacity = 16)
    override val lockEvents: SharedFlow<VaultLockEvent> = _lockEvents.asSharedFlow()

    @Volatile
    private var backgroundedAtMonotonicMs: Long? = null

    @Volatile
    private var backgroundLockJob: Job? = null

    override fun capabilities(): VaultCapabilities = vaultCapabilities

    override fun observeUnlockState(): StateFlow<VaultUnlockState> = sessionKeyHolder.observeState()

    /**
     * Purges any orphaned plaintext previews left in `previews/` from a prior process kill
     * before the Vault unlocks.
     */
    suspend fun purgeOrphanedPreviewsOnColdStart() {
        previewManager.purgeAllPreviews()
    }

    /**
     * Checks local keystore cache or remote keyring initialization state and updates
     * [observeUnlockState] (e.g. after sign-in or app launch). Always purges orphaned temp
     * previews before exposing [VaultUnlockState.UNLOCKED].
     */
    override suspend fun refreshUnlockState(): VaultUnlockState {
        previewManager.purgeAllPreviews()
        if (!vaultCapabilities.supported) {
            return VaultUnlockState.UNSUPPORTED
        }
        val userId = authTokenPort.currentUserId()
        _autoLockTimeout.value = catalog.loadAutoLockPolicy(userId)
        if (userId.isNullOrBlank()) {
            lockWithReason(VaultLockReason.SIGNED_OUT)
            return VaultUnlockState.LOCKED
        }

        if (sessionKeyHolder.umkSnapshot()?.also { it.fill(0) } != null) {
            sessionKeyHolder.setState(VaultUnlockState.UNLOCKED)
            return VaultUnlockState.UNLOCKED
        }

        val cached = keystore.loadCachedUmk(userId)
        if (cached != null && cached.size == 32) {
            sessionKeyHolder.setUmk(cached)
            cached.fill(0)
            return VaultUnlockState.UNLOCKED
        }

        val remoteKeys = metadata.fetchUserVaultKeys().getOrNull()
        val state = if (remoteKeys == null) VaultUnlockState.NOT_INITIALIZED else VaultUnlockState.LOCKED
        sessionKeyHolder.setState(state)
        return state
    }

    override suspend fun setAutoLockPolicy(policy: VaultAutoLockPolicy) {
        _autoLockTimeout.value = policy
        val userId = authTokenPort.currentUserId()
        catalog.saveAutoLockPolicy(userId, policy)
    }

    override fun notifyAppBackgrounded() {
        if (!vaultCapabilities.supported) return
        val policy = _autoLockTimeout.value
        val nowMono = monotonicNowMs()
        backgroundedAtMonotonicMs = nowMono
        backgroundLockJob?.cancel()
        backgroundLockJob = null

        val timeoutMs = policy.backgroundTimeoutMs ?: return
        if (sessionKeyHolder.observeState().value != VaultUnlockState.UNLOCKED) return

        if (timeoutMs <= 0L) {
            sessionKeyHolder.lockImmediatelyBestEffort()
            autoLockScope.launch {
                lockWithReason(VaultLockReason.BACKGROUND_TIMEOUT)
            }
            return
        }

        backgroundLockJob =
            autoLockScope.launch {
                delay(timeoutMs)
                val bgStart = backgroundedAtMonotonicMs ?: return@launch
                if (monotonicNowMs() - bgStart >= timeoutMs &&
                    sessionKeyHolder.observeState().value == VaultUnlockState.UNLOCKED
                ) {
                    lockWithReason(VaultLockReason.BACKGROUND_TIMEOUT)
                }
            }
    }

    override fun notifyAppForegrounded() {
        backgroundLockJob?.cancel()
        backgroundLockJob = null
        val bgStart = backgroundedAtMonotonicMs
        backgroundedAtMonotonicMs = null

        if (!vaultCapabilities.supported || bgStart == null) return
        val timeoutMs = _autoLockTimeout.value.backgroundTimeoutMs ?: return
        val elapsedMs = (monotonicNowMs() - bgStart).coerceAtLeast(0L)
        if (elapsedMs >= timeoutMs && sessionKeyHolder.observeState().value == VaultUnlockState.UNLOCKED) {
            sessionKeyHolder.lockImmediatelyBestEffort()
            autoLockScope.launch {
                lockWithReason(VaultLockReason.BACKGROUND_TIMEOUT)
            }
        }
    }

    override suspend fun hasCachedDeviceCredential(): Boolean {
        if (!vaultCapabilities.supported) return false
        val userId = authTokenPort.currentUserId() ?: return false
        val cached = keystore.loadCachedUmk(userId) ?: return false
        val valid = cached.size == 32
        cached.fill(0)
        return valid
    }

    override suspend fun unlockWithDeviceCredential(): Result<Unit> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        val userId =
            authTokenPort.currentUserId()
                ?: return Result.failure(VaultError.Unauthenticated())
        previewManager.purgeAllPreviews()
        val cached =
            keystore.loadCachedUmk(userId)
                ?: return Result.failure(VaultError.VaultLocked("No cached device credential; passphrase required"))
        return try {
            if (cached.size != 32) {
                Result.failure(VaultError.VaultLocked("Cached credential corrupted; passphrase required"))
            } else {
                sessionKeyHolder.setUmk(cached)
                backgroundedAtMonotonicMs = null
                runCatching { syncEngine.syncNow() }
                Result.success(Unit)
            }
        } finally {
            cached.fill(0)
        }
    }

    override suspend fun setupVaultPassphrase(passphrase: String): Result<String> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        val userId =
            authTokenPort.currentUserId()
                ?: return Result.failure(VaultError.Unauthenticated())

        return try {
            previewManager.purgeAllPreviews()
            val bundle = keyringEngine.createKeyring(userId, passphrase)
            metadata.upsertUserVaultKeys(bundle.record).getOrThrow()
            keystore.cacheUmk(userId, bundle.umk)
            sessionKeyHolder.setUmk(bundle.umk)
            bundle.umk.fill(0)
            backgroundedAtMonotonicMs = null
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
            previewManager.purgeAllPreviews()
            val remoteRecord = metadata.fetchUserVaultKeys().getOrThrow()
            if (remoteRecord == null) {
                sessionKeyHolder.setState(VaultUnlockState.NOT_INITIALIZED)
                return Result.failure(VaultError.VaultLocked("Vault passphrase has not been set up yet"))
            }
            val umk = keyringEngine.unwrapUmkWithPassphrase(remoteRecord, passphrase)
            keystore.cacheUmk(userId, umk)
            sessionKeyHolder.setUmk(umk)
            umk.fill(0)
            backgroundedAtMonotonicMs = null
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
            previewManager.purgeAllPreviews()
            val remoteRecord = metadata.fetchUserVaultKeys().getOrThrow()
            if (remoteRecord == null) {
                sessionKeyHolder.setState(VaultUnlockState.NOT_INITIALIZED)
                return Result.failure(VaultError.VaultLocked("Vault has not been initialized"))
            }
            val umk = keyringEngine.unwrapUmkWithRecoveryKey(remoteRecord, recoveryPhrase)
            keystore.cacheUmk(userId, umk)
            sessionKeyHolder.setUmk(umk)
            umk.fill(0)
            backgroundedAtMonotonicMs = null
            runCatching { syncEngine.syncNow() }
            Result.success(Unit)
        } catch (err: VaultError) {
            Result.failure(err)
        } catch (t: Throwable) {
            Result.failure(VaultError.CryptoTampered(t.message ?: "Recovery unlock failed", t))
        }
    }

    override suspend fun lockVault() {
        lockWithReason(VaultLockReason.USER_INITIATED)
    }

    private suspend fun lockWithReason(reason: VaultLockReason) {
        backgroundLockJob?.cancel()
        backgroundLockJob = null
        backgroundedAtMonotonicMs = null
        sessionKeyHolder.clearUmk()
        previewManager.purgeAllPreviews()
        _lockEvents.tryEmit(VaultLockEvent(reason = reason, occurredAtEpochMs = nowEpochMs()))
    }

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

    override fun observeFolderQuotaBreakdown(folderId: String?): Flow<VaultQuotaSnapshot> = catalog.observeFolderQuotaBreakdown(folderId)

    override suspend fun getFileById(fileId: String): VaultFile? = catalog.getFileSnapshot(fileId)

    override suspend fun getFolderById(folderId: String): VaultFolder? = catalog.getFolderSnapshot(folderId)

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
    ): Result<List<RestoreOutcome>> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())

        val preFolders =
            folderIds.distinct().map { id ->
                val snap = catalog.getFolderSnapshot(id)
                val name = snap?.name ?: id
                PreRestoreTarget(
                    id = id,
                    isFolder = true,
                    originalParentId = snap?.parentId,
                    originalName = name,
                    originalPath = catalog.resolveBreadcrumbPath(snap?.parentId, name),
                )
            }
        val preFiles =
            fileIds.distinct().map { id ->
                val snap = catalog.getFileSnapshot(id)
                val name = snap?.name ?: id
                PreRestoreTarget(
                    id = id,
                    isFolder = false,
                    originalParentId = snap?.folderId,
                    originalName = name,
                    originalPath = catalog.resolveBreadcrumbPath(snap?.folderId, name),
                )
            }

        val remoteResult = metadata.restoreItems(folderIds, fileIds)
        if (remoteResult.isFailure) {
            return Result.failure(remoteResult.exceptionOrNull() ?: VaultError.GatewayUnavailable("Restore failed"))
        }

        runCatching { syncEngine.syncNow() }

        val outcomes = mutableListOf<RestoreOutcome>()
        for (target in preFolders) {
            val post = catalog.getFolderSnapshot(target.id)
            val postParent = post?.parentId
            val postName = post?.name ?: target.originalName
            val finalPath = catalog.resolveBreadcrumbPath(postParent, postName)
            val renamed = post != null && postName != target.originalName
            outcomes +=
                if (target.originalParentId != null && postParent == null) {
                    RestoreOutcome.RehomedToRoot(
                        itemId = target.id,
                        isFolder = true,
                        originalPath = target.originalPath,
                        finalPath = finalPath,
                        finalName = postName,
                        renamedOnConflict = renamed,
                    )
                } else {
                    RestoreOutcome.RestoredToOriginal(
                        itemId = target.id,
                        isFolder = true,
                        originalPath = target.originalPath,
                        finalPath = finalPath,
                        finalName = postName,
                        renamedOnConflict = renamed,
                    )
                }
        }
        for (target in preFiles) {
            val post = catalog.getFileSnapshot(target.id)
            val postParent = post?.folderId
            val postName = post?.name ?: target.originalName
            val finalPath = catalog.resolveBreadcrumbPath(postParent, postName)
            val renamed = post != null && postName != target.originalName
            outcomes +=
                if (target.originalParentId != null && postParent == null) {
                    RestoreOutcome.RehomedToRoot(
                        itemId = target.id,
                        isFolder = false,
                        originalPath = target.originalPath,
                        finalPath = finalPath,
                        finalName = postName,
                        renamedOnConflict = renamed,
                    )
                } else {
                    RestoreOutcome.RestoredToOriginal(
                        itemId = target.id,
                        isFolder = false,
                        originalPath = target.originalPath,
                        finalPath = finalPath,
                        finalName = postName,
                        renamedOnConflict = renamed,
                    )
                }
        }
        return Result.success(outcomes)
    }

    override suspend fun emptyTrash(): Result<Long> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        val trashedPaths = catalog.getTrashedLocalPathsSnapshot()
        return metadata.emptyTrash().also { res ->
            if (res.isSuccess) {
                val store = fileStore
                if (store != null && store.isSupported) {
                    for ((offlinePath, thumbPath) in trashedPaths) {
                        if (!offlinePath.isNullOrBlank()) {
                            runCatching { store.deleteIfExists(offlinePath) }
                            runCatching { store.deleteIfExists("$offlinePath.part") }
                        }
                        if (!thumbPath.isNullOrBlank()) {
                            runCatching { store.deleteIfExists(thumbPath) }
                        }
                    }
                }
                runCatching { syncEngine.syncNow() }
            }
        }
    }

    override suspend fun enqueueSourceUploads(
        sources: List<VaultInputSource>,
        targetFolderId: String?,
    ): Result<List<String>> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        if (sources.isEmpty()) return Result.success(emptyList())
        val umk =
            sessionKeyHolder.umkSnapshot()
                ?: return Result.failure(VaultError.VaultLocked())
        return try {
            enqueueUploadGroups(sources, targetFolderId, umk)
        } finally {
            umk.fill(0)
        }
    }

    /**
     * Folder-upload orchestration: sources carrying a relativePath are grouped by
     * directory; each directory chain is created (get-or-create) under the target
     * folder, names are de-duplicated per folder, and groups upload independently
     * so one bad folder or file cannot sink the rest. Flat sources (no
     * relativePath) keep the previous single-batch behavior.
     */
    private suspend fun enqueueUploadGroups(
        sources: List<VaultInputSource>,
        targetFolderId: String?,
        umk: ByteArray,
    ): Result<List<String>> {
        val allTransferIds = mutableListOf<String>()
        var firstError: VaultError? = null
        for ((relativeDir, group) in sources.groupBy { vaultRelativeDir(it) }) {
            try {
                val folderId = resolveUploadFolder(relativeDir, targetFolderId).getOrThrow()
                val deduped = dedupeVaultUploadNames(group, existingItemNames(folderId))
                allTransferIds += transferManager.enqueueSourceUploads(deduped, folderId, umk).getOrThrow()
            } catch (err: VaultError) {
                if (firstError == null) firstError = err
            } catch (t: Throwable) {
                if (firstError == null) firstError = VaultError.Network(t.message ?: "Upload failed", t)
            }
        }
        return if (allTransferIds.isNotEmpty()) {
            Result.success(allTransferIds)
        } else {
            Result.failure(firstError ?: VaultError.Network("Upload failed"))
        }
    }

    private suspend fun resolveUploadFolder(
        relativeDir: String,
        rootFolderId: String?,
    ): Result<String?> {
        var parentId = rootFolderId
        for (segment in relativeDir.split('/').filter { it.isNotBlank() }) {
            parentId = getOrCreateUploadFolder(parentId, segment).getOrThrow()
        }
        return Result.success(parentId)
    }

    private suspend fun getOrCreateUploadFolder(
        parentId: String?,
        name: String,
    ): Result<String> {
        val created = metadata.createFolder(parentId, name, null)
        if (created.isSuccess) {
            runCatching { syncEngine.syncNow() }
            return Result.success(created.getOrThrow().folderId)
        }
        val err = created.exceptionOrNull()
        if (err !is VaultError.NameConflict) {
            return Result.failure(err ?: VaultError.Network("Folder creation failed"))
        }
        val existing =
            metadata
                .fetchAllActiveAndTrashedFolders()
                .getOrThrow()
                .firstOrNull { dto ->
                    dto.parentId == parentId && dto.name == name && dto.state == VaultItemState.ACTIVE.name
                }
                ?: return Result.failure(err)
        return Result.success(existing.folderId)
    }

    /** Names already visible in [folderId] locally (best-effort: catalog may lag a sync). */
    private suspend fun existingItemNames(folderId: String?): Set<String> =
        catalog
            .observeFolder(folderId)
            .first()
            .map { it.name }
            .toSet()

    override suspend fun enqueueDownloads(fileIds: List<String>): Result<List<String>> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        val umk =
            sessionKeyHolder.umkSnapshot()
                ?: return Result.failure(VaultError.VaultLocked())
        umk.fill(0)
        return transferManager.enqueueDownloads(fileIds)
    }

    override suspend fun evictOfflineCopy(fileIds: List<String>): Result<Int> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        return transferManager.evictOfflineCopy(fileIds)
    }

    override suspend fun exportFile(
        fileId: String,
        destination: String,
    ): Result<Unit> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        val port = exportPort ?: return Result.failure(VaultError.UnsupportedPlatform())
        val file =
            catalog.getFileSnapshot(fileId)
                ?: return Result.failure(VaultError.Network("File not found: $fileId"))
        val umk =
            sessionKeyHolder.umkSnapshot()
                ?: return Result.failure(VaultError.VaultLocked())
        return try {
            val sourcePath =
                file.localOfflinePath
                    ?.takeIf { file.isOfflineCached && fileStore?.exists(it) == true }
                    ?: transferManager.downloadDecryptedNow(fileId, umk).getOrThrow()
            port.copyToDestination(sourcePath, destination).getOrThrow()
            Result.success(Unit)
        } catch (err: VaultError) {
            Result.failure(err)
        } catch (t: Throwable) {
            Result.failure(VaultError.Network(t.message ?: "Export failed", t))
        } finally {
            umk.fill(0)
        }
    }

    override suspend fun pauseTransfer(transferId: String) = transferManager.pauseTransfer(transferId)

    override suspend fun resumeTransfer(transferId: String) = transferManager.resumeTransfer(transferId)

    override suspend fun cancelTransfer(transferId: String) = transferManager.cancelTransfer(transferId)

    override fun observeTransfers(): Flow<List<TransferState>> = transferManager.observeTransfers()

    override suspend fun hydrateThumbnails(fileIds: List<String>): Result<Unit> {
        if (!vaultCapabilities.supported) return Result.failure(VaultError.UnsupportedPlatform())
        val umk =
            sessionKeyHolder.umkSnapshot()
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
            sessionKeyHolder.umkSnapshot()
                ?: return Result.failure(VaultError.VaultLocked())
        return try {
            previewManager.prepareInlinePreview(fileId, umk)
        } finally {
            umk.fill(0)
        }
    }

    override suspend fun closePreview(fileId: String) = previewManager.closePreview(fileId)

    override suspend fun acquirePlaybackLease(fileId: String) {
        leaseRegistry.acquirePlayback(fileId)
    }

    override suspend fun releasePlaybackLease(fileId: String) {
        leaseRegistry.releasePlayback(fileId)
    }

    override suspend fun localFileExists(path: String): Boolean = fileStore?.exists(path) ?: false

    override fun observeSyncStatus(): Flow<VaultSyncStatus> = syncEngine.syncStatus

    override suspend fun triggerSync(): Result<Unit> {
        if (!vaultCapabilities.supported) {
            val err = VaultError.UnsupportedPlatform()
            syncEngine.markFailed(err)
            return Result.failure(err)
        }
        return syncEngine.syncNow()
    }

    private data class PreRestoreTarget(
        val id: String,
        val isFolder: Boolean,
        val originalParentId: String?,
        val originalName: String,
        val originalPath: String,
    )

    companion object {
        private fun defaultMonotonicClock(): () -> Long {
            val origin = TimeSource.Monotonic.markNow()
            return { origin.elapsedNow().inWholeMilliseconds }
        }
    }
}

/** Directory portion of a source's relative path ("" for flat picks); "." / ".." segments dropped. */
internal fun vaultRelativeDir(source: VaultInputSource): String {
    val relative =
        source.relativePath
            ?.replace('\\', '/')
            ?.trim('/')
            ?.takeIf { it.isNotBlank() }
            ?: return ""
    val segments = relative.split('/').filter { it.isNotBlank() && it != "." && it != ".." }
    return segments.dropLast(1).joinToString("/")
}

/**
 * Renames sources whose display name collides with [existingNames] (or an earlier
 * source in the batch) to "name (n).ext". Without this, one duplicate inside a
 * packfile arena aborts the whole commit transaction on the server unique index.
 */
internal fun dedupeVaultUploadNames(
    sources: List<VaultInputSource>,
    existingNames: Set<String>,
): List<VaultInputSource> {
    val taken = existingNames.toMutableSet()
    return sources.map { source ->
        val name = source.displayName?.takeIf { it.isNotBlank() } ?: return@map source
        if (name !in taken) {
            taken += name
            source
        } else {
            var n = 1
            var candidate = renamedDuplicateUploadName(name, n)
            while (candidate in taken) {
                n++
                candidate = renamedDuplicateUploadName(name, n)
            }
            taken += candidate
            source.copy(displayName = candidate)
        }
    }
}

private fun renamedDuplicateUploadName(
    name: String,
    n: Int,
): String {
    val suffix = " ($n)"
    val dot = name.lastIndexOf('.')
    val extension = if (dot > 0) name.substring(dot) else ""
    val base = if (dot > 0) name.substring(0, dot) else name
    val maxBase = (255 - suffix.length - extension.length).coerceAtLeast(1)
    return base.take(maxBase) + suffix + extension
}