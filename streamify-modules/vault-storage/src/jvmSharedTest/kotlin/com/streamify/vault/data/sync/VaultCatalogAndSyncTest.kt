package com.streamify.vault.data.sync

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.VaultItem
import com.streamify.vault.api.VaultSort
import com.streamify.vault.api.VaultSyncStatus
import com.streamify.vault.data.local.VaultCatalogRepositoryImpl
import com.streamify.vault.data.remote.RemoteChunkDto
import com.streamify.vault.data.remote.RemoteFileDto
import com.streamify.vault.data.remote.RemoteFolderDto
import com.streamify.vault.data.remote.RemoteQuotaDto
import com.streamify.vault.data.remote.RemoteSyncLogDto
import com.streamify.vault.data.remote.RemoteUploadReservationDto
import com.streamify.vault.data.remote.SupabaseVaultMetadataClient
import com.streamify.vault.data.remote.VaultMetadataPort
import com.streamify.vault.db.VaultDatabase
import com.streamify.vault.spi.UserVaultKeysRecord
import com.streamify.vault.spi.VaultAuthTokenPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class VaultCatalogAndSyncTest {
    private fun createInMemoryDb(): VaultDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        VaultDatabase.Schema.create(driver)
        return VaultDatabase(driver)
    }

    private fun authPort(userId: String = "u-1"): VaultAuthTokenPort =
        object : VaultAuthTokenPort {
            override fun currentUserId(): String = userId

            override fun currentAccessToken(): String = "tok-1"
        }

    @Test
    fun coldHydrationDeltaSyncFtsSearchAndTrashLifecycleWorkEndToEnd() =
        runTest {
            val db = createInMemoryDb()
            val auth = authPort("u-1")
            val json = SupabaseVaultMetadataClient.defaultJson

            val workFolder =
                RemoteFolderDto(
                    folderId = "fld-work",
                    userId = "u-1",
                    parentId = null,
                    name = "Work",
                    createdAt = "2026-12-14T10:00:00Z",
                    updatedAt = "2026-12-14T10:00:00Z",
                )
            val subFolder =
                RemoteFolderDto(
                    folderId = "fld-sub",
                    userId = "u-1",
                    parentId = "fld-work",
                    name = "Contracts",
                    createdAt = "2026-12-14T10:01:00Z",
                    updatedAt = "2026-12-14T10:01:00Z",
                )
            val songFile =
                RemoteFileDto(
                    fileId = "fil-song",
                    userId = "u-1",
                    folderId = null,
                    name = "summer-mix_2026.flac",
                    sizeBytes = 35_000_000L,
                    mimeType = "audio/flac",
                    mediaCategory = "AUDIO",
                    chunkCount = 1,
                    wrappedDekB64 = "dek1",
                    blake3Hex = "aa".repeat(32),
                    isStarred = true,
                    createdAt = "2026-12-14T10:02:00Z",
                    updatedAt = "2026-12-14T10:02:00Z",
                )
            val docFile =
                RemoteFileDto(
                    fileId = "fil-doc",
                    userId = "u-1",
                    folderId = "fld-sub",
                    name = "nda-signed.pdf",
                    sizeBytes = 250_000L,
                    mimeType = "application/pdf",
                    mediaCategory = "DOCUMENT",
                    chunkCount = 1,
                    wrappedDekB64 = "dek2",
                    blake3Hex = "bb".repeat(32),
                    createdAt = "2026-12-14T10:03:00Z",
                    updatedAt = "2026-12-14T10:03:00Z",
                )

            val syncLog = mutableListOf<RemoteSyncLogDto>()
            var currentQuota =
                RemoteQuotaDto(
                    userId = "u-1",
                    usedBytes = 35_250_000L,
                    inFlightBytes = 0L,
                    trashBytes = 0L,
                    quotaBytes = 107_374_182_400L,
                    fileCount = 2,
                    lastSyncSeq = 4L,
                )

            val fakeMetadata =
                object : VaultMetadataPort {
                    override suspend fun fetchUserVaultKeys(): Result<UserVaultKeysRecord?> = Result.success(null)

                    override suspend fun upsertUserVaultKeys(record: UserVaultKeysRecord) = Result.success(Unit)

                    override suspend fun ensureUserQuota() = Result.success(currentQuota)

                    override suspend fun fetchAllActiveAndTrashedFolders() = Result.success(listOf(workFolder, subFolder))

                    override suspend fun fetchAllActiveAndTrashedFiles() = Result.success(listOf(songFile, docFile))

                    override suspend fun fetchChunksForFile(
                        fileId: String,
                        version: Int,
                    ): Result<List<RemoteChunkDto>> = Result.success(emptyList())

                    override suspend fun fetchSyncLogSince(
                        afterSeq: Long,
                        limit: Int,
                    ) = Result.success(syncLog.filter { it.seq > afterSeq }.take(limit))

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

            val syncEngine = VaultDeltaSyncEngine(db, fakeMetadata, auth, json)
            val catalog = VaultCatalogRepositoryImpl(db, auth, Dispatchers.Unconfined)

            // 1. Cold hydration sync
            assertTrue(syncEngine.syncNow().isSuccess)
            val synced = assertIs<VaultSyncStatus.Synced>(syncEngine.syncStatus.value)
            assertEquals(4L, synced.lastSeq)

            val rootItems = catalog.observeFolder(folderId = null, sort = VaultSort.NAME_ASC).first()
            assertEquals(2, rootItems.size)
            assertIs<VaultItem.Folder>(rootItems[0])
            assertEquals("Work", rootItems[0].name)
            assertIs<VaultItem.File>(rootItems[1])
            assertEquals("summer-mix_2026.flac", rootItems[1].name)

            val quota = catalog.observeQuota().first()
            assertEquals(35_250_000L, quota.usedBytes)
            assertEquals(35_000_000L, quota.byCategoryBytes[MediaCategory.AUDIO])
            assertEquals(250_000L, quota.byCategoryBytes[MediaCategory.DOCUMENT])

            // 2. FTS5 search with hyphenated punctuation and category filter
            val audioHits = catalog.search("summer-mix", MediaCategory.AUDIO).first()
            assertEquals(listOf("fil-song"), audioHits.map { it.fileId })
            val wrongCatHits = catalog.search("summer-mix", MediaCategory.VIDEO).first()
            assertTrue(wrongCatHits.isEmpty())
            val pdfHits = catalog.search("nda-signed").first()
            assertEquals(listOf("fil-doc"), pdfHits.map { it.fileId })

            // 3. Apply incremental delta events simulating recursive folder trash on Work/
            val trashedWork =
                workFolder.copy(
                    state = "TRASHED",
                    trashRootId = "fld-work",
                    trashedAt = "2026-12-14T11:00:00Z",
                )
            val trashedSub =
                subFolder.copy(
                    state = "TRASHED",
                    trashRootId = "fld-work",
                    trashedAt = "2026-12-14T11:00:00Z",
                )
            val trashedDoc =
                docFile.copy(
                    state = "TRASHED",
                    trashRootId = "fld-work",
                    trashedAt = "2026-12-14T11:00:00Z",
                )
            syncLog +=
                listOf(
                    RemoteSyncLogDto("u-1", 5L, "FOLDER", "UPSERT", "fld-work", json.encodeToJsonElement(trashedWork)),
                    RemoteSyncLogDto("u-1", 6L, "FOLDER", "UPSERT", "fld-sub", json.encodeToJsonElement(trashedSub)),
                    RemoteSyncLogDto("u-1", 7L, "FILE", "UPSERT", "fil-doc", json.encodeToJsonElement(trashedDoc)),
                )
            currentQuota = currentQuota.copy(trashBytes = 250_000L, fileCount = 1, lastSyncSeq = 7L)

            assertTrue(syncEngine.syncNow().isSuccess)

            // Trashed Work/ must disappear from Root & trashed doc must disappear from FTS search
            val rootAfterTrash = catalog.observeFolder(folderId = null).first()
            assertEquals(listOf("summer-mix_2026.flac"), rootAfterTrash.map { it.name })
            assertTrue(catalog.search("nda-signed").first().isEmpty())

            // Trash view should show top-level Work/ folder without duplicating nested Contracts/ or nda-signed.pdf
            val trashItems = catalog.observeTrash().first()
            assertEquals(listOf("Work"), trashItems.map { it.name })

            // 4. Orphan-safe restore of nda-signed.pdf while Work/ stays trashed + Empty Trash of remaining Work/
            val restoredDoc =
                docFile.copy(
                    folderId = null,
                    state = "ACTIVE",
                    trashRootId = null,
                    trashedAt = null,
                    updatedAt = "2026-12-14T11:05:00Z",
                )
            syncLog +=
                listOf(
                    RemoteSyncLogDto("u-1", 8L, "FILE", "UPSERT", "fil-doc", json.encodeToJsonElement(restoredDoc)),
                    RemoteSyncLogDto("u-1", 9L, "FOLDER", "DELETE", "fld-sub", null),
                    RemoteSyncLogDto("u-1", 10L, "FOLDER", "DELETE", "fld-work", null),
                )
            currentQuota = currentQuota.copy(trashBytes = 0L, fileCount = 2, lastSyncSeq = 10L)

            assertTrue(syncEngine.syncNow().isSuccess)

            val restoredRoot = catalog.observeFolder(folderId = null).first()
            assertEquals(listOf("nda-signed.pdf", "summer-mix_2026.flac"), restoredRoot.map { it.name })
            assertEquals(listOf("fil-doc"), catalog.search("nda-signed").first().map { it.fileId })
            assertTrue(catalog.observeTrash().first().isEmpty())
            assertEquals(0L, catalog.observeQuota().first().trashBytes)
        }
}