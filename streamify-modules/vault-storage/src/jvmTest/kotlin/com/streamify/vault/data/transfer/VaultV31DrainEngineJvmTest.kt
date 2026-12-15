package com.streamify.vault.data.transfer

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.TransferStatus
import com.streamify.vault.api.VaultCapabilities
import com.streamify.vault.api.VaultError
import com.streamify.vault.api.VaultFeature
import com.streamify.vault.api.VaultInputSource
import com.streamify.vault.data.VaultSessionKeyHolder
import com.streamify.vault.data.crypto.Blake3
import com.streamify.vault.data.crypto.FramedSubchunkCipher
import com.streamify.vault.data.crypto.LibsodiumCryptoEngine
import com.streamify.vault.data.crypto.VaultCryptoConstants
import com.streamify.vault.data.crypto.VaultKeyringEngine
import com.streamify.vault.data.remote.RemoteChunkDto
import com.streamify.vault.data.remote.RemoteFileDto
import com.streamify.vault.data.remote.RemoteFolderDto
import com.streamify.vault.data.remote.RemoteOrphanAssetDto
import com.streamify.vault.data.remote.RemoteQuotaDto
import com.streamify.vault.data.remote.RemoteSyncLogDto
import com.streamify.vault.data.remote.RemoteUploadReservationDto
import com.streamify.vault.data.remote.VaultMetadataPort
import com.streamify.vault.data.sync.VaultDeltaSyncEngine
import com.streamify.vault.db.VaultDatabase
import com.streamify.vault.platform.OkioVaultLocalFileStore
import com.streamify.vault.spi.PackItemDescriptor
import com.streamify.vault.spi.PlatformThumbnailGenerator
import com.streamify.vault.spi.SignedChunkUrl
import com.streamify.vault.spi.StorageGatewayPort
import com.streamify.vault.spi.UserVaultKeysRecord
import com.streamify.vault.spi.VaultAuthTokenPort
import com.streamify.vault.spi.VaultCdnDownloadPort
import com.streamify.vault.spi.VaultTransferScheduler
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okio.BufferedSink
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class VaultV31DrainEngineJvmTest {
    private val userId = "00000000-0000-4000-8000-000000000031"

    private fun testDb(): VaultDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        VaultDatabase.Schema.create(driver)
        return VaultDatabase(driver)
    }

    @Test
    fun enqueue105MixedFilesPersistsWrappedDekAndDrainsWithIdempotentRetry() =
        runTest {
            val tempRoot = Files.createTempDirectory("vault-v31-drain-test").toFile()
            try {
                val db = testDb()
                val fileStore = OkioVaultLocalFileStore(tempRoot.resolve("vault_cache").absolutePath)
                val crypto = LibsodiumCryptoEngine()
                crypto.ensureInitialized()
                val cipher = FramedSubchunkCipher(crypto)
                val keyring = VaultKeyringEngine(crypto)
                val umk = crypto.randomBytes(32)
                val sessionHolder =
                    VaultSessionKeyHolder(
                        VaultCapabilities(
                            supported = true,
                            features = VaultFeature.entries.toSet(),
                        ),
                    ).apply { setUmk(umk) }
                val auth =
                    object : VaultAuthTokenPort {
                        override fun currentUserId(): String = userId

                        override fun currentAccessToken(): String = "jwt-v31"
                    }

                val reservations = ConcurrentHashMap<String, Pair<String, Long>>() // fileId -> (wrappedDek, size)
                val committedHashes = ConcurrentHashMap<String, String>()
                val abortedFiles = mutableListOf<Pair<String, List<RemoteOrphanAssetDto>>>()
                val metadata =
                    object : VaultMetadataPort {
                        override suspend fun fetchUserVaultKeys(): Result<UserVaultKeysRecord?> = Result.success(null)

                        override suspend fun upsertUserVaultKeys(record: UserVaultKeysRecord) = Result.success(Unit)

                        override suspend fun ensureUserQuota() = Result.success(RemoteQuotaDto(userId = userId, quotaBytes = 100_000_000_000L))

                        override suspend fun fetchSyncLogSince(
                            afterSeq: Long,
                            limit: Int,
                        ) = Result.success(emptyList<RemoteSyncLogDto>())

                        override suspend fun fetchAllActiveAndTrashedFolders() = Result.success(emptyList<RemoteFolderDto>())

                        override suspend fun fetchAllActiveAndTrashedFiles() = Result.success(emptyList<RemoteFileDto>())

                        override suspend fun fetchChunksForFile(
                            fileId: String,
                            version: Int,
                        ) = Result.success(emptyList<RemoteChunkDto>())

                        override suspend fun createFolder(
                            parentId: String?,
                            name: String,
                            colorHex: String?,
                        ) = Result.failure<RemoteFolderDto>(UnsupportedOperationException())

                        override suspend fun renameItem(
                            id: String,
                            isFolder: Boolean,
                            newName: String,
                        ) = Result.success(Unit)

                        override suspend fun setStarred(
                            id: String,
                            isFolder: Boolean,
                            starred: Boolean,
                        ) = Result.success(Unit)

                        override suspend fun moveItems(
                            folderIds: List<String>,
                            fileIds: List<String>,
                            targetFolderId: String?,
                        ) = Result.success(Unit)

                        override suspend fun touchFileOpened(fileId: String) = Result.success(Unit)

                        override suspend fun trashFolderRecursive(folderId: String) = Result.success(Unit)

                        override suspend fun trashFiles(fileIds: List<String>) = Result.success(Unit)

                        override suspend fun restoreItems(
                            folderIds: List<String>,
                            fileIds: List<String>,
                        ) = Result.success(Unit)

                        override suspend fun emptyTrash() = Result.success(0L)

                        override suspend fun reserveVaultUpload(
                            folderId: String?,
                            name: String,
                            sizeBytes: Long,
                            mimeType: String,
                            mediaCategory: MediaCategory,
                            chunkSize: Int,
                            chunkCount: Int,
                            frameSize: Int,
                            wrappedDekB64: String,
                            blake3Hex: String,
                            mediaMeta: JsonElement?,
                            fileId: String?,
                        ): Result<RemoteUploadReservationDto> {
                            val fid = fileId ?: error("fileId required")
                            val prev = reservations.putIfAbsent(fid, wrappedDekB64 to sizeBytes)
                            val status =
                                if (prev == null) {
                                    "RESERVED"
                                } else {
                                    assertEquals(prev.first, wrappedDekB64, "DEK must stay identical on retry")
                                    assertEquals(prev.second, sizeBytes, "Size must stay identical on retry")
                                    "RESUMED"
                                }
                            return Result.success(
                                RemoteUploadReservationDto(
                                    fileId = fid,
                                    version = 1,
                                    uploadExpiresAt = "2026-12-20T00:00:00Z",
                                    status = status,
                                ),
                            )
                        }

                        override suspend fun commitVaultFile(
                            fileId: String,
                            thumbReleasePk: Long?,
                            thumbAssetId: String?,
                            thumbPackOffset: Long?,
                            thumbStoredSize: Int?,
                            blake3Hex: String?,
                        ): Result<RemoteFileDto> {
                            if (!blake3Hex.isNullOrBlank()) {
                                committedHashes[fileId] = blake3Hex
                            }
                            return Result.success(
                                RemoteFileDto(
                                    fileId = fileId,
                                    userId = userId,
                                    name = "large.bin",
                                    sizeBytes = 0L,
                                    mimeType = "application/octet-stream",
                                    mediaCategory = "OTHER",
                                    chunkCount = 1,
                                    wrappedDekB64 = reservations[fileId]?.first ?: "",
                                    blake3Hex = blake3Hex.orEmpty(),
                                    createdAt = "2026-12-15T00:00:00Z",
                                    updatedAt = "2026-12-15T00:00:00Z",
                                ),
                            )
                        }

                        override suspend fun abortVaultUpload(
                            fileId: String,
                            uploadedAssets: List<RemoteOrphanAssetDto>,
                        ): Result<Boolean> {
                            abortedFiles += fileId to uploadedAssets
                            return Result.success(true)
                        }
                    }

                // Fail both internal retry passes of Chunk 0 once so drainUploadQueue() yields a retryable failure
                val remainingChunkFailures = AtomicInteger(2)
                val gateway =
                    object : StorageGatewayPort {
                        override suspend fun uploadChunk(
                            accessToken: String,
                            fileId: String,
                            version: Int,
                            chunkIndex: Int,
                            plainSize: Int,
                            blake3Hex: String,
                            attemptUlid: String,
                            cipherBytes: ByteArray,
                        ): Result<String> {
                            if (remainingChunkFailures.getAndDecrement() > 0) {
                                return Result.failure(VaultError.GatewayUnavailable("Simulated chunk 0 outage"))
                            }
                            return Result.success("asset-$fileId-$chunkIndex")
                        }

                        override suspend fun uploadPack(
                            accessToken: String,
                            attemptUlid: String,
                            manifest: List<PackItemDescriptor>,
                            packCipherBytes: ByteArray,
                        ): Result<String> = Result.success("pack-$attemptUlid")

                        override suspend fun signChunks(
                            accessToken: String,
                            fileId: String,
                            version: Int,
                            chunkIndices: List<Int>,
                        ) = Result.success(emptyMap<Int, SignedChunkUrl>())

                        override suspend fun signThumbnails(
                            accessToken: String,
                            fileIds: List<String>,
                        ) = Result.success(emptyMap<String, SignedChunkUrl>())
                    }

                val cdn =
                    object : VaultCdnDownloadPort {
                        override suspend fun downloadRangeBytes(
                            signedUrl: String,
                            packOffset: Long?,
                            storedSize: Int?,
                        ) = Result.failure<ByteArray>(UnsupportedOperationException())

                        override suspend fun downloadToSink(
                            signedUrl: String,
                            sink: BufferedSink,
                            packOffset: Long?,
                            storedSize: Int?,
                        ) = Result.failure<Long>(UnsupportedOperationException())
                    }

                val drainKicks = AtomicInteger(0)
                val singleTransferKicks = AtomicInteger(0)
                val scheduler =
                    object : VaultTransferScheduler {
                        override fun scheduleTransfer(transferId: String) {
                            singleTransferKicks.incrementAndGet()
                        }

                        override fun cancelScheduledTransfer(transferId: String) {}

                        override fun scheduleDrain(replace: Boolean) {
                            drainKicks.incrementAndGet()
                        }
                    }

                val syncEngine = VaultDeltaSyncEngine(db, metadata, auth, Json { ignoreUnknownKeys = true })
                val slicer = ChunkSlicer(cipher, fileStore)
                val packBuilder = PackfileArenaBuilder(cipher, keyring, fileStore)
                val thumbGen =
                    object : PlatformThumbnailGenerator {
                        override val isSupported: Boolean = false

                        override suspend fun generateThumbnailBytes(
                            localPath: String,
                            mimeType: String,
                        ): ByteArray? = null
                    }
                val manager =
                    ChainedTransferManager(
                        database = db,
                        authTokenPort = auth,
                        crypto = crypto,
                        keyringEngine = keyring,
                        cipher = cipher,
                        chunkSlicer = slicer,
                        packfileArenaBuilder = packBuilder,
                        thumbnailGenerator = thumbGen,
                        metadata = metadata,
                        gateway = gateway,
                        cdnDownloader = cdn,
                        fileStore = fileStore,
                        syncEngine = syncEngine,
                        sessionKeyHolder = sessionHolder,
                        scheduler = scheduler,
                    )

                val sources = mutableListOf<VaultInputSource>()
                val smallSample = tempRoot.resolve("small_0.txt").apply { writeText("hello-small") }
                repeat(104) { idx ->
                    sources +=
                        VaultInputSource(
                            platformHandle = smallSample.absolutePath,
                            displayName = "small_$idx.txt",
                            mimeType = "text/plain",
                            sizeBytes = smallSample.length(),
                        )
                }
                // 1 large file (>= 4 MiB)
                val largePayload = ByteArray(VaultCryptoConstants.SMALL_FILE_PACK_THRESHOLD_BYTES.toInt() + 1024) { (it % 199).toByte() }
                val largeFile = tempRoot.resolve("large_video.mp4").apply { writeBytes(largePayload) }
                sources +=
                    VaultInputSource(
                        platformHandle = largeFile.absolutePath,
                        displayName = "large_video.mp4",
                        mimeType = "video/mp4",
                        sizeBytes = largeFile.length(),
                    )

                val transferIds = manager.enqueueSourceUploads(sources, targetFolderId = null, umk = umk).getOrThrow()
                assertEquals(105, transferIds.size)
                assertEquals(1, drainKicks.get(), "Should kick single drain dispatcher once")
                assertEquals(0, singleTransferKicks.get(), "Must not fan out 105 individual upload workers")

                // Pass 1: small Packfiles succeed, large file hits transient Chunk 0 failure
                val firstDrain = manager.drainUploadQueue()
                assertTrue(firstDrain.hadTransientFailure)

                val largeRowAfterFail = db.vaultDatabaseQueries.getTransferById(transferIds.last()).executeAsOne()
                assertEquals(TransferStatus.QUEUED.name, largeRowAfterFail.status)
                assertEquals("GATEWAY", largeRowAfterFail.first_error_stage)
                assertEquals("Simulated chunk 0 outage", largeRowAfterFail.first_error_msg)
                assertEquals(1L, largeRowAfterFail.retry_count)

                // Pass 2: retry uses RESUMED reservation, same wrapped DEK, zero staging files, commits exact BLAKE3
                val secondDrain = manager.drainUploadQueue()
                assertEquals(false, secondDrain.hadTransientFailure)
                assertEquals(false, secondDrain.needsRelay)

                val largeRowDone = db.vaultDatabaseQueries.getTransferById(transferIds.last()).executeAsOne()
                assertEquals(TransferStatus.COMPLETED.name, largeRowDone.status)
                assertEquals(Blake3.hashHex(largePayload), committedHashes[largeRowDone.file_id])
                assertTrue(
                    java.io
                        .File(fileStore.directories().stagingDir)
                        .listFiles()
                        .isNullOrEmpty(),
                )

                // Soft-budget relay check + abort_vault_upload check
                val abortFile = tempRoot.resolve("abort_me.mp4").apply { writeBytes(largePayload) }
                val abortIds =
                    manager
                        .enqueueSourceUploads(
                            listOf(
                                VaultInputSource(
                                    platformHandle = abortFile.absolutePath,
                                    displayName = "abort_me.mp4",
                                    mimeType = "video/mp4",
                                    sizeBytes = abortFile.length(),
                                ),
                            ),
                            targetFolderId = null,
                            umk = umk,
                        ).getOrThrow()
                val relayCheck = manager.drainUploadQueue(elapsedMs = { 500_000L }, softBudgetMs = 450_000L)
                assertTrue(relayCheck.needsRelay, "Soft budget expiry must request clean self-relay")
                assertNotNull(db.vaultDatabaseQueries.getTransferById(abortIds.first()).executeAsOneOrNull())

                manager.cancelTransfer(abortIds.first())
                assertEquals(1, abortedFiles.size)
            } finally {
                tempRoot.deleteRecursively()
            }
        }
}