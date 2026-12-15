package com.streamify.vault.ui.fake

import com.streamify.vault.api.MediaCategory
import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.model.VaultUiQuota
import com.streamify.vault.ui.model.VaultUiSection
import com.streamify.vault.ui.seam.VaultThumbnailProvider
import com.streamify.vault.ui.seam.VaultUiRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * In-memory phase-1 repository with sample data. Exists so the transplanted shell
 * renders and tests run before the real `VaultApi` adapter lands (phase 2);
 * NOT bound in production DI.
 */
class FakeVaultUiRepository : VaultUiRepository {
    val setStarredCalls = mutableListOf<Triple<String, Boolean, Boolean>>()

    private val itemsBySection =
        MutableStateFlow<Map<VaultUiSection, List<VaultUiItem>>>(sampleItems())

    override fun observeItems(section: VaultUiSection): Flow<List<VaultUiItem>> =
        itemsBySection.map { it[section].orEmpty() }

    override fun observeQuota(): Flow<VaultUiQuota?> = flowOf(sampleQuota())

    override fun observeSyncLabel(): Flow<String?> = flowOf("Synced 12:58")

    override suspend fun setStarred(
        itemId: String,
        isFolder: Boolean,
        starred: Boolean,
    ) {
        setStarredCalls += Triple(itemId, isFolder, starred)
        itemsBySection.value =
            itemsBySection.value.mapValues { (_, items) ->
                items.map { item ->
                    if (item.id == itemId) item.copy(isStarred = starred) else item
                }
            }
    }

    private fun sampleItems(): Map<VaultUiSection, List<VaultUiItem>> {
        val trip =
            VaultUiItem("folder-trip", "Trip 2026", true, MediaCategory.OTHER, 0L, thumbKey = null)
        val beach =
            VaultUiItem("file-beach", "2026-07-18 beach.mp4", false, MediaCategory.VIDEO, 5_500_000L, isStarred = true)
        val road =
            VaultUiItem("file-road", "2026-07-18 road.mp4", false, MediaCategory.VIDEO, 4_300_000L, isOfflineCached = true)
        val notes =
            VaultUiItem("file-notes", "packing-list.txt", false, MediaCategory.DOCUMENT, 8_192L)
        val archive =
            VaultUiItem("file-archive", "photos-2025.zip", false, MediaCategory.ARCHIVE, 640_000_000L)
        val song =
            VaultUiItem("file-song", "drive-ambient.flac", false, MediaCategory.AUDIO, 31_000_000L, isOfflineCached = true)
        val trashed =
            VaultUiItem("file-old", "old-clip.mp4", false, MediaCategory.VIDEO, 3_900_000L, isTrashed = true)
        return mapOf(
            VaultUiSection.FILES to listOf(trip, beach, road, notes, archive, song),
            VaultUiSection.RECENT to listOf(road, beach, notes),
            VaultUiSection.STARRED to listOf(beach),
            VaultUiSection.OFFLINE_READY to listOf(road, song),
            VaultUiSection.TRASH to listOf(trashed),
        )
    }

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