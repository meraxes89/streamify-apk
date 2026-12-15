package com.streamify.vault.data.transfer

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.TransferStatus
import com.streamify.vault.api.VaultCapabilities
import com.streamify.vault.api.VaultFeature
import com.streamify.vault.api.VaultUnlockState
import com.streamify.vault.data.DefaultVaultApi
import com.streamify.vault.data.VaultSessionKeyHolder
import com.streamify.vault.data.crypto.FramedSubchunkCipher
import com.streamify.vault.data.crypto.LibsodiumCryptoEngine
import com.streamify.vault.data.crypto.VaultKeyringEngine
import com.streamify.vault.data.local.VaultCatalogRepositoryImpl
import com.streamify.vault.data.remote.RemoteChunkDto
import com.streamify.vault.data.remote.RemoteFileDto
import com.streamify.vault.data.remote.RemoteFolderDto
import com.streamify.vault.data.remote.RemoteQuotaDto
import com.streamify.vault.data.remote.RemoteSyncLogDto
import com.streamify.vault.data.remote.RemoteUploadReservationDto
import com.streamify.vault.data.remote.SupabaseVaultMetadataClient
import com.streamify.vault.data.remote.VaultMetadataPort
import com.streamify.vault.data.sync.VaultDeltaSyncEngine
import com.streamify.vault.db.VaultDatabase
import com.streamify.vault.platform.OkioVaultLocalFileStore
import com.streamify.vault.spi.PackItemDescriptor
import com.streamify.vault.spi.PlatformThumbnailGenerator
import com.streamify.vault.spi.PlatformVaultKeystore
import com.streamify.vault.spi.SignedChunkUrl
import com.streamify.vault.spi.StorageGatewayPort
import com.streamify.vault.spi.UserVaultKeysRecord
import com.streamify.vault.spi.VaultAuthTokenPort
import com.streamify.vault.spi.VaultCdnDownloadPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import okio.BufferedSink
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EndToEndVaultApiJvmTest {
    private val userId = "00000000-0000-4000-8000-000000000001"

    private fun testDb(): VaultDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        VaultDatabase.Schema.create(driver)
        return VaultDatabase(driver)
    }

    @Test
    fun setupRecoveryUnlockSmallFilePackThumbnailHydrationAndPreviewRoundTrip() =
        runTest {
            val tempRoot = Files.createTempDirectory("vault-e2e-test").toFile()
            try {
                val db = testDb()
                val fileStore = OkioVaultLocalFileStore(tempRoot.resolve("vault_cache").absolutePath)
                val crypto = LibsodiumCryptoEngine()
                val cipher = FramedSubchunkCipher(crypto)
                val keyring = VaultKeyringEngine(crypto)
                val auth =
                    object : VaultAuthTokenPort {
                        override fun currentUserId(): String = userId

                        override fun currentAccessToken(): String = "jwt-e2e"
                    }
                val keystore =
                    object : PlatformVaultKeystore {
                        override val isHardwareBacked: Boolean = false
                        private val map = ConcurrentHashMap<String, ByteArray>()

                        override suspend fun cacheUmk(
                            userId: String,
                            umk: ByteArray,
                        ) {
                            map[userId] = umk.copyOf()
                        }

                        override suspend fun loadCachedUmk(userId: String): ByteArray? = map[userId]?.copyOf()

                        override suspend fun clearCachedUmk(userId: String) {
                            map.remove(userId)
                        }
                    }

                var storedKeys: UserVaultKeysRecord? = null
                val remoteFiles = ConcurrentHashMap<String, RemoteFileDto>()
                val assetBlobs = ConcurrentHashMap<String, ByteArray>()
                var tamperNextDownload = false

                val metadata =
                    object : VaultMetadataPort {
                        override suspend fun fetchUserVaultKeys() = Result.success(storedKeys)

                        override suspend fun upsertUserVaultKeys(record: UserVaultKeysRecord): Result<Unit> {
                            storedKeys = record
                            return Result.success(Unit)
                        }

                        override suspend fun ensureUserQuota() =
                            Result.success(
                                RemoteQuotaDto(
                                    userId = userId,
                                    usedBytes = remoteFiles.values.sumOf { it.sizeBytes },
                                    fileCount = remoteFiles.size,
                                    lastSyncSeq = 0L,
                                ),
                            )

                        override suspend fun fetchAllActiveAndTrashedFolders() = Result.success(emptyList<RemoteFolderDto>())

                        override suspend fun fetchAllActiveAndTrashedFiles() = Result.success(remoteFiles.values.toList())

                        override suspend fun fetchChunksForFile(
                            fileId: String,
                            version: Int,
                        ) = Result.success(emptyList<RemoteChunkDto>())

                        override suspend fun fetchSyncLogSince(
                            afterSeq: Long,
                            limit: Int,
                        ) = Result.success(emptyList<RemoteSyncLogDto>())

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
                        ) = Result.failure<RemoteUploadReservationDto>(UnsupportedOperationException())

                        override suspend fun commitVaultFile(
                            fileId: String,
                            thumbReleasePk: Long?,
                            thumbAssetId: String?,
                            thumbPackOffset: Long?,
                            thumbStoredSize: Int?,
                            blake3Hex: String?,
                        ) = Result.failure<RemoteFileDto>(UnsupportedOperationException())

                        override suspend fun abortVaultUpload(
                            fileId: String,
                            uploadedAssets: List<com.streamify.vault.data.remote.RemoteOrphanAssetDto>,
                        ) = Result.success(true)
                    }

                val packChunks = ConcurrentHashMap<String, Pair<String, PackItemDescriptor>>()
                val gateway =
                    object : StorageGatewayPort, VaultCdnDownloadPort {
                        override suspend fun uploadChunk(
                            accessToken: String,
                            fileId: String,
                            version: Int,
                            chunkIndex: Int,
                            plainSize: Int,
                            blake3Hex: String,
                            attemptUlid: String,
                            cipherBytes: ByteArray,
                        ): Result<String> = Result.failure(UnsupportedOperationException())

                        override suspend fun uploadPack(
                            accessToken: String,
                            attemptUlid: String,
                            manifest: List<PackItemDescriptor>,
                            packCipherBytes: ByteArray,
                        ): Result<String> {
                            val assetId = "asset-$attemptUlid"
                            assetBlobs[assetId] = packCipherBytes.copyOf()
                            manifest.forEach { item ->
                                val fid = item.fileId ?: return@forEach
                                packChunks[fid] = assetId to item
                                remoteFiles[fid] =
                                    RemoteFileDto(
                                        fileId = fid,
                                        userId = userId,
                                        folderId = item.folderId,
                                        name = item.name ?: "unknown",
                                        version = 1,
                                        sizeBytes = item.sizeBytes ?: 0L,
                                        mimeType = item.mimeType ?: "application/octet-stream",
                                        mediaCategory = (item.mediaCategory ?: MediaCategory.OTHER).name,
                                        chunkCount = 1,
                                        wrappedDekB64 = item.wrappedDekB64 ?: "",
                                        thumbReleasePk = 1L,
                                        thumbAssetId = if (item.thumbStoredSize != null) assetId else null,
                                        thumbPackOffset = item.thumbPackOffset,
                                        thumbStoredSize = item.thumbStoredSize,
                                        blake3Hex = item.blake3Hex ?: "",
                                        state = "ACTIVE",
                                        createdAt = "2026-12-14T12:00:00Z",
                                        updatedAt = "2026-12-14T12:00:00Z",
                                    )
                            }
                            return Result.success(assetId)
                        }

                        override suspend fun signChunks(
                            accessToken: String,
                            fileId: String,
                            version: Int,
                            chunkIndices: List<Int>,
                        ): Result<Map<Int, SignedChunkUrl>> {
                            val (assetId, item) = packChunks.getValue(fileId)
                            return Result.success(
                                mapOf(
                                    0 to
                                        SignedChunkUrl(
                                            url = "https://cdn.example/$assetId",
                                            packOffset = item.packOffset,
                                            storedSize = item.storedSize,
                                            expiresAtEpochSec = 9_999_999_999L,
                                            cacheHit = false,
                                        ),
                                ),
                            )
                        }

                        override suspend fun signThumbnails(
                            accessToken: String,
                            fileIds: List<String>,
                        ): Result<Map<String, SignedChunkUrl>> =
                            Result.success(
                                fileIds
                                    .mapNotNull { fid ->
                                        val pair = packChunks[fid] ?: return@mapNotNull null
                                        val thumbSize = pair.second.thumbStoredSize ?: return@mapNotNull null
                                        fid to
                                            SignedChunkUrl(
                                                url = "https://cdn.example/${pair.first}",
                                                packOffset = pair.second.thumbPackOffset ?: 0L,
                                                storedSize = thumbSize,
                                                expiresAtEpochSec = 9_999_999_999L,
                                                cacheHit = false,
                                            )
                                    }.toMap(),
                            )

                        override suspend fun downloadRangeBytes(
                            signedUrl: String,
                            packOffset: Long?,
                            storedSize: Int?,
                        ): Result<ByteArray> {
                            val assetId = signedUrl.substringAfterLast('/')
                            val full = assetBlobs.getValue(assetId)
                            val start = (packOffset ?: 0L).toInt()
                            val end = if (storedSize != null && storedSize > 0) start + storedSize else full.size
                            val slice = full.copyOfRange(start, end)
                            if (tamperNextDownload && slice.isNotEmpty()) {
                                slice[0] = (slice[0].toInt() xor 0xFF).toByte()
                            }
                            return Result.success(slice)
                        }

                        override suspend fun downloadToSink(
                            signedUrl: String,
                            sink: BufferedSink,
                            packOffset: Long?,
                            storedSize: Int?,
                        ): Result<Long> {
                            val bytes = downloadRangeBytes(signedUrl, packOffset, storedSize).getOrThrow()
                            sink.write(bytes)
                            sink.flush()
                            return Result.success(bytes.size.toLong())
                        }
                    }

                val thumbGen =
                    object : PlatformThumbnailGenerator {
                        override val isSupported: Boolean = true

                        override suspend fun generateThumbnailBytes(
                            localPath: String,
                            mimeType: String,
                        ): ByteArray? = "synthetic-webp-20kb-thumb".encodeToByteArray()
                    }

                val packBuilder = PackfileArenaBuilder(cipher, keyring, fileStore)
                val chunkSlicer = ChunkSlicer(cipher, fileStore)
                val syncEngine = VaultDeltaSyncEngine(db, metadata, auth, SupabaseVaultMetadataClient.defaultJson)
                val catalog = VaultCatalogRepositoryImpl(db, auth, Dispatchers.Unconfined)

                val caps =
                    VaultCapabilities(
                        supported = true,
                        features = VaultFeature.entries.toSet(),
                    )
                val sessionKeyHolder = VaultSessionKeyHolder(caps)
                val transferManager =
                    ChainedTransferManager(
                        database = db,
                        authTokenPort = auth,
                        crypto = crypto,
                        keyringEngine = keyring,
                        cipher = cipher,
                        chunkSlicer = chunkSlicer,
                        packfileArenaBuilder = packBuilder,
                        thumbnailGenerator = thumbGen,
                        metadata = metadata,
                        gateway = gateway,
                        cdnDownloader = gateway,
                        fileStore = fileStore,
                        syncEngine = syncEngine,
                        sessionKeyHolder = sessionKeyHolder,
                        ioDispatcher = Dispatchers.Unconfined,
                    )
                val previewManager =
                    ThumbnailAndPreviewManager(
                        database = db,
                        authTokenPort = auth,
                        gateway = gateway,
                        cdnDownloader = gateway,
                        metadata = metadata,
                        keyringEngine = keyring,
                        cipher = cipher,
                        packfileArenaBuilder = packBuilder,
                        fileStore = fileStore,
                    )
                val api =
                    DefaultVaultApi(
                        vaultCapabilities = caps,
                        authTokenPort = auth,
                        keystore = keystore,
                        keyringEngine = keyring,
                        sessionKeyHolder = sessionKeyHolder,
                        metadata = metadata,
                        catalog = catalog,
                        syncEngine = syncEngine,
                        transferManager = transferManager,
                        previewManager = previewManager,
                    )

                // 1. Setup & Recovery Key Round-Trip
                val recoveryPhrase = api.setupVaultPassphrase("correct horse battery").getOrThrow()
                assertEquals(24, recoveryPhrase.split(' ').size)
                assertEquals(VaultUnlockState.UNLOCKED, api.observeUnlockState().first())

                api.lockVault()
                assertEquals(VaultUnlockState.LOCKED, api.observeUnlockState().first())
                assertTrue(api.unlockWithRecoveryKey(recoveryPhrase).isSuccess)
                assertEquals(VaultUnlockState.UNLOCKED, api.observeUnlockState().first())

                // 2. Upload small image (< 4 MiB -> Packfile Arena + thumbnail)
                val sourceFile = tempRoot.resolve("cover.png")
                val sourceBytes = "png-image-payload-data".encodeToByteArray()
                sourceFile.writeBytes(sourceBytes)

                val uploadIds = api.enqueueUploads(listOf(sourceFile.absolutePath), targetFolderId = null).getOrThrow()
                assertEquals(1, uploadIds.size)

                val syncedFiles = api.search("cover").first()
                assertEquals(1, syncedFiles.size)
                val uploaded = syncedFiles.first()
                assertTrue(uploaded.hasThumbnail)

                // Delete pre-seeded local thumb to force remote CDN Range hydration path
                val thumbCachePath = fileStore.joinPath(fileStore.directories().thumbsDir, "${uploaded.fileId}.thumb")
                fileStore.deleteIfExists(thumbCachePath)
                assertFalse(fileStore.exists(thumbCachePath))

                assertTrue(api.hydrateThumbnails(listOf(uploaded.fileId)).isSuccess)
                assertTrue(fileStore.exists(thumbCachePath))
                assertEquals("synthetic-webp-20kb-thumb", fileStore.readAllBytes(thumbCachePath).decodeToString())

                // 3. Prepare inline preview & clean close wipe
                val preview = api.prepareInlinePreview(uploaded.fileId).getOrThrow()
                assertTrue(fileStore.exists(preview.localPreviewPath))
                assertTrue(sourceBytes.contentEquals(fileStore.readAllBytes(preview.localPreviewPath)))
                api.closePreview(uploaded.fileId)
                assertFalse(fileStore.exists(preview.localPreviewPath))

                // 4. Tamper rejection ensures corrupted download cleans .part & marks FAILED
                tamperNextDownload = true
                val dlIds = api.enqueueDownloads(listOf(uploaded.fileId)).getOrThrow()
                val dlState = api.observeTransfers().first().first { it.transferId == dlIds.first() }
                assertEquals(TransferStatus.FAILED, dlState.status)
            } finally {
                tempRoot.deleteRecursively()
            }
        }
}