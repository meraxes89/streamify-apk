package com.streamify.vault.ui.fake

import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.VaultInputSource
import com.streamify.vault.api.VaultUnlockState
import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.model.VaultUiQuery
import com.streamify.vault.ui.model.VaultUiQuota
import com.streamify.vault.ui.model.VaultUiSection
import com.streamify.vault.ui.model.VaultUiSort
import com.streamify.vault.ui.model.VaultUiTransfer
import com.streamify.vault.ui.model.VaultUiTransferStatus
import com.streamify.vault.ui.seam.VaultThumbnailProvider
import com.streamify.vault.ui.seam.VaultUiRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * In-memory phase-1/2 repository with sample data. Exists so the transplanted shell
 * renders and tests run before/alongside the real `VaultApi` adapter (phase 2.1);
 * NOT bound in production DI (composeApp binds the adapter behind the flag).
 */
class FakeVaultUiRepository : VaultUiRepository {
    val setStarredCalls = mutableListOf<Triple<String, Boolean, Boolean>>()
    val trashedCalls = mutableListOf<Pair<List<String>, List<String>>>()
    val restoredCalls = mutableListOf<Pair<List<String>, List<String>>>()
    val downloadCalls = mutableListOf<List<String>>()
    val evictCalls = mutableListOf<List<String>>()
    val movedCalls = mutableListOf<Triple<List<String>, List<String>, String?>>()
    val transferControlCalls = mutableListOf<String>()
    val exportCalls = mutableListOf<Pair<String, String>>()

    private val itemsBySection =
        MutableStateFlow<Map<VaultUiSection, List<VaultUiItem>>>(sampleItems())
    private val transfersFlow = MutableStateFlow(sampleTransfers())

    /** Tests flip this to exercise lock clearing (Slice B1). */
    val unlockStateFlow = MutableStateFlow(VaultUnlockState.UNLOCKED)

    override fun observeUnlockState(): Flow<VaultUnlockState> = unlockStateFlow

    override fun observeItems(query: VaultUiQuery): Flow<List<VaultUiItem>> =
        itemsBySection.map { sections ->
            if (query.searchText.isNotBlank() && query.section != VaultUiSection.TRASH) {
                // Global file search (mirrors adapter): all non-trash files,
                // sorted per query.sort via the FILES branch of applyQuery.
                val allFiles =
                    sections
                        .filterKeys { it != VaultUiSection.TRASH }
                        .values
                        .flatten()
                        .distinctBy { it.id }
                        .filter { file ->
                            !file.isFolder &&
                                (query.section != VaultUiSection.OFFLINE_READY || file.isOfflineCached)
                        }
                applyQuery(allFiles, query.copy(section = VaultUiSection.FILES))
            } else {
                applyQuery(sections[query.section].orEmpty(), query)
            }
        }

    override fun observeFolders(): Flow<List<VaultUiItem>> =
        itemsBySection.map { sections ->
            sections[VaultUiSection.FILES].orEmpty().filter { it.isFolder }
        }

    override fun observeQuota(): Flow<VaultUiQuota?> = flowOf(sampleQuota())

    override fun observeSyncLabel(): Flow<String?> = flowOf("Synced 12:58")

    override fun observeTransfers(): Flow<List<VaultUiTransfer>> = transfersFlow

    override suspend fun setStarred(
        itemId: String,
        isFolder: Boolean,
        starred: Boolean,
    ) {
        setStarredCalls += Triple(itemId, isFolder, starred)
        updateAllItems { item -> if (item.id == itemId) item.copy(isStarred = starred) else item }
    }

    override suspend fun moveToTrash(
        folderIds: List<String>,
        fileIds: List<String>,
    ) {
        trashedCalls += folderIds to fileIds
        val ids = (folderIds + fileIds).toSet()
        val trashed = mutableListOf<VaultUiItem>()
        updateSections { section, items ->
            val (moved, kept) =
                items.partition { it.id in ids && section != VaultUiSection.TRASH }
            trashed += moved.map { it.copy(isTrashed = true) }
            kept
        }
        if (trashed.isNotEmpty()) {
            itemsBySection.value =
                itemsBySection.value.toMutableMap().apply {
                    this[VaultUiSection.TRASH] = (this[VaultUiSection.TRASH].orEmpty() + trashed)
                }
        }
    }

    override suspend fun restoreFromTrash(
        folderIds: List<String>,
        fileIds: List<String>,
    ) {
        restoredCalls += folderIds to fileIds
        val ids = (folderIds + fileIds).toSet()
        var restored: List<VaultUiItem> = emptyList()
        updateSections { section, items ->
            if (section == VaultUiSection.TRASH) {
                val (moved, kept) = items.partition { it.id in ids }
                restored = moved.map { it.copy(isTrashed = false) }
                kept
            } else {
                items
            }
        }
        if (restored.isNotEmpty()) {
            itemsBySection.value =
                itemsBySection.value.toMutableMap().apply {
                    this[VaultUiSection.FILES] = (this[VaultUiSection.FILES].orEmpty() + restored)
                }
        }
    }

    override suspend fun enqueueDownloads(fileIds: List<String>) {
        downloadCalls += fileIds
        val ids = fileIds.toSet()
        updateAllItems { item -> if (item.id in ids) item.copy(isOfflineCached = true) else item }
    }

    override suspend fun evictOfflineCopy(fileIds: List<String>) {
        evictCalls += fileIds
        val ids = fileIds.toSet()
        updateAllItems { item -> if (item.id in ids) item.copy(isOfflineCached = false) else item }
    }

    override suspend fun moveItems(
        folderIds: List<String>,
        fileIds: List<String>,
        targetFolderId: String?,
    ) {
        movedCalls += Triple(folderIds, fileIds, targetFolderId)
    }

    override suspend fun pauseTransfer(transferId: String) {
        transferControlCalls += "pause:$transferId"
        setTransferStatus(transferId, VaultUiTransferStatus.PAUSED)
    }

    override suspend fun resumeTransfer(transferId: String) {
        transferControlCalls += "resume:$transferId"
        setTransferStatus(transferId, VaultUiTransferStatus.RUNNING)
    }

    override suspend fun cancelTransfer(transferId: String) {
        transferControlCalls += "cancel:$transferId"
        setTransferStatus(transferId, VaultUiTransferStatus.CANCELLED)
    }

    private fun setTransferStatus(
        transferId: String,
        status: VaultUiTransferStatus,
    ) {
        transfersFlow.value =
            transfersFlow.value.map { transfer ->
                if (transfer.transferId == transferId) transfer.copy(status = status) else transfer
            }
    }

    override suspend fun exportFile(
        fileId: String,
        destination: String,
    ): Result<Unit> {
        exportCalls += fileId to destination
        return Result.success(Unit)
    }

    val importedSources = mutableListOf<Pair<List<VaultInputSource>, String?>>()
    val createdFolderCalls = mutableListOf<Pair<String, String?>>()
    val renamedCalls = mutableListOf<Triple<String, Boolean, String>>()
    var emptyTrashCalls = 0

    override suspend fun importSources(
        sources: List<VaultInputSource>,
        targetFolderId: String?,
    ) {
        importedSources += sources to targetFolderId
    }

    override suspend fun createFolder(
        name: String,
        parentId: String?,
    ) {
        createdFolderCalls += name to parentId
        val folder =
            VaultUiItem(
                id = "folder-created-${createdFolderCalls.size}",
                name = name,
                isFolder = true,
                category = MediaCategory.OTHER,
                sizeBytes = 0L,
                parentId = parentId,
            )
        itemsBySection.value =
            itemsBySection.value.toMutableMap().apply {
                this[VaultUiSection.FILES] = (this[VaultUiSection.FILES].orEmpty() + folder)
            }
    }

    override suspend fun renameItem(
        itemId: String,
        isFolder: Boolean,
        newName: String,
    ) {
        renamedCalls += Triple(itemId, isFolder, newName)
        updateAllItems { item -> if (item.id == itemId) item.copy(name = newName) else item }
    }

    override suspend fun emptyTrash() {
        emptyTrashCalls++
        itemsBySection.value =
            itemsBySection.value.toMutableMap().apply {
                this[VaultUiSection.TRASH] = emptyList()
            }
    }

    private fun updateAllItems(transform: (VaultUiItem) -> VaultUiItem) {
        updateSections { _, items -> items.map(transform) }
    }

    private fun updateSections(transform: (VaultUiSection, List<VaultUiItem>) -> List<VaultUiItem>) {
        itemsBySection.value =
            itemsBySection.value.entries.associate { (section, items) -> section to transform(section, items) }
    }

    private fun applyQuery(
        items: List<VaultUiItem>,
        query: VaultUiQuery,
    ): List<VaultUiItem> {
        val searched =
            if (query.searchText.isBlank()) {
                items
            } else {
                items.filter { it.name.contains(query.searchText, ignoreCase = true) }
            }
        val categorized =
            if (query.category == null) {
                searched
            } else {
                searched.filter { it.isFolder || it.category == query.category }
            }
        // Mirrors the production adapter: the user sort applies in FILES only
        // (engine sections keep their own order — recency, etc.); folders-first
        // is a stable partition over the result in every section.
        val sorted =
            if (query.section != VaultUiSection.FILES) {
                categorized
            } else {
                when (query.sort) {
                    VaultUiSort.NAME_ASC -> categorized.sortedBy { it.name.lowercase() }
                    VaultUiSort.NAME_DESC -> categorized.sortedByDescending { it.name.lowercase() }
                    VaultUiSort.MODIFIED_DESC -> categorized.sortedByDescending { it.updatedAtEpochMs }
                    VaultUiSort.SIZE_DESC -> categorized.sortedByDescending { it.sizeBytes }
                }
            }
        return sorted.sortedByDescending { it.isFolder }
    }

    private fun sampleItems(): Map<VaultUiSection, List<VaultUiItem>> {
        val trip =
            VaultUiItem("folder-trip", "Trip 2026", true, MediaCategory.OTHER, 0L)
        val beach =
            VaultUiItem(
                "file-beach",
                "2026-07-18 beach.mp4",
                false,
                MediaCategory.VIDEO,
                5_500_000L,
                isStarred = true,
                createdAtEpochMs = 300L,
                updatedAtEpochMs = 300L,
                thumbKey = "file-beach",
            )
        val road =
            VaultUiItem(
                "file-road",
                "2026-07-18 road.mp4",
                false,
                MediaCategory.VIDEO,
                4_300_000L,
                isOfflineCached = true,
                createdAtEpochMs = 200L,
                updatedAtEpochMs = 200L,
                thumbKey = "file-road",
            )
        val notes =
            VaultUiItem(
                "file-notes",
                "packing-list.txt",
                false,
                MediaCategory.DOCUMENT,
                8_192L,
                createdAtEpochMs = 100L,
                updatedAtEpochMs = 100L,
            )
        val archive =
            VaultUiItem(
                "file-archive",
                "photos-2025.zip",
                false,
                MediaCategory.ARCHIVE,
                640_000_000L,
                createdAtEpochMs = 50L,
                updatedAtEpochMs = 50L,
            )
        val song =
            VaultUiItem(
                "file-song",
                "drive-ambient.flac",
                false,
                MediaCategory.AUDIO,
                31_000_000L,
                isOfflineCached = true,
                createdAtEpochMs = 400L,
                updatedAtEpochMs = 400L,
            )
        val trashed =
            VaultUiItem(
                "file-old",
                "old-clip.mp4",
                false,
                MediaCategory.VIDEO,
                3_900_000L,
                isTrashed = true,
                createdAtEpochMs = 10L,
                updatedAtEpochMs = 10L,
            )
        return mapOf(
            VaultUiSection.FILES to listOf(trip, beach, road, notes, archive, song),
            VaultUiSection.RECENT to listOf(song, beach, road, notes),
            VaultUiSection.STARRED to listOf(beach),
            VaultUiSection.OFFLINE_READY to listOf(road, song),
            VaultUiSection.TRASH to listOf(trashed),
        )
    }

    private fun sampleTransfers(): List<VaultUiTransfer> =
        listOf(
            VaultUiTransfer(
                transferId = "t-upload",
                fileId = "file-archive",
                fileName = "photos-2025.zip",
                isUpload = true,
                status = VaultUiTransferStatus.RUNNING,
                bytesTransferred = 256_000_000L,
                totalBytes = 640_000_000L,
            ),
            VaultUiTransfer(
                transferId = "t-download",
                fileId = "file-song",
                fileName = "drive-ambient.flac",
                isUpload = false,
                status = VaultUiTransferStatus.PAUSED,
                bytesTransferred = 10_000_000L,
                totalBytes = 31_000_000L,
            ),
            VaultUiTransfer(
                transferId = "t-failed",
                fileId = "file-beach",
                fileName = "2026-07-18 beach.mp4",
                isUpload = false,
                status = VaultUiTransferStatus.FAILED,
                bytesTransferred = 1_000_000L,
                totalBytes = 5_500_000L,
                errorMessage = "Network unavailable",
            ),
        )

    private fun sampleQuota() =
        VaultUiQuota(
            usedBytes = 676_000_000L,
            totalBytes = 100_000_000_000L,
            byCategoryBytes =
                mapOf(
                    MediaCategory.VIDEO to 9_800_000L,
                    MediaCategory.AUDIO to 31_000_000L,
                    MediaCategory.ARCHIVE to 640_000_000L,
                    MediaCategory.DOCUMENT to 8_192L,
                ),
            offlineBytes = 35_300_000L,
            trashBytes = 3_900_000L,
        )
}

/** Phase-1 stub: no thumbnails yet (cells render tonal monogram placeholders). */
class FakeVaultThumbnailProvider : VaultThumbnailProvider {
    override suspend fun thumbnailBytes(item: VaultUiItem): ByteArray? = null
}