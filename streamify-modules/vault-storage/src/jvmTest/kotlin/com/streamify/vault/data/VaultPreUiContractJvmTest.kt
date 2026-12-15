package com.streamify.vault.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.RestoreOutcome
import com.streamify.vault.api.TransferStatus
import com.streamify.vault.api.VaultAutoLockPolicy
import com.streamify.vault.api.VaultCapabilities
import com.streamify.vault.api.VaultError
import com.streamify.vault.api.VaultFeature
import com.streamify.vault.api.VaultInputSource
import com.streamify.vault.api.VaultItem
import com.streamify.vault.api.VaultLockEvent
import com.streamify.vault.api.VaultLockReason
import com.streamify.vault.api.VaultUnlockState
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
import com.streamify.vault.data.transfer.ChainedTransferManager
import com.streamify.vault.data.transfer.ChunkSlicer
import com.streamify.vault.data.transfer.PackfileArenaBuilder
import com.streamify.vault.data.transfer.ThumbnailAndPreviewManager
import com.streamify.vault.db.VaultDatabase
import com.streamify.vault.platform.OkioVaultLocalFileStore
import com.streamify.vault.spi.LocalFileStoreRandomAccessSource
import com.streamify.vault.spi.PackItemDescriptor
import com.streamify.vault.spi.PlatformThumbnailGenerator
import com.streamify.vault.spi.PlatformVaultKeystore
import com.streamify.vault.spi.SignedChunkUrl
import com.streamify.vault.spi.StorageGatewayPort
import com.streamify.vault.spi.UserVaultKeysRecord
import com.streamify.vault.spi.VaultAuthTokenPort
import com.streamify.vault.spi.VaultCdnDownloadPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import okio.BufferedSink
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class VaultPreUiContractJvmTest {
    private val userId = "00000000-0000-4000-8000-000000000042"

    private fun testDb(): VaultDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        VaultDatabase.Schema.create(driver)
        return VaultDatabase(driver)
    }

    private data class Harness(
        val tempRoot: java.io.File,
        val db: VaultDatabase,
        val fileStore: OkioVaultLocalFileStore,
        val leaseRegistry: VaultLeaseRegistry,
        val remoteFolders: ConcurrentHashMap<String, RemoteFolderDto>,
        val remoteFiles: ConcurrentHashMap<String, RemoteFileDto>,
        val api: DefaultVaultApi,
        var monoClockMs: Long = 10_000L,
    )

    @Test
    fun evictOfflineCopyRefusesActiveLeaseAndLeavesCloudIntactWhenEvicted() =
        runTest {
            val tempRoot = Files.createTempDirectory("vault-evict-test").toFile()
            try {
                val (h, _) = buildHarnessWithClock(tempRoot)
                h.api.setupVaultPassphrase("correct-horse-battery").getOrThrow()

                val folder = h.api.createFolder(null, "Music", null).getOrThrow()
                val source = tempRoot.resolve("track.flac")
                val payload = "flac-private-audio-payload".encodeToByteArray()
                source.writeBytes(payload)

                h.api
                    .enqueueSourceUploads(
                        sources =
                            listOf(
                                VaultInputSource(
                                    platformHandle = source.absolutePath,
                                    displayName = "track.flac",
                                    mimeType = "audio/flac",
                                    sizeBytes = payload.size.toLong(),
                                ),
                            ),
                        targetFolderId = folder.folderId,
                    ).getOrThrow()

                val uploaded =
                    h.api
                        .search("track")
                        .first()
                        .single()
                val dlIds = h.api.enqueueDownloads(listOf(uploaded.fileId)).getOrThrow()
                val dlState =
                    h.api
                        .observeTransfers()
                        .first()
                        .first { it.transferId == dlIds.first() }
                assertEquals(TransferStatus.COMPLETED, dlState.status)

                val cachedFile =
                    h.api
                        .search("track")
                        .first()
                        .single()
                assertTrue(cachedFile.isOfflineCached)
                val offlinePath = cachedFile.localOfflinePath!!
                assertTrue(h.fileStore.exists(offlinePath))

                val snapshot = h.api.observeFolderQuotaBreakdown(folder.folderId).first()
                assertEquals(payload.size.toLong(), snapshot.folderActiveBytes)
                assertEquals(payload.size.toLong(), snapshot.activeByCategoryBytes[MediaCategory.AUDIO])
                assertEquals(payload.size.toLong(), snapshot.offlineCachedBytes)

                // Active playback lease blocks eviction
                h.api.acquirePlaybackLease(uploaded.fileId)
                val blocked = h.api.evictOfflineCopy(listOf(uploaded.fileId))
                assertTrue(blocked.isFailure)
                assertIs<VaultError.ResourceInUse>(blocked.exceptionOrNull())
                assertTrue(h.fileStore.exists(offlinePath))

                // Releasing playback lease allows eviction while keeping cloud & catalog intact
                h.api.releasePlaybackLease(uploaded.fileId)
                val evicted = h.api.evictOfflineCopy(listOf(uploaded.fileId)).getOrThrow()
                assertEquals(1, evicted)
                assertFalse(h.fileStore.exists(offlinePath))

                val postEvict =
                    h.api
                        .search("track")
                        .first()
                        .single()
                assertFalse(postEvict.isOfflineCached)
                assertNull(postEvict.localOfflinePath)
                assertTrue(
                    h.api
                        .observeTrash()
                        .first()
                        .isEmpty(),
                )
            } finally {
                tempRoot.deleteRecursively()
            }
        }

    @Test
    fun restoreFromTrashReturnsRehomedToRootWhenParentStillTrashed() =
        runTest {
            val tempRoot = Files.createTempDirectory("vault-restore-test").toFile()
            try {
                val (h, _) = buildHarnessWithClock(tempRoot)
                h.api.setupVaultPassphrase("correct-horse-battery").getOrThrow()

                val folder = h.api.createFolder(null, "Season 1", null).getOrThrow()
                val episode = tempRoot.resolve("episode1.mkv")
                episode.writeBytes("video-bytes".encodeToByteArray())
                h.api
                    .enqueueSourceUploads(
                        sources =
                            listOf(
                                VaultInputSource(
                                    platformHandle = episode.absolutePath,
                                    displayName = "episode1.mkv",
                                    mimeType = "video/x-matroska",
                                    sizeBytes = episode.length(),
                                ),
                            ),
                        targetFolderId = folder.folderId,
                    ).getOrThrow()

                val uploaded =
                    h.api
                        .search("episode1")
                        .first()
                        .single()
                h.api.moveToTrash(folderIds = listOf(folder.folderId), fileIds = emptyList()).getOrThrow()
                assertTrue(
                    h.api
                        .search("episode1")
                        .first()
                        .isEmpty(),
                )

                val outcomes = h.api.restoreFromTrash(folderIds = emptyList(), fileIds = listOf(uploaded.fileId)).getOrThrow()
                assertEquals(1, outcomes.size)
                val outcome = assertIs<RestoreOutcome.RehomedToRoot>(outcomes.single())
                assertEquals("Season 1/episode1.mkv", outcome.originalPath)
                assertEquals("episode1.mkv", outcome.finalPath)
                assertEquals("episode1.mkv", outcome.finalName)
                assertFalse(outcome.renamedOnConflict)
            } finally {
                tempRoot.deleteRecursively()
            }
        }

    @Test
    fun monotonicAutoLockPurgesPreviewsEmitsLockEventAndSupportsCredentialUnlock() =
        runTest {
            val tempRoot = Files.createTempDirectory("vault-autolock-test").toFile()
            try {
                var monoMs = 1_000L
                val (h, _) = buildHarnessWithClock(tempRoot, monoNow = { monoMs })
                h.api.setupVaultPassphrase("correct-horse-battery").getOrThrow()

                // Orphaned plaintext preview in previews/ is wiped deterministically on cold start / lock
                val orphanPreview = h.fileStore.joinPath(h.fileStore.directories().previewsDir, "orphan.preview")
                h.fileStore.writeBytes(orphanPreview, "secret-pdf".encodeToByteArray())
                assertTrue(h.fileStore.exists(orphanPreview))

                h.api.purgeOrphanedPreviewsOnColdStart()
                assertFalse(h.fileStore.exists(orphanPreview))

                val lockEvents = mutableListOf<VaultLockEvent>()
                val collectJob = launch { h.api.lockEvents.collect { lockEvents += it } }
                advanceUntilIdle()

                // Policy = 5 minutes: returning after 4 min keeps Vault unlocked; returning after 6 min locks
                h.api.setAutoLockPolicy(VaultAutoLockPolicy.FIVE_MINUTES)
                h.api.notifyAppBackgrounded()
                monoMs += 4 * 60_000L
                h.api.notifyAppForegrounded()
                advanceUntilIdle()
                assertEquals(VaultUnlockState.UNLOCKED, h.api.observeUnlockState().first())

                val activePreview = h.fileStore.joinPath(h.fileStore.directories().previewsDir, "active.preview")
                h.fileStore.writeBytes(activePreview, "secret-image".encodeToByteArray())

                h.api.notifyAppBackgrounded()
                monoMs += 6 * 60_000L
                h.api.notifyAppForegrounded()
                advanceUntilIdle()

                assertEquals(VaultUnlockState.LOCKED, h.api.observeUnlockState().first())
                assertFalse(h.fileStore.exists(activePreview))
                assertTrue(lockEvents.any { it.reason == VaultLockReason.BACKGROUND_TIMEOUT })

                // Cached keystore credential allows fast re-unlock without typing recovery key
                assertTrue(h.api.hasCachedDeviceCredential())
                assertTrue(h.api.unlockWithDeviceCredential().isSuccess)
                assertEquals(VaultUnlockState.UNLOCKED, h.api.observeUnlockState().first())

                collectJob.cancel()
            } finally {
                tempRoot.deleteRecursively()
            }
        }

    private fun buildHarnessWithClock(
        tempRoot: java.io.File,
        monoNow: () -> Long = { 10_000L },
    ): Pair<Harness, () -> Long> {
        val db = testDb()
        val fileStore = OkioVaultLocalFileStore(tempRoot.resolve("vault_cache").absolutePath)
        val sourceResolver = LocalFileStoreRandomAccessSource(fileStore)
        val leaseRegistry = VaultLeaseRegistry()
        val crypto = LibsodiumCryptoEngine()
        val cipher = FramedSubchunkCipher(crypto)
        val keyring = VaultKeyringEngine(crypto)
        val auth =
            object : VaultAuthTokenPort {
                override fun currentUserId(): String = userId

                override fun currentAccessToken(): String = "jwt-contract"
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
        val remoteFolders = ConcurrentHashMap<String, RemoteFolderDto>()
        val remoteFiles = ConcurrentHashMap<String, RemoteFileDto>()
        val assetBlobs = ConcurrentHashMap<String, ByteArray>()
        val packChunks = ConcurrentHashMap<String, Pair<String, PackItemDescriptor>>()

        val metadata =
            object : VaultMetadataPort {
                override suspend fun fetchUserVaultKeys() = Result.success(storedKeys)

                override suspend fun upsertUserVaultKeys(record: UserVaultKeysRecord): Result<Unit> {
                    storedKeys = record
                    return Result.success(Unit)
                }

                override suspend fun ensureUserQuota(): Result<RemoteQuotaDto> {
                    val used = remoteFiles.values.filter { it.state != "DELETED" }.sumOf { it.sizeBytes }
                    val trash = remoteFiles.values.filter { it.state == "TRASHED" }.sumOf { it.sizeBytes }
                    val activeCount = remoteFiles.values.count { it.state == "ACTIVE" }
                    return Result.success(
                        RemoteQuotaDto(
                            userId = userId,
                            usedBytes = used,
                            trashBytes = trash,
                            fileCount = activeCount,
                            lastSyncSeq = 0L,
                        ),
                    )
                }

                override suspend fun fetchAllActiveAndTrashedFolders() = Result.success(remoteFolders.values.toList())

                override suspend fun fetchAllActiveAndTrashedFiles() = Result.success(remoteFiles.values.toList())

                override suspend fun fetchChunksForFile(
                    fileId: String,
                    version: Int,
                ): Result<List<RemoteChunkDto>> = Result.success(emptyList())

                override suspend fun fetchSyncLogSince(
                    afterSeq: Long,
                    limit: Int,
                ): Result<List<RemoteSyncLogDto>> = Result.success(emptyList())

                override suspend fun createFolder(
                    parentId: String?,
                    name: String,
                    colorHex: String?,
                ): Result<RemoteFolderDto> {
                    val id = "folder-${remoteFolders.size + 1}"
                    val dto =
                        RemoteFolderDto(
                            folderId = id,
                            userId = userId,
                            parentId = parentId,
                            name = name,
                            colorHex = colorHex,
                            createdAt = "2026-12-14T00:00:00Z",
                            updatedAt = "2026-12-14T00:00:00Z",
                        )
                    remoteFolders[id] = dto
                    return Result.success(dto)
                }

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

                override suspend fun trashFolderRecursive(folderId: String): Result<Unit> {
                    val folder = remoteFolders[folderId] ?: return Result.success(Unit)
                    remoteFolders[folderId] = folder.copy(state = "TRASHED", trashRootId = folderId)
                    remoteFiles.values.filter { it.folderId == folderId }.forEach { f ->
                        remoteFiles[f.fileId] = f.copy(state = "TRASHED", trashRootId = folderId)
                    }
                    return Result.success(Unit)
                }

                override suspend fun trashFiles(fileIds: List<String>): Result<Unit> {
                    fileIds.forEach { fid ->
                        remoteFiles[fid]?.let { f -> remoteFiles[fid] = f.copy(state = "TRASHED") }
                    }
                    return Result.success(Unit)
                }

                override suspend fun restoreItems(
                    folderIds: List<String>,
                    fileIds: List<String>,
                ): Result<Unit> {
                    folderIds.forEach { folderId ->
                        val f = remoteFolders[folderId] ?: return@forEach
                        val parentActive = f.parentId == null || remoteFolders[f.parentId]?.state == "ACTIVE"
                        val nextParent = if (parentActive) f.parentId else null
                        remoteFolders[folderId] = f.copy(parentId = nextParent, state = "ACTIVE", trashRootId = null)
                    }
                    fileIds.forEach { fileId ->
                        val f = remoteFiles[fileId] ?: return@forEach
                        val parentActive = f.folderId == null || remoteFolders[f.folderId]?.state == "ACTIVE"
                        val nextFolder = if (parentActive) f.folderId else null
                        remoteFiles[fileId] = f.copy(folderId = nextFolder, state = "ACTIVE", trashRootId = null)
                    }
                    return Result.success(Unit)
                }

                override suspend fun emptyTrash(): Result<Long> = Result.success(0L)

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
                ) = Result.failure<String>(UnsupportedOperationException())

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
                                mediaCategory = item.mediaCategory?.name ?: "OTHER",
                                chunkCount = 1,
                                wrappedDekB64 = item.wrappedDekB64 ?: "",
                                blake3Hex = item.blake3Hex ?: "",
                                state = "ACTIVE",
                                createdAt = "2026-12-14T00:00:00Z",
                                updatedAt = "2026-12-14T00:00:00Z",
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
                    val (assetId, item) = packChunks[fileId] ?: return Result.failure(VaultError.Network("Missing pack"))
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
                ) = Result.success(emptyMap<String, SignedChunkUrl>())

                override suspend fun downloadRangeBytes(
                    signedUrl: String,
                    packOffset: Long?,
                    storedSize: Int?,
                ): Result<ByteArray> {
                    val assetId = signedUrl.substringAfterLast('/')
                    val blob = assetBlobs[assetId] ?: return Result.failure(VaultError.Network("Missing asset"))
                    val off = (packOffset ?: 0L).toInt()
                    val len = storedSize ?: blob.size
                    return Result.success(blob.copyOfRange(off, off + len))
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
                ): ByteArray? = null
            }

        val caps = VaultCapabilities(supported = true, features = VaultFeature.entries.toSet())
        val sessionKeyHolder = VaultSessionKeyHolder(caps)
        val syncEngine = VaultDeltaSyncEngine(db, metadata, auth, SupabaseVaultMetadataClient.defaultJson)
        val catalog = VaultCatalogRepositoryImpl(db, auth, Dispatchers.Unconfined)
        val packBuilder = PackfileArenaBuilder(cipher, keyring, fileStore, sourceResolver)
        val chunkSlicer = ChunkSlicer(cipher, fileStore, sourceResolver)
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
                sourceResolver = sourceResolver,
                leaseRegistry = leaseRegistry,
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
                leaseRegistry = leaseRegistry,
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
                leaseRegistry = leaseRegistry,
                fileStore = fileStore,
                ioDispatcher = Dispatchers.Unconfined,
                monotonicNowMs = monoNow,
            )
        return Harness(
            tempRoot = tempRoot,
            db = db,
            fileStore = fileStore,
            leaseRegistry = leaseRegistry,
            remoteFolders = remoteFolders,
            remoteFiles = remoteFiles,
            api = api,
        ) to monoNow
    }

    @Test
    fun folderUploadRecreatesNestedStructureAndDeduplicatesNames() =
        runTest {
            val tempRoot = Files.createTempDirectory("vault-folder-upload-test").toFile()
            try {
                val (h, _) = buildHarnessWithClock(tempRoot)
                h.api.setupVaultPassphrase("correct-horse-battery").getOrThrow()

                val nested = tempRoot.resolve("trip/2026")
                nested.mkdirs()
                val nestedFile = nested.resolve("beach.txt")
                nestedFile.writeBytes("nested-beach".encodeToByteArray())
                val rootFile = tempRoot.resolve("trip/beach.txt")
                rootFile.writeBytes("root-beach".encodeToByteArray())
                val dupHandle = tempRoot.resolve("elsewhere.txt")
                dupHandle.writeBytes("duplicate-name".encodeToByteArray())

                val transferIds =
                    h.api
                        .enqueueSourceUploads(
                            sources =
                                listOf(
                                    VaultInputSource(
                                        platformHandle = nestedFile.absolutePath,
                                        displayName = "beach.txt",
                                        mimeType = "text/plain",
                                        sizeBytes = nestedFile.length(),
                                        relativePath = "2026/beach.txt",
                                    ),
                                    VaultInputSource(
                                        platformHandle = rootFile.absolutePath,
                                        displayName = "beach.txt",
                                        mimeType = "text/plain",
                                        sizeBytes = rootFile.length(),
                                        relativePath = "beach.txt",
                                    ),
                                    VaultInputSource(
                                        platformHandle = dupHandle.absolutePath,
                                        displayName = "beach.txt",
                                        mimeType = "text/plain",
                                        sizeBytes = dupHandle.length(),
                                        relativePath = "beach.txt",
                                    ),
                                ),
                            targetFolderId = null,
                        ).getOrThrow()
                assertEquals(3, transferIds.size)

                advanceUntilIdle()

                val yearFolder =
                    h.remoteFolders.values.single { it.name == "2026" && it.parentId == null }
                val rootItems = h.api.observeFolder(null).first()
                assertTrue(rootItems.filterIsInstance<VaultItem.File>().map { it.name }.contains("beach.txt"))
                assertTrue(rootItems.filterIsInstance<VaultItem.File>().map { it.name }.contains("beach (1).txt"))
                assertTrue(rootItems.filterIsInstance<VaultItem.Folder>().map { it.name }.contains("2026"))

                val nestedItems = h.api.observeFolder(yearFolder.folderId).first()
                assertEquals(listOf("beach.txt"), nestedItems.filterIsInstance<VaultItem.File>().map { it.name })
            } finally {
                tempRoot.deleteRecursively()
            }
        }
}