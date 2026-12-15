package com.streamify.vault.ui.model

import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.TransferDirection
import com.streamify.vault.api.TransferState
import com.streamify.vault.api.TransferStatus
import com.streamify.vault.api.VaultError
import com.streamify.vault.api.VaultFile
import com.streamify.vault.api.VaultFolder
import com.streamify.vault.api.VaultItem
import com.streamify.vault.api.VaultItemState
import com.streamify.vault.api.VaultQuotaSnapshot
import com.streamify.vault.api.VaultSort
import com.streamify.vault.api.VaultSyncStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VaultUiMappersTest {
    @Test
    fun folderMapsToUiItem() {
        val folder =
            VaultFolder(
                folderId = "f-1",
                parentId = null,
                name = "Trip 2026",
                colorHex = "#FBBC04",
                isStarred = true,
                state = VaultItemState.ACTIVE,
                createdAtEpochMs = 10L,
                updatedAtEpochMs = 20L,
            )

        val item = VaultItem.Folder(folder).toVaultUiItem()

        assertEquals("f-1", item.id)
        assertEquals("Trip 2026", item.name)
        assertTrue(item.isFolder)
        assertEquals(MediaCategory.OTHER, item.category)
        assertEquals(0L, item.sizeBytes)
        assertTrue(item.isStarred)
        assertEquals(10L, item.createdAtEpochMs)
        assertEquals(20L, item.updatedAtEpochMs)
        assertNull(item.thumbKey)
    }

    @Test
    fun trashedFileMapsTrashedAndOfflineFlags() {
        val file =
            VaultFile(
                fileId = "file-1",
                folderId = "f-1",
                name = "clip.mp4",
                sizeBytes = 42L,
                mimeType = "video/mp4",
                mediaCategory = MediaCategory.VIDEO,
                chunkCount = 1,
                blake3Hex = "abc123",
                state = VaultItemState.TRASHED,
                isOfflineCached = true,
                localThumbPath = "/tmp/thumb.webp",
                createdAtEpochMs = 1L,
                updatedAtEpochMs = 2L,
            )

        val item = VaultItem.File(file).toVaultUiItem()

        assertTrue(item.isTrashed)
        assertTrue(item.isOfflineCached)
        assertEquals(MediaCategory.VIDEO, item.category)
        assertEquals("file-1", item.thumbKey)
    }

    @Test
    fun quotaMapsUsedTotalOfflineTrash() {
        val snapshot =
            VaultQuotaSnapshot(
                usedBytes = 100L,
                quotaBytes = 1_000L,
                activeByCategoryBytes = mapOf(MediaCategory.VIDEO to 60L),
                trashedBytes = 10L,
                offlineCachedBytes = 25L,
            )

        val quota = snapshot.toVaultUiQuota()

        assertEquals(100L, quota.usedBytes)
        assertEquals(1_000L, quota.totalBytes)
        assertEquals(25L, quota.offlineBytes)
        assertEquals(10L, quota.trashBytes)
        assertEquals(60L, quota.byCategoryBytes[MediaCategory.VIDEO])
    }

    @Test
    fun syncStatusMapsToLabels() {
        assertNull(VaultSyncStatus.Idle.toVaultUiSyncLabel { "HH:mm" })
        assertEquals("Syncing Vault…", VaultSyncStatus.Syncing.toVaultUiSyncLabel { "HH:mm" })
        val syncedLabel =
            VaultSyncStatus
                .Synced(1L, 2L)
                .toVaultUiSyncLabel { "HH:mm" }
        assertEquals("Synced HH:mm", syncedLabel)
        val networkError = VaultError.Network("offline")
        val failedLabel =
            VaultSyncStatus
                .Failed(networkError)
                .toVaultUiSyncLabel { "HH:mm" }
        assertEquals("Sync failed: offline", failedLabel)
    }

    @Test
    fun transferMapsDirectionAndStatus() {
        val transfer =
            TransferState(
                transferId = "t-1",
                fileId = "file-1",
                fileName = "clip.mp4",
                direction = TransferDirection.DOWNLOAD,
                status = TransferStatus.RUNNING,
                bytesTransferred = 50L,
                totalBytes = 100L,
                completedChunks = 1,
                totalChunks = 2,
                errorMessage = null,
            )

        val ui = transfer.toVaultUiTransfer()

        assertTrue(!ui.isUpload)
        assertEquals(VaultUiTransferStatus.RUNNING, ui.status)
        assertEquals(50L, ui.bytesTransferred)
    }

    @Test
    fun sortRoundTrips() {
        VaultSort.entries.forEach { sort ->
            assertEquals(sort, sort.toVaultUiSort().toVaultSort())
        }
    }
}