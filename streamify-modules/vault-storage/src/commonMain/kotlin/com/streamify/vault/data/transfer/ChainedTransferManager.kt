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
import com.streamify.vault.data.crypto.FramedSubchunkCipher
import com.streamify.vault.data.crypto.VaultCryptoConstants
import com.streamify.vault.data.crypto.VaultKeyringEngine
import com.streamify.vault.data.remote.VaultGatewayClient
import com.streamify.vault.data.remote.VaultMetadataPort
import com.streamify.vault.data.sync.VaultDeltaSyncEngine
import com.streamify.vault.db.Local_transfers
import com.streamify.vault.db.VaultDatabase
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
    private val pausedOrCancelled = mutableMapOf<String, TransferStatus>()
    private val activeWork = mutableSetOf<String>()
    private val internalScope = CoroutineScope(SupervisorJob() + ioDispatcher)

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
        val token = authTokenPort.currentAccessToken() ?: return Result.failure(VaultError.Unauthenticated())
        if (sources.isEmpty()) return Result.success(emptyList())

        val queries = db.vaultDatabaseQueries
        val dirs = fileStore.directories()
        val smallInputs = mutableListOf<Pair<String, PendingSmallFileInput>>()
        val largeTasks = mutableListOf<Triple<String, String, Long>>() // (transferId, resolvedHandle, fileSize)
        val allTransferIds = mutableListOf<String>()
        val now = nowMs()

        for (source in sources) {
            val resolved =
                sourceResolver.resolveAndPrepare(source).getOrElse { err ->
                    smallInputs.forEach { (_, input) -> sourceResolver.cleanupIfSpooled(input.localPath) }
                    largeTasks.forEach { (_, path, _) -> sourceResolver.cleanupIfSpooled(path) }
                    return Result.failure(err)
                }
            val handle = resolved.platformHandle
            val size = resolved.sizeBytes
            val name = resolved.displayName
            val classified = VaultMediaClassifier.classify(name, resolved.mimeType)
            val transferId = VaultUuid.randomUuidV4(crypto)
            val fileId = VaultUuid.randomUuidV4(crypto)

            if (size < VaultCryptoConstants.SMALL_FILE_PACK_THRESHOLD_BYTES) {
                val thumb = thumbnailGenerator.generateThumbnailBytes(handle, classified.mimeType)
                queries.upsertTransfer(
                    transfer_id = transferId,
                    user_id = userId,
                    file_id = fileId,
                    file_name = name,
                    local_path = handle,
                    mime_type = classified.mimeType,
                    target_folder_id = targetFolderId,
                    direction = TransferDirection.UPLOAD.name,
                    status = TransferStatus.QUEUED.name,
                    bytes_transferred = 0L,
                    total_bytes = size,
                    completed_chunks = 0L,
                    total_chunks = 1L,
                    error_message = null,
                    created_at_ms = now,
                    updated_at_ms = now,
                )
                smallInputs +=
                    transferId to
                    PendingSmallFileInput(
                        fileId = fileId,
                        folderId = targetFolderId,
                        name = name,
                        sizeBytes = size,
                        mimeType = classified.mimeType,
                        mediaCategory = classified.category,
                        localPath = handle,
                        thumbnailWebpBytes = thumb,
                    )
            } else {
                val totalChunks = chunkSlicer.computeChunkCount(size)
                queries.upsertTransfer(
                    transfer_id = transferId,
                    user_id = userId,
                    file_id = fileId,
                    file_name = name,
                    local_path = handle,
                    mime_type = classified.mimeType,
                    target_folder_id = targetFolderId,
                    direction = TransferDirection.UPLOAD.name,
                    status = TransferStatus.QUEUED.name,
                    bytes_transferred = 0L,
                    total_bytes = size,
                    completed_chunks = 0L,
                    total_chunks = totalChunks.toLong(),
                    error_message = null,
                    created_at_ms = now,
                    updated_at_ms = now,
                )
                largeTasks += Triple(transferId, handle, size)
            }
            allTransferIds += transferId
        }

        // Execute small files immediately as Packfile Arena batches
        if (smallInputs.isNotEmpty()) {
            val transferMap = smallInputs.associate { (tid, input) -> input.fileId to (tid to input) }
            try {
                val batches = packfileArenaBuilder.buildBatches(umk, smallInputs.map { it.second })
                for (batch in batches) {
                    val attempt = VaultUuid.randomUuidV4(crypto).take(8)
                    val packResult = gateway.uploadPack(token, attempt, batch.manifest, batch.packCipherBytes)
                    if (packResult.isFailure) {
                        val errMsg = packResult.exceptionOrNull()?.message ?: "Packfile upload failed"
                        for (item in batch.manifest) {
                            val tid = item.fileId?.let { transferMap[it]?.first } ?: continue
                            queries.updateTransferProgress(TransferStatus.FAILED.name, 0L, 0L, errMsg, nowMs(), tid)
                        }
                        return Result.failure(packResult.exceptionOrNull() ?: VaultError.GatewayUnavailable(errMsg))
                    }
                    for (item in batch.manifest) {
                        val fid = item.fileId ?: continue
                        val (tid, input) = transferMap[fid] ?: continue
                        input.thumbnailWebpBytes?.let { rawThumb ->
                            runCatching {
                                val localThumb = fileStore.joinPath(dirs.thumbsDir, "$fid.thumb")
                                fileStore.writeBytes(localThumb, rawThumb)
                            }
                        }
                        queries.updateTransferProgress(
                            TransferStatus.COMPLETED.name,
                            input.sizeBytes,
                            1L,
                            null,
                            nowMs(),
                            tid,
                        )
                    }
                }
                runCatching { syncEngine.syncNow() }
            } finally {
                smallInputs.forEach { (_, input) -> sourceResolver.cleanupIfSpooled(input.localPath) }
            }
        }

        // Dispatch large files individually via scheduler (WorkManager on Android) or coroutine
        for ((transferId, _, _) in largeTasks) {
            dispatchTransfer(transferId)
        }

        return Result.success(allTransferIds)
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
        dispatchTransfer(transferId)
    }

    suspend fun cancelTransfer(transferId: String) {
        controlMutex.withLock {
            pausedOrCancelled[transferId] = TransferStatus.CANCELLED
        }
        scheduler?.cancelScheduledTransfer(transferId)
        val db = database ?: return
        val existing = db.vaultDatabaseQueries.getTransferById(transferId).executeAsOneOrNull() ?: return
        db.vaultDatabaseQueries.updateTransferProgress(
            TransferStatus.CANCELLED.name,
            existing.bytes_transferred,
            existing.completed_chunks,
            null,
            nowMs(),
            transferId,
        )
        if (existing.direction == TransferDirection.UPLOAD.name && !existing.local_path.isNullOrBlank()) {
            sourceResolver.cleanupIfSpooled(existing.local_path)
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

    private suspend fun executeLargeUpload(
        db: VaultDatabase,
        row: Local_transfers,
        umk: ByteArray,
    ): Result<Unit> {
        val queries = db.vaultDatabaseQueries
        val localPath =
            row.local_path
                ?: return failTransfer(queries, row, "Missing local upload path")
        val token =
            authTokenPort.currentAccessToken()
                ?: return failTransfer(queries, row, "User signed out")
        val dirs = fileStore.directories()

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
        val blake3Hex = chunkSlicer.computeFileBlake3Hex(localPath, row.total_bytes)
        val (dek, wrappedDek) = keyringEngine.generateAndWrapDek(umk, row.file_id)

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
                        blake3Hex = blake3Hex,
                        fileId = row.file_id,
                    ).getOrElse { err ->
                        return failTransfer(queries, row, err.message ?: "Upload reservation failed", err)
                    }

            val startChunk = row.completed_chunks.toInt().coerceIn(0, totalChunks)
            var bytesDone = startChunk.toLong() * VaultCryptoConstants.CHUNK_SIZE_BYTES.toLong()

            for (chunkIdx in startChunk until totalChunks) {
                when (checkInterrupted(row.transfer_id)) {
                    TransferStatus.PAUSED -> {
                        queries.updateTransferProgress(
                            TransferStatus.PAUSED.name,
                            bytesDone,
                            chunkIdx.toLong(),
                            null,
                            nowMs(),
                            row.transfer_id,
                        )
                        return Result.success(Unit)
                    }

                    TransferStatus.CANCELLED -> {
                        queries.updateTransferProgress(
                            TransferStatus.CANCELLED.name,
                            bytesDone,
                            chunkIdx.toLong(),
                            null,
                            nowMs(),
                            row.transfer_id,
                        )
                        sourceResolver.cleanupIfSpooled(localPath)
                        return Result.success(Unit)
                    }

                    else -> {
                        Unit
                    }
                }

                val stagingPath = fileStore.joinPath(dirs.stagingDir, "${row.file_id}_$chunkIdx.enc")
                try {
                    val summary =
                        chunkSlicer.encryptChunkToStagingFile(
                            localPath = localPath,
                            stagingCipherPath = stagingPath,
                            fileId = reservation.fileId,
                            version = reservation.version,
                            chunkIndex = chunkIdx,
                            totalFileSize = row.total_bytes,
                            totalFileChunks = totalChunks,
                            dek = dek,
                        )
                    val stagedSize = fileStore.fileSize(stagingPath)
                    val attempt = VaultUuid.randomUuidV4(crypto).take(8)
                    val freshToken = authTokenPort.currentAccessToken() ?: token

                    val uploadRes =
                        uploadChunkWithRetry(
                            accessToken = freshToken,
                            fileId = reservation.fileId,
                            version = reservation.version,
                            chunkIndex = chunkIdx,
                            plainSize = summary.plainSize,
                            stagedPath = stagingPath,
                            stagedSize = stagedSize,
                            blake3Hex = summary.plainBlake3Hex,
                            attempt = attempt,
                        )
                    if (uploadRes.isFailure) {
                        val err = uploadRes.exceptionOrNull()
                        return failTransfer(queries, row, err?.message ?: "Chunk $chunkIdx upload failed", err)
                    }

                    bytesDone = minOf(row.total_bytes, bytesDone + summary.plainSize)
                    queries.updateTransferProgress(
                        TransferStatus.RUNNING.name,
                        bytesDone,
                        (chunkIdx + 1).toLong(),
                        null,
                        nowMs(),
                        row.transfer_id,
                    )
                } finally {
                    fileStore.deleteIfExists(stagingPath)
                }
                yield()
            }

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

            metadata.commitVaultFile(reservation.fileId).getOrThrow()
            queries.updateTransferProgress(
                TransferStatus.COMPLETED.name,
                row.total_bytes,
                totalChunks.toLong(),
                null,
                nowMs(),
                row.transfer_id,
            )
            sourceResolver.cleanupIfSpooled(localPath)
            runCatching { syncEngine.syncNow() }
            return Result.success(Unit)
        } catch (err: Throwable) {
            return failTransfer(queries, row, err.message ?: "Large upload failed", err)
        } finally {
            dek.fill(0)
        }
    }

    private suspend fun uploadChunkWithRetry(
        accessToken: String,
        fileId: String,
        version: Int,
        chunkIndex: Int,
        plainSize: Int,
        stagedPath: String,
        stagedSize: Long,
        blake3Hex: String,
        attempt: String,
    ): Result<String> {
        var lastErr: Throwable? = null
        repeat(2) { pass ->
            val result =
                if (gateway is VaultGatewayClient) {
                    gateway.uploadChunkStream(
                        accessToken = accessToken,
                        fileId = fileId,
                        version = version,
                        chunkIndex = chunkIndex,
                        plainSize = plainSize,
                        contentLength = stagedSize,
                        blake3Hex = blake3Hex,
                        attemptUlid = attempt,
                        sourceProvider = { fileStore.openRangeSource(stagedPath, 0L, stagedSize) },
                    )
                } else {
                    gateway.uploadChunk(
                        accessToken = accessToken,
                        fileId = fileId,
                        version = version,
                        chunkIndex = chunkIndex,
                        plainSize = plainSize,
                        blake3Hex = blake3Hex,
                        attemptUlid = attempt,
                        cipherBytes = fileStore.readAllBytes(stagedPath),
                    )
                }
            if (result.isSuccess) return result
            lastErr = result.exceptionOrNull()
            if (pass == 0) delay(RETRY_BACKOFF_MS)
        }
        return Result.failure(lastErr ?: VaultError.GatewayUnavailable("Chunk upload failed"))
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