package com.streamify.vault.data.transfer

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import com.streamify.vault.api.TransferDirection
import com.streamify.vault.api.TransferState
import com.streamify.vault.api.TransferStatus
import com.streamify.vault.api.VaultError
import com.streamify.vault.api.VaultInputSource
import com.streamify.vault.data.VaultLeaseRegistry
import com.streamify.vault.data.VaultSessionKeyHolder
import com.streamify.vault.data.crypto.Blake3
import com.streamify.vault.data.crypto.Blake3TreeFolder
import com.streamify.vault.data.crypto.FramedSubchunkCipher
import com.streamify.vault.data.crypto.VaultCryptoConstants
import com.streamify.vault.data.crypto.VaultKeyringEngine
import com.streamify.vault.data.remote.RemoteOrphanAssetDto
import com.streamify.vault.data.remote.VaultMetadataPort
import com.streamify.vault.data.sync.VaultDeltaSyncEngine
import com.streamify.vault.db.Local_transfers
import com.streamify.vault.db.VaultDatabase
import com.streamify.vault.spi.ChunkUploadResult
import com.streamify.vault.spi.CryptoEnginePort
import com.streamify.vault.spi.LocalFileStoreRandomAccessSource
import com.streamify.vault.spi.PlatformRandomAccessSource
import com.streamify.vault.spi.PlatformThumbnailGenerator
import com.streamify.vault.spi.StorageGatewayPort
import com.streamify.vault.spi.VaultAuthTokenPort
import com.streamify.vault.spi.VaultCdnDownloadPort
import com.streamify.vault.spi.VaultLocalFileStore
import com.streamify.vault.spi.VaultTransferScheduler
import com.streamify.vault.spi.useStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.yield
import kotlin.time.Clock

/**
 * Coordinates resumable background uploads (64 MiB chunk streaming + `< 4 MiB` Packfile Arena)
 * and parallel windowed CDN downloads (<= 8 signed chunks per request, <= 3 concurrent fetches),
 * persisting transfer state in SQLDelight (`local_transfers`) across pauses/restarts.
 */
class ChainedTransferManager(
    private val database: VaultDatabase?,
    private val authTokenPort: VaultAuthTokenPort,
    private val crypto: CryptoEnginePort,
    private val keyringEngine: VaultKeyringEngine,
    private val cipher: FramedSubchunkCipher,
    private val chunkSlicer: ChunkSlicer,
    private val packfileArenaBuilder: PackfileArenaBuilder,
    private val thumbnailGenerator: PlatformThumbnailGenerator,
    private val metadata: VaultMetadataPort,
    private val gateway: StorageGatewayPort,
    private val cdnDownloader: VaultCdnDownloadPort,
    private val fileStore: VaultLocalFileStore,
    private val syncEngine: VaultDeltaSyncEngine,
    private val sessionKeyHolder: VaultSessionKeyHolder,
    private val scheduler: VaultTransferScheduler? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val sourceResolver: PlatformRandomAccessSource = LocalFileStoreRandomAccessSource(fileStore),
    private val leaseRegistry: VaultLeaseRegistry = VaultLeaseRegistry(),
) {
    private val controlMutex = Mutex()
    private val drainMutex = Mutex()
    private val pausedOrCancelled = mutableMapOf<String, TransferStatus>()
    private val activeWork = mutableSetOf<String>()
    private val internalScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    data class DrainResult(
        val needsRelay: Boolean,
        val hadTransientFailure: Boolean,
    )

    fun observeTransfers(): Flow<List<TransferState>> {
        val db = database ?: return flowOf(emptyList())
        val userId = authTokenPort.currentUserId() ?: return flowOf(emptyList())
        return db.vaultDatabaseQueries
            .observeTransfersForUser(userId)
            .asFlow()
            .mapToList(ioDispatcher)
            .map { rows -> rows.map { it.toDomain() } }
    }

    suspend fun enqueueUploads(
        localPaths: List<String>,
        targetFolderId: String?,
        umk: ByteArray,
    ): Result<List<String>> =
        enqueueSourceUploads(
            sources = localPaths.map { path -> VaultInputSource(platformHandle = path) },
            targetFolderId = targetFolderId,
            umk = umk,
        )

    suspend fun enqueueSourceUploads(
        sources: List<VaultInputSource>,
        targetFolderId: String?,
        umk: ByteArray,
    ): Result<List<String>> {
        val db = database ?: return Result.failure(VaultError.UnsupportedPlatform())
        if (!fileStore.isSupported || !crypto.isSupported || !sourceResolver.isSupported) {
            return Result.failure(VaultError.UnsupportedPlatform())
        }
        val userId = authTokenPort.currentUserId() ?: return Result.failure(VaultError.Unauthenticated())
        authTokenPort.currentAccessToken() ?: return Result.failure(VaultError.Unauthenticated())
        if (sources.isEmpty()) return Result.success(emptyList())

        val queries = db.vaultDatabaseQueries
        val now = nowMs()

        data class PreparedUpload(
            val transferId: String,
            val fileId: String,
            val name: String,
            val handle: String,
            val mimeType: String,
            val size: Long,
            val totalChunks: Int,
            val wrappedDekB64: String,
            val isPackfileEligible: Boolean,
        )

        val prepared = mutableListOf<PreparedUpload>()
        for (source in sources) {
            val resolved =
                sourceResolver.resolveAndPrepare(source).getOrElse { err ->
                    prepared.forEach { sourceResolver.cleanupIfSpooled(it.handle) }
                    return Result.failure(err)
                }
            val handle = resolved.platformHandle
            val size = resolved.sizeBytes
            val name = resolved.displayName
            val classified = VaultMediaClassifier.classify(name, resolved.mimeType)
            val transferId = VaultUuid.randomUuidV4(crypto)
            val fileId = VaultUuid.randomUuidV4(crypto)
            val isSmall = size < VaultCryptoConstants.SMALL_FILE_PACK_THRESHOLD_BYTES
            val totalChunks = if (isSmall) 1 else chunkSlicer.computeChunkCount(size)
            val (dek, wrappedDekB64) = keyringEngine.generateAndWrapDek(umk, fileId)
            dek.fill(0)

            prepared +=
                PreparedUpload(
                    transferId = transferId,
                    fileId = fileId,
                    name = name,
                    handle = handle,
                    mimeType = classified.mimeType,
                    size = size,
                    totalChunks = totalChunks,
                    wrappedDekB64 = wrappedDekB64,
                    isPackfileEligible = isSmall,
                )
        }

        // Single atomic SQLite transaction (< 40 ms even for 100+ files)
        db.transaction {
            for (item in prepared) {
                queries.upsertTransferV31(
                    transfer_id = item.transferId,
                    user_id = userId,
                    file_id = item.fileId,
                    file_name = item.name,
                    local_path = item.handle,
                    mime_type = item.mimeType,
                    target_folder_id = targetFolderId,
                    direction = TransferDirection.UPLOAD.name,
                    status = TransferStatus.QUEUED.name,
                    bytes_transferred = 0L,
                    total_bytes = item.size,
                    completed_chunks = 0L,
                    total_chunks = item.totalChunks.toLong(),
                    error_message = null,
                    created_at_ms = now,
                    updated_at_ms = now,
                    wrapped_dek_b64 = item.wrappedDekB64,
                    is_packfile_eligible = if (item.isPackfileEligible) 1L else 0L,
                    upload_stage = "QUEUED",
                    retry_count = 0L,
                    first_error_stage = null,
                    first_error_msg = null,
                )
            }
        }

        val allTransferIds = prepared.map { it.transferId }
        if (scheduler != null) {
            scheduler.scheduleDrain(replace = false)
        } else {
            // Desktop/JVM fallback: drain small Packfiles synchronously so callers/tests observe
            // immediate catalog availability, and run remaining large files on supervised scope.
            if (prepared.any { it.isPackfileEligible }) {
                val packError = drainQueuedPackfilesOnly(db, userId, umk)
                if (packError != null) {
                    return Result.failure(packError)
                }
            }
            if (prepared.any { !it.isPackfileEligible }) {
                internalScope.launch {
                    drainUploadQueue()
                }
            }
        }

        return Result.success(allTransferIds)
    }

    /**
     * Single-dispatcher drain loop for Android [AndroidChunkWorker] and Desktop JVM.
     * Drains `< 4 MiB` Packfiles first, then large `>= 4 MiB` files with bounded `K = 2`
     * chunk concurrency and a `7.5`-minute soft wall-clock budget for clean self-relay.
     */
    suspend fun drainUploadQueue(
        isStopped: () -> Boolean = { false },
        elapsedMs: () -> Long = { 0L },
        softBudgetMs: Long = SOFT_TIME_BUDGET_MS,
    ): DrainResult =
        drainMutex.withLock {
            val db = database ?: return DrainResult(needsRelay = false, hadTransientFailure = false)
            if (!fileStore.isSupported || !crypto.isSupported) {
                return DrainResult(needsRelay = false, hadTransientFailure = false)
            }
            val userId = authTokenPort.currentUserId() ?: return DrainResult(needsRelay = false, hadTransientFailure = false)
            val umk =
                sessionKeyHolder.umkSnapshot()
                    ?: return DrainResult(needsRelay = false, hadTransientFailure = false)

            val queries = db.vaultDatabaseQueries
            var needsRelay = false
            var hadTransientFailure = false
            val streamSemaphore = Semaphore(MAX_UPLOAD_STREAM_CONCURRENCY)

            try {
                while (!isStopped() && elapsedMs() < softBudgetMs) {
                    val smallErr = drainQueuedPackfilesOnly(db, userId, umk)
                    if (smallErr != null) {
                        hadTransientFailure = !isTerminalUploadError(smallErr)
                        break
                    }

                    val nextLarge = queries.pollNextLargeUpload(userId).executeAsOneOrNull() ?: break
                    val outcome =
                        executeLargeUploadV31(
                            db = db,
                            row = nextLarge,
                            umk = umk,
                            streamSemaphore = streamSemaphore,
                            shouldYield = { isStopped() || elapsedMs() >= softBudgetMs },
                        )
                    if (outcome.budgetExceeded) {
                        needsRelay = true
                        break
                    }
                    if (outcome.transientError != null) {
                        hadTransientFailure = true
                        break
                    }
                }

                if (!needsRelay && !hadTransientFailure && elapsedMs() >= softBudgetMs) {
                    if (queries.hasPendingUploads(userId).executeAsOne() > 0L) {
                        needsRelay = true
                    }
                }
            } finally {
                umk.fill(0)
            }

            return DrainResult(needsRelay = needsRelay, hadTransientFailure = hadTransientFailure)
        }

    private suspend fun drainQueuedPackfilesOnly(
        db: VaultDatabase,
        userId: String,
        umk: ByteArray,
    ): Throwable? {
        val queries = db.vaultDatabaseQueries
        val rows = queries.pollQueuedSmallUploads(userId).executeAsList()
        if (rows.isEmpty()) return null

        val token = authTokenPort.currentAccessToken() ?: return VaultError.Unauthenticated()
        val dirs = fileStore.directories()
        val smallInputs = mutableListOf<Pair<Local_transfers, PendingSmallFileInput>>()

        for (row in rows) {
            val handle = row.local_path ?: continue
            val classified = VaultMediaClassifier.classify(row.file_name, row.mime_type)
            val thumb = thumbnailGenerator.generateThumbnailBytes(handle, classified.mimeType)
            smallInputs +=
                row to
                PendingSmallFileInput(
                    fileId = row.file_id,
                    folderId = row.target_folder_id,
                    name = row.file_name,
                    sizeBytes = row.total_bytes,
                    mimeType = classified.mimeType,
                    mediaCategory = classified.category,
                    localPath = handle,
                    thumbnailWebpBytes = thumb,
                    preWrappedDekB64 = row.wrapped_dek_b64.takeIf { it.isNotBlank() },
                )
        }
        if (smallInputs.isEmpty()) return null

        val transferMap = smallInputs.associate { (row, input) -> input.fileId to (row to input) }
        try {
            val batches = packfileArenaBuilder.buildBatches(umk, smallInputs.map { it.second })
            for (batch in batches) {
                val attempt = VaultUuid.randomUuidV4(crypto).take(8)
                val packResult = gateway.uploadPack(token, attempt, batch.manifest, batch.packCipherBytes)
                if (packResult.isFailure) {
                    val err = packResult.exceptionOrNull() ?: VaultError.GatewayUnavailable("Packfile upload failed")
                    val errMsg = err.message ?: "Packfile upload failed"
                    val terminal = isTerminalUploadError(err)
                    for (item in batch.manifest) {
                        val row = item.fileId?.let { transferMap[it]?.first } ?: continue
                        queries.recordTransferError(
                            status = if (terminal) TransferStatus.FAILED.name else TransferStatus.QUEUED.name,
                            upload_stage = if (terminal) "ABORTED" else "GATEWAY",
                            error_message = errMsg,
                            first_error_stage = "GATEWAY",
                            first_error_msg = errMsg,
                            updated_at_ms = nowMs(),
                            transfer_id = row.transfer_id,
                        )
                    }
                    return err
                }
                for (item in batch.manifest) {
                    val fid = item.fileId ?: continue
                    val (row, input) = transferMap[fid] ?: continue
                    input.thumbnailWebpBytes?.let { rawThumb ->
                        runCatching {
                            val localThumb = fileStore.joinPath(dirs.thumbsDir, "$fid.thumb")
                            fileStore.writeBytes(localThumb, rawThumb)
                        }
                    }
                    queries.updateTransferStage("COMPLETED", TransferStatus.COMPLETED.name, nowMs(), row.transfer_id)
                    queries.updateTransferProgress(
                        TransferStatus.COMPLETED.name,
                        input.sizeBytes,
                        1L,
                        null,
                        nowMs(),
                        row.transfer_id,
                    )
                }
            }
            runCatching { syncEngine.syncNow() }
            return null
        } finally {
            smallInputs.forEach { (_, input) -> sourceResolver.cleanupIfSpooled(input.localPath) }
        }
    }

    suspend fun enqueueDownloads(fileIds: List<String>): Result<List<String>> {
        val db = database ?: return Result.failure(VaultError.UnsupportedPlatform())
        if (!fileStore.isSupported || !crypto.isSupported) return Result.failure(VaultError.UnsupportedPlatform())
        val userId = authTokenPort.currentUserId() ?: return Result.failure(VaultError.Unauthenticated())
        if (fileIds.isEmpty()) return Result.success(emptyList())

        val queries = db.vaultDatabaseQueries
        val transferIds = mutableListOf<String>()
        val now = nowMs()

        for (fileId in fileIds.distinct()) {
            val row = queries.getFileById(fileId).executeAsOneOrNull() ?: continue
            val transferId = VaultUuid.randomUuidV4(crypto)
            val alreadyLocal =
                row.is_offline_cached != 0L &&
                    !row.local_offline_path.isNullOrBlank() &&
                    fileStore.exists(row.local_offline_path)

            val initialStatus = if (alreadyLocal) TransferStatus.COMPLETED else TransferStatus.QUEUED
            val initialBytes = if (alreadyLocal) row.size_bytes else 0L
            val initialChunks = if (alreadyLocal) row.chunk_count else 0L

            queries.upsertTransfer(
                transfer_id = transferId,
                user_id = userId,
                file_id = fileId,
                file_name = row.name,
                local_path = row.local_offline_path,
                mime_type = row.mime_type,
                target_folder_id = row.folder_id,
                direction = TransferDirection.DOWNLOAD.name,
                status = initialStatus.name,
                bytes_transferred = initialBytes,
                total_bytes = row.size_bytes,
                completed_chunks = initialChunks,
                total_chunks = row.chunk_count.coerceAtLeast(1L),
                error_message = null,
                created_at_ms = now,
                updated_at_ms = now,
            )
            transferIds += transferId
            if (!alreadyLocal) {
                dispatchTransfer(transferId)
            }
        }
        return Result.success(transferIds)
    }

    /**
     * Deletes [local_offline_path] on the current device ONLY, leaving cloud metadata,
     * ciphertext, Trash state, and other devices completely untouched.
     * Refuses atomically if any requested file is held by an active preview or player lease.
     */
    suspend fun evictOfflineCopy(fileIds: List<String>): Result<Int> {
        val db = database ?: return Result.failure(VaultError.UnsupportedPlatform())
        if (!fileStore.isSupported) return Result.failure(VaultError.UnsupportedPlatform())
        authTokenPort.currentUserId() ?: return Result.failure(VaultError.Unauthenticated())
        val distinctIds = fileIds.distinct()
        if (distinctIds.isEmpty()) return Result.success(0)

        for (fileId in distinctIds) {
            if (leaseRegistry.isInUse(fileId)) {
                return Result.failure(
                    VaultError.ResourceInUse("Cannot evict offline copy while file $fileId is open"),
                )
            }
        }

        val queries = db.vaultDatabaseQueries
        var evictedCount = 0
        for (fileId in distinctIds) {
            val row = queries.getFileById(fileId).executeAsOneOrNull() ?: continue
            val localPath = row.local_offline_path
            if (!localPath.isNullOrBlank()) {
                fileStore.deleteIfExists(localPath)
                fileStore.deleteIfExists("$localPath.part")
            }
            if (row.is_offline_cached != 0L || !localPath.isNullOrBlank()) {
                queries.clearLocalOfflineCopy(fileId)
                evictedCount++
            }
        }
        return Result.success(evictedCount)
    }

    suspend fun pauseTransfer(transferId: String) {
        controlMutex.withLock {
            pausedOrCancelled[transferId] = TransferStatus.PAUSED
        }
        scheduler?.cancelScheduledTransfer(transferId)
        val db = database ?: return
        val existing = db.vaultDatabaseQueries.getTransferById(transferId).executeAsOneOrNull() ?: return
        db.vaultDatabaseQueries.updateTransferProgress(
            TransferStatus.PAUSED.name,
            existing.bytes_transferred,
            existing.completed_chunks,
            null,
            nowMs(),
            transferId,
        )
    }

    suspend fun resumeTransfer(transferId: String) {
        controlMutex.withLock {
            pausedOrCancelled.remove(transferId)
        }
        val db = database ?: return
        val existing = db.vaultDatabaseQueries.getTransferById(transferId).executeAsOneOrNull() ?: return
        if (existing.status == TransferStatus.COMPLETED.name || existing.status == TransferStatus.CANCELLED.name) {
            return
        }
        db.vaultDatabaseQueries.updateTransferProgress(
            TransferStatus.QUEUED.name,
            existing.bytes_transferred,
            existing.completed_chunks,
            null,
            nowMs(),
            transferId,
        )
        if (existing.direction == TransferDirection.UPLOAD.name && scheduler != null) {
            scheduler.scheduleDrain(replace = false)
        } else {
            dispatchTransfer(transferId)
        }
    }

    suspend fun cancelTransfer(transferId: String) {
        controlMutex.withLock {
            pausedOrCancelled[transferId] = TransferStatus.CANCELLED
        }
        scheduler?.cancelScheduledTransfer(transferId)
        val db = database ?: return
        val queries = db.vaultDatabaseQueries
        val existing = queries.getTransferById(transferId).executeAsOneOrNull() ?: return
        queries.updateTransferStage("ABORTED", TransferStatus.CANCELLED.name, nowMs(), transferId)
        queries.updateTransferProgress(
            TransferStatus.CANCELLED.name,
            existing.bytes_transferred,
            existing.completed_chunks,
            null,
            nowMs(),
            transferId,
        )
        if (existing.direction == TransferDirection.UPLOAD.name) {
            val uploadedAssets =
                queries
                    .getAllUploadChunksOrdered(existing.file_id)
                    .executeAsList()
                    .filter { it.release_pk > 0L && it.remote_asset_id.isNotBlank() }
                    .map { RemoteOrphanAssetDto(releasePk = it.release_pk, remoteAssetId = it.remote_asset_id) }
            runCatching { metadata.abortVaultUpload(existing.file_id, uploadedAssets) }
            queries.deleteLocalUploadChunksForFile(existing.file_id)
            if (!existing.local_path.isNullOrBlank()) {
                sourceResolver.cleanupIfSpooled(existing.local_path)
            }
        }
    }

    /**
     * Executes a single transfer end-to-end (invoked either by [AndroidChunkWorker] or desktop coroutine).
     */
    suspend fun executeTransfer(transferId: String): Result<Unit> {
        val db = database ?: return Result.failure(VaultError.UnsupportedPlatform())
        val queries = db.vaultDatabaseQueries
        val row = queries.getTransferById(transferId).executeAsOneOrNull() ?: return Result.success(Unit)

        val shouldRun =
            controlMutex.withLock {
                if (activeWork.contains(transferId)) {
                    false
                } else {
                    activeWork.add(transferId)
                    true
                }
            }
        if (!shouldRun) return Result.success(Unit)

        var umkToZero: ByteArray? = null
        return try {
            val umk =
                sessionKeyHolder.umkSnapshot()
                    ?: return Result.failure<Unit>(VaultError.VaultLocked()).also {
                        queries.updateTransferProgress(
                            TransferStatus.PAUSED.name,
                            row.bytes_transferred,
                            row.completed_chunks,
                            "Vault locked",
                            nowMs(),
                            transferId,
                        )
                    }
            umkToZero = umk

            when (row.direction) {
                TransferDirection.UPLOAD.name -> executeLargeUpload(db, row, umk)
                TransferDirection.DOWNLOAD.name -> executeDownload(db, row, umk)
                else -> Result.success(Unit)
            }
        } finally {
            umkToZero?.fill(0)
            controlMutex.withLock {
                activeWork.remove(transferId)
            }
        }
    }

    private fun dispatchTransfer(transferId: String) {
        if (scheduler != null) {
            scheduler.scheduleTransfer(transferId)
        } else {
            internalScope.launch {
                executeTransfer(transferId)
            }
        }
    }

    private suspend fun checkInterrupted(transferId: String): TransferStatus? = controlMutex.withLock { pausedOrCancelled[transferId] }

    private data class LargeUploadOutcome(
        val completed: Boolean = false,
        val budgetExceeded: Boolean = false,
        val transientError: Throwable? = null,
    )

    private suspend fun executeLargeUpload(
        db: VaultDatabase,
        row: Local_transfers,
        umk: ByteArray,
    ): Result<Unit> {
        val outcome =
            executeLargeUploadV31(
                db = db,
                row = row,
                umk = umk,
                streamSemaphore = Semaphore(MAX_UPLOAD_STREAM_CONCURRENCY),
                shouldYield = { false },
            )
        return when {
            outcome.transientError != null -> Result.failure(outcome.transientError)
            else -> Result.success(Unit)
        }
    }

    private suspend fun executeLargeUploadV31(
        db: VaultDatabase,
        row: Local_transfers,
        umk: ByteArray,
        streamSemaphore: Semaphore,
        shouldYield: () -> Boolean,
    ): LargeUploadOutcome {
        val queries = db.vaultDatabaseQueries
        val localPath = row.local_path
        if (localPath.isNullOrBlank()) {
            val err = VaultError.InvalidArgument("Missing local upload path")
            abortTerminalUpload(queries, row, "RESERVE", err)
            return LargeUploadOutcome(completed = true)
        }
        val token = authTokenPort.currentAccessToken()
        if (token.isNullOrBlank()) {
            val err = VaultError.Unauthenticated()
            recordRetryableError(queries, row, "RESERVE", err)
            return LargeUploadOutcome(transientError = err)
        }
        val dirs = fileStore.directories()

        queries.updateTransferStage("RESERVING", TransferStatus.RUNNING.name, nowMs(), row.transfer_id)
        queries.updateTransferProgress(
            TransferStatus.RUNNING.name,
            row.bytes_transferred,
            row.completed_chunks,
            null,
            nowMs(),
            row.transfer_id,
        )

        val classified = VaultMediaClassifier.classify(row.file_name, row.mime_type)
        val totalChunks = chunkSlicer.computeChunkCount(row.total_bytes)

        // Reuse wrapped DEK persisted at enqueue; fallback to generating once if migrating a legacy row
        val (dek, wrappedDek) =
            if (row.wrapped_dek_b64.isNotBlank()) {
                keyringEngine.unwrapDek(umk, row.wrapped_dek_b64, row.file_id) to row.wrapped_dek_b64
            } else {
                keyringEngine.generateAndWrapDek(umk, row.file_id)
            }

        try {
            val reservation =
                metadata
                    .reserveVaultUpload(
                        folderId = row.target_folder_id,
                        name = row.file_name,
                        sizeBytes = row.total_bytes,
                        mimeType = classified.mimeType,
                        mediaCategory = classified.category,
                        chunkSize = VaultCryptoConstants.CHUNK_SIZE_BYTES,
                        chunkCount = totalChunks,
                        frameSize = VaultCryptoConstants.SUBFRAME_PLAIN_BYTES,
                        wrappedDekB64 = wrappedDek,
                        blake3Hex = "",
                        fileId = row.file_id,
                    ).getOrElse { err ->
                        if (isTerminalUploadError(err)) {
                            abortTerminalUpload(queries, row, "RESERVE", err)
                            return LargeUploadOutcome(completed = true)
                        }
                        recordRetryableError(queries, row, "RESERVE", err)
                        return LargeUploadOutcome(transientError = err)
                    }

            if (reservation.status == "ALREADY_ACTIVE") {
                queries.updateTransferStage("COMPLETED", TransferStatus.COMPLETED.name, nowMs(), row.transfer_id)
                queries.updateTransferProgress(
                    TransferStatus.COMPLETED.name,
                    row.total_bytes,
                    totalChunks.toLong(),
                    null,
                    nowMs(),
                    row.transfer_id,
                )
                return LargeUploadOutcome(completed = true)
            }

            queries.updateTransferStage("UPLOADING", TransferStatus.RUNNING.name, nowMs(), row.transfer_id)

            val completedSet = queries.getCompletedUploadChunkIndices(row.file_id).executeAsList().toHashSet()
            // Legacy fallback if chunks were completed before local_upload_chunks existed
            if (completedSet.isEmpty() && row.completed_chunks > 0L) {
                for (i in 0 until row.completed_chunks.toInt().coerceAtMost(totalChunks)) {
                    completedSet.add(i)
                }
            }
            val pendingIndices = (0 until totalChunks).filterNot { it in completedSet }
            val progressMutex = Mutex()
            var bytesDone =
                queries
                    .getAllUploadChunksOrdered(row.file_id)
                    .executeAsList()
                    .sumOf { it.size_bytes }
                    .coerceAtLeast(completedSet.size.toLong() * VaultCryptoConstants.CHUNK_SIZE_BYTES.toLong())
                    .coerceAtMost(row.total_bytes)
            var chunksDoneCount = completedSet.size

            var interruptedStatus: TransferStatus? = null
            coroutineScope {
                val activeJobs = mutableListOf<kotlinx.coroutines.Deferred<Unit>>()
                for (chunkIdx in pendingIndices) {
                    val interrupted = checkInterrupted(row.transfer_id)
                    if (interrupted != null) {
                        interruptedStatus = interrupted
                        break
                    }
                    if (shouldYield()) {
                        break
                    }

                    streamSemaphore.acquire()
                    activeJobs +=
                        async(ioDispatcher) {
                            try {
                                val digest =
                                    chunkSlicer.computeChunkPlainAndSubtreeCv(
                                        localPath = localPath,
                                        chunkIndex = chunkIdx,
                                        totalFileSize = row.total_bytes,
                                        totalFileChunks = totalChunks,
                                    )
                                val attempt = VaultUuid.randomUuidV4(crypto).take(8)
                                val freshToken = authTokenPort.currentAccessToken() ?: token

                                val uploadRes =
                                    uploadChunkStreamingWithRetry(
                                        accessToken = freshToken,
                                        fileId = reservation.fileId,
                                        version = reservation.version,
                                        chunkIndex = chunkIdx,
                                        plainSize = digest.plainSize,
                                        storedSize = digest.storedSize,
                                        blake3Hex = digest.plainBlake3Hex,
                                        attempt = attempt,
                                        localPath = localPath,
                                        totalFileSize = row.total_bytes,
                                        totalFileChunks = totalChunks,
                                        dek = dek,
                                    )
                                val receipt = uploadRes.getOrThrow()

                                progressMutex.withLock {
                                    queries.upsertLocalUploadChunk(
                                        file_id = row.file_id,
                                        chunk_idx = chunkIdx.toLong(),
                                        size_bytes = digest.plainSize.toLong(),
                                        subtree_cv = digest.subtreeCv,
                                        release_pk = receipt.releasePk,
                                        remote_asset_id = receipt.remoteAssetId,
                                        uploaded_at_ms = nowMs(),
                                    )
                                    chunksDoneCount += 1
                                    bytesDone = minOf(row.total_bytes, bytesDone + digest.plainSize.toLong())
                                    queries.updateTransferProgress(
                                        TransferStatus.RUNNING.name,
                                        bytesDone,
                                        chunksDoneCount.toLong(),
                                        null,
                                        nowMs(),
                                        row.transfer_id,
                                    )
                                }
                            } finally {
                                streamSemaphore.release()
                            }
                        }
                }
                activeJobs.awaitAll()
            }

            if (interruptedStatus == TransferStatus.PAUSED) {
                queries.updateTransferProgress(
                    TransferStatus.PAUSED.name,
                    bytesDone,
                    chunksDoneCount.toLong(),
                    null,
                    nowMs(),
                    row.transfer_id,
                )
                return LargeUploadOutcome(completed = false)
            }
            if (interruptedStatus == TransferStatus.CANCELLED) {
                cancelTransfer(row.transfer_id)
                return LargeUploadOutcome(completed = true)
            }

            val allChunksOrdered = queries.getAllUploadChunksOrdered(row.file_id).executeAsList()
            if (allChunksOrdered.size < totalChunks) {
                return LargeUploadOutcome(completed = false, budgetExceeded = shouldYield())
            }

            queries.updateTransferStage("COMMITTING", TransferStatus.RUNNING.name, nowMs(), row.transfer_id)

            // Fold 32-byte BLAKE3 subtree CVs in < 1 ms (zero extra 5 GB disk read!)
            val finalBlake3Hex =
                Blake3TreeFolder.fold64MiBSubtreesToRootHex(
                    allChunksOrdered.map { it.subtree_cv },
                )

            // Generate & upload encrypted thumbnail if supported for image/video
            val thumbBytes = thumbnailGenerator.generateThumbnailBytes(localPath, classified.mimeType)
            if (thumbBytes != null && thumbBytes.isNotEmpty()) {
                val thumbBatches =
                    packfileArenaBuilder.buildBatches(
                        umk = umk,
                        smallFiles = emptyList(),
                        standaloneThumbs =
                            listOf(
                                PendingStandaloneThumbInput(
                                    fileId = reservation.fileId,
                                    dek = dek,
                                    thumbnailWebpBytes = thumbBytes,
                                ),
                            ),
                    )
                for (batch in thumbBatches) {
                    val attempt = VaultUuid.randomUuidV4(crypto).take(8)
                    val freshToken = authTokenPort.currentAccessToken() ?: token
                    gateway.uploadPack(freshToken, attempt, batch.manifest, batch.packCipherBytes).getOrThrow()
                }
                runCatching {
                    val localThumb = fileStore.joinPath(dirs.thumbsDir, "${reservation.fileId}.thumb")
                    fileStore.writeBytes(localThumb, thumbBytes)
                }
            }

            metadata.commitVaultFile(fileId = reservation.fileId, blake3Hex = finalBlake3Hex).getOrThrow()
            queries.updateTransferStage("COMPLETED", TransferStatus.COMPLETED.name, nowMs(), row.transfer_id)
            queries.updateTransferProgress(
                TransferStatus.COMPLETED.name,
                row.total_bytes,
                totalChunks.toLong(),
                null,
                nowMs(),
                row.transfer_id,
            )
            queries.deleteLocalUploadChunksForFile(row.file_id)
            sourceResolver.cleanupIfSpooled(localPath)
            runCatching { syncEngine.syncNow() }
            return LargeUploadOutcome(completed = true)
        } catch (err: Throwable) {
            if (isTerminalUploadError(err)) {
                abortTerminalUpload(queries, row, "CHUNK_OR_COMMIT", err)
                return LargeUploadOutcome(completed = true)
            }
            recordRetryableError(queries, row, "GATEWAY", err)
            return LargeUploadOutcome(transientError = err)
        } finally {
            dek.fill(0)
        }
    }

    private suspend fun uploadChunkStreamingWithRetry(
        accessToken: String,
        fileId: String,
        version: Int,
        chunkIndex: Int,
        plainSize: Int,
        storedSize: Long,
        blake3Hex: String,
        attempt: String,
        localPath: String,
        totalFileSize: Long,
        totalFileChunks: Int,
        dek: ByteArray,
    ): Result<ChunkUploadResult> {
        var lastErr: Throwable? = null
        repeat(2) { pass ->
            val result =
                gateway.uploadChunkStreaming(
                    accessToken = accessToken,
                    fileId = fileId,
                    version = version,
                    chunkIndex = chunkIndex,
                    plainSize = plainSize,
                    contentLength = storedSize,
                    blake3Hex = blake3Hex,
                    attemptUlid = attempt,
                    streamWriter = { channel ->
                        chunkSlicer.streamEncryptedChunkToChannel(
                            localPath = localPath,
                            fileId = fileId,
                            version = version,
                            chunkIndex = chunkIndex,
                            totalFileSize = totalFileSize,
                            totalFileChunks = totalFileChunks,
                            dek = dek,
                            channel = channel,
                        )
                    },
                )
            if (result.isSuccess) return result
            lastErr = result.exceptionOrNull()
            if (lastErr != null && isTerminalUploadError(lastErr!!)) {
                return Result.failure(lastErr!!)
            }
            if (pass == 0) delay(RETRY_BACKOFF_MS)
        }
        return Result.failure(lastErr ?: VaultError.GatewayUnavailable("Chunk upload failed"))
    }

    private fun isTerminalUploadError(err: Throwable): Boolean =
        when (err) {
            is VaultError.QuotaExceeded,
            is VaultError.InvalidArgument,
            is VaultError.Unauthorized,
            is VaultError.VaultLocked,
            -> {
                true
            }
            else -> {
                val msg = err.message.orEmpty()
                msg.contains("VAULT_UPLOAD_ABORTED", ignoreCase = true) ||
                    msg.contains("VAULT_INVARIANT_VIOLATION", ignoreCase = true) ||
                    msg.contains("QUOTA_EXCEEDED", ignoreCase = true)
            }
        }

    private suspend fun abortTerminalUpload(
        queries: com.streamify.vault.db.VaultDatabaseQueries,
        row: Local_transfers,
        stage: String,
        err: Throwable,
    ) {
        val msg = err.message ?: "Terminal upload failure"
        queries.recordTransferError(
            status = TransferStatus.FAILED.name,
            upload_stage = "ABORTED",
            error_message = msg,
            first_error_stage = stage,
            first_error_msg = msg,
            updated_at_ms = nowMs(),
            transfer_id = row.transfer_id,
        )
        val uploadedAssets =
            queries
                .getAllUploadChunksOrdered(row.file_id)
                .executeAsList()
                .filter { it.release_pk > 0L && it.remote_asset_id.isNotBlank() }
                .map { RemoteOrphanAssetDto(releasePk = it.release_pk, remoteAssetId = it.remote_asset_id) }
        runCatching { metadata.abortVaultUpload(row.file_id, uploadedAssets) }
        queries.deleteLocalUploadChunksForFile(row.file_id)
        if (!row.local_path.isNullOrBlank()) {
            sourceResolver.cleanupIfSpooled(row.local_path)
        }
    }

    private fun recordRetryableError(
        queries: com.streamify.vault.db.VaultDatabaseQueries,
        row: Local_transfers,
        stage: String,
        err: Throwable,
    ) {
        val msg = err.message ?: "Transient upload error"
        queries.recordTransferError(
            status = TransferStatus.QUEUED.name,
            upload_stage = stage,
            error_message = msg,
            first_error_stage = stage,
            first_error_msg = msg,
            updated_at_ms = nowMs(),
            transfer_id = row.transfer_id,
        )
    }

    /** Pause/cancel signal escaping [downloadDecryptedToLocal] to its transfer-row owner. */
    private class DownloadInterrupted(
        val status: TransferStatus,
        val bytesTransferred: Long,
        val completedChunks: Long,
    ) : Exception("Download interrupted: ${status.name}")

    /**
     * Synchronous decrypt-download of [fileId] to its offline path, for callers
     * that need the plaintext now (export) rather than a tracked transfer.
     * Registers the offline copy exactly like a completed download transfer.
     */
    suspend fun downloadDecryptedNow(
        fileId: String,
        umk: ByteArray,
    ): Result<String> {
        val db = database ?: return Result.failure(VaultError.UnsupportedPlatform())
        val finalPath =
            offlineFinalPath(db, fileId)
                ?: return Result.failure(VaultError.Network("File missing from local catalog: $fileId"))
        return downloadDecryptedToLocal(db, fileId, finalPath, umk, markOffline = true)
    }

    private fun offlineFinalPath(
        db: VaultDatabase,
        fileId: String,
    ): String? {
        val row = db.vaultDatabaseQueries.getFileById(fileId).executeAsOneOrNull() ?: return null
        val dirs = fileStore.directories()
        return fileStore.joinPath(dirs.offlineDir, "${row.file_id}_${safeFileName(row.name)}")
    }

    /**
     * Shared chunk-window decrypt loop behind [executeDownload] and
     * [downloadDecryptedNow]: sign <=8 chunks, pull <=3 in parallel, decrypt
     * streaming into `<finalPath>.part`, whole-file BLAKE3 gate, atomic move.
     * [DownloadInterrupted] (pause/cancel) propagates after `.part` cleanup so
     * the transfer-row owner can persist progress; other failures return
     * [Result.failure] with `.part` deleted.
     */
    private suspend fun downloadDecryptedToLocal(
        db: VaultDatabase,
        fileId: String,
        finalPath: String,
        umk: ByteArray,
        markOffline: Boolean,
        onProgress: suspend (bytesTransferred: Long, completedChunks: Long) -> Unit = { _, _ -> },
        interruptCheck: suspend () -> TransferStatus = { TransferStatus.RUNNING },
    ): Result<String> {
        val queries = db.vaultDatabaseQueries
        val fileRow =
            queries.getFileById(fileId).executeAsOneOrNull()
                ?: return Result.failure(VaultError.Network("File missing from local catalog"))
        val token =
            authTokenPort.currentAccessToken()
                ?: return Result.failure(VaultError.Unauthenticated("User signed out"))
        val dirs = fileStore.directories()

        val totalChunks = fileRow.chunk_count.toInt().coerceAtLeast(1)
        val version = fileRow.version.toInt()
        val partPath = "$finalPath.part"
        val dek = keyringEngine.unwrapDek(umk, fileRow.wrapped_dek_b64, fileRow.file_id)
        val fileHasher = Blake3.newHasher()

        try {
            var remainingFilePlain = fileRow.size_bytes
            var bytesTransferred = 0L

            fileStore.openSink(partPath).useStream { plainSink ->
                for (windowStart in 0 until totalChunks step VaultGatewayClient.MAX_SIGN_BATCH) {
                    val interrupt = interruptCheck()
                    if (interrupt == TransferStatus.PAUSED || interrupt == TransferStatus.CANCELLED) {
                        fileStore.deleteIfExists(partPath)
                        throw DownloadInterrupted(interrupt, bytesTransferred, windowStart.toLong())
                    }

                    val windowIndices = (windowStart until minOf(totalChunks, windowStart + VaultGatewayClient.MAX_SIGN_BATCH)).toList()
                    val freshToken = authTokenPort.currentAccessToken() ?: token
                    val signedWindow = gateway.signChunks(freshToken, fileRow.file_id, version, windowIndices).getOrThrow()

                    val semaphore = Semaphore(MAX_DOWNLOAD_CONCURRENCY)
                    val stagedPaths =
                        coroutineScope {
                            windowIndices
                                .map { chunkIdx ->
                                    async {
                                        semaphore.withPermit {
                                            val entry =
                                                signedWindow[chunkIdx]
                                                    ?: throw VaultError.GatewayUnavailable("Missing signed URL for chunk $chunkIdx")
                                            val staged = fileStore.joinPath(dirs.stagingDir, "${fileRow.file_id}_dl_$chunkIdx.enc")
                                            fileStore.openSink(staged).useStream { stagedSink ->
                                                cdnDownloader
                                                    .downloadToSink(
                                                        signedUrl = entry.url,
                                                        sink = stagedSink,
                                                        packOffset = entry.packOffset,
                                                        storedSize = entry.storedSize,
                                                    ).getOrThrow()
                                            }
                                            chunkIdx to staged
                                        }
                                    }
                                }.awaitAll()
                                .toMap()
                        }

                    for (chunkIdx in windowIndices) {
                        val staged =
                            stagedPaths[chunkIdx]
                                ?: throw VaultError.GatewayUnavailable("Missing downloaded chunk $chunkIdx")
                        val stagedLen = fileStore.fileSize(staged)
                        val expectedChunkPlain =
                            if (fileRow.size_bytes == 0L) {
                                0
                            } else {
                                minOf(fileRow.chunk_size, remainingFilePlain).toInt()
                            }
                        try {
                            fileStore.openRangeSource(staged, 0L, stagedLen).useStream { cipherSrc ->
                                cipher.decryptChunkStream(
                                    fileId = fileRow.file_id,
                                    version = version,
                                    chunkIndex = chunkIdx,
                                    totalFileChunks = totalChunks,
                                    expectedPlainSize = expectedChunkPlain,
                                    expectedPlainBlake3Hex = null,
                                    dek = dek,
                                    cipherSource = cipherSrc,
                                    plainSink = plainSink,
                                    fileHasher = fileHasher,
                                )
                            }
                            remainingFilePlain = (remainingFilePlain - expectedChunkPlain).coerceAtLeast(0L)
                            bytesTransferred += expectedChunkPlain
                            onProgress(bytesTransferred, (chunkIdx + 1).toLong())
                        } finally {
                            fileStore.deleteIfExists(staged)
                        }
                        yield()
                    }
                }
                plainSink.flush()
            }

            val actualFileHash = fileHasher.digestHex()
            if (!actualFileHash.equals(fileRow.blake3_hex, ignoreCase = true)) {
                throw VaultError.CryptoTampered("Whole-file BLAKE3 mismatch on ${fileRow.name}")
            }

            fileStore.atomicMove(partPath, finalPath)
            if (markOffline) {
                queries.updateLocalOfflinePath(finalPath, 1L, fileRow.file_id)
                runCatching { metadata.touchFileOpened(fileRow.file_id) }
            }
            return Result.success(finalPath)
        } catch (err: DownloadInterrupted) {
            throw err
        } catch (err: Throwable) {
            fileStore.deleteIfExists(partPath)
            val failure =
                if (err is VaultError) {
                    err
                } else {
                    VaultError.Network(err.message ?: "Download failed", err)
                }
            return Result.failure(failure)
        } finally {
            dek.fill(0)
        }
    }

    private suspend fun executeDownload(
        db: VaultDatabase,
        row: Local_transfers,
        umk: ByteArray,
    ): Result<Unit> {
        val queries = db.vaultDatabaseQueries
        val fileRow =
            queries.getFileById(row.file_id).executeAsOneOrNull()
                ?: return failTransfer(queries, row, "File missing from local catalog")
        authTokenPort.currentAccessToken()
            ?: return failTransfer(queries, row, "User signed out")
        val finalPath =
            offlineFinalPath(db, row.file_id)
                ?: return failTransfer(queries, row, "File missing from local catalog")

        queries.updateTransferProgress(
            TransferStatus.RUNNING.name,
            0L,
            0L,
            null,
            nowMs(),
            row.transfer_id,
        )

        return try {
            downloadDecryptedToLocal(
                db = db,
                fileId = row.file_id,
                finalPath = finalPath,
                umk = umk,
                markOffline = true,
                onProgress = { bytesTransferred, completedChunks ->
                    queries.updateTransferProgress(
                        TransferStatus.RUNNING.name,
                        bytesTransferred,
                        completedChunks,
                        null,
                        nowMs(),
                        row.transfer_id,
                    )
                },
                interruptCheck = { checkInterrupted(row.transfer_id) ?: TransferStatus.RUNNING },
            ).fold(
                onSuccess = {
                    queries.updateTransferProgress(
                        TransferStatus.COMPLETED.name,
                        fileRow.size_bytes,
                        maxOf(1L, fileRow.chunk_count),
                        null,
                        nowMs(),
                        row.transfer_id,
                    )
                    Result.success(Unit)
                },
                onFailure = { err ->
                    failTransfer(queries, row, err.message ?: "Download failed", err)
                },
            )
        } catch (err: DownloadInterrupted) {
            queries.updateTransferProgress(
                err.status.name,
                err.bytesTransferred,
                err.completedChunks,
                null,
                nowMs(),
                row.transfer_id,
            )
            Result.success(Unit)
        }
    }

    private fun failTransfer(
        queries: com.streamify.vault.db.VaultDatabaseQueries,
        row: Local_transfers,
        message: String,
        cause: Throwable? = null,
    ): Result<Unit> {
        queries.updateTransferProgress(
            TransferStatus.FAILED.name,
            row.bytes_transferred,
            row.completed_chunks,
            message,
            nowMs(),
            row.transfer_id,
        )
        return Result.failure(
            (cause as? VaultError) ?: VaultError.GatewayUnavailable(message),
        )
    }

    private fun safeFileName(name: String): String = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)

    companion object {
        private const val MAX_UPLOAD_STREAM_CONCURRENCY = 2
        private const val SOFT_TIME_BUDGET_MS = 450_000L // 7.5 minutes
        private const val MAX_DOWNLOAD_CONCURRENCY = 3
        private const val RETRY_BACKOFF_MS = 250L
    }
}

private fun Local_transfers.toDomain(): TransferState =
    TransferState(
        transferId = transfer_id,
        fileId = file_id,
        fileName = file_name,
        direction = if (direction == TransferDirection.DOWNLOAD.name) TransferDirection.DOWNLOAD else TransferDirection.UPLOAD,
        status =
            when (status) {
                TransferStatus.RUNNING.name -> TransferStatus.RUNNING
                TransferStatus.PAUSED.name -> TransferStatus.PAUSED
                TransferStatus.COMPLETED.name -> TransferStatus.COMPLETED
                TransferStatus.FAILED.name -> TransferStatus.FAILED
                TransferStatus.CANCELLED.name -> TransferStatus.CANCELLED
                else -> TransferStatus.QUEUED
            },
        bytesTransferred = bytes_transferred,
        totalBytes = total_bytes,
        completedChunks = completed_chunks.toInt(),
        totalChunks = total_chunks.toInt(),
        errorMessage = error_message,
    )