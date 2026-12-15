package com.streamify.vault.ui.model

import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.TransferDirection
import com.streamify.vault.api.TransferState
import com.streamify.vault.api.TransferStatus
import com.streamify.vault.api.VaultItem
import com.streamify.vault.api.VaultItemState
import com.streamify.vault.api.VaultQuotaSnapshot
import com.streamify.vault.api.VaultSort
import com.streamify.vault.api.VaultSyncStatus

/** Pure engine → presentation mappings (unit-tested in `VaultUiMappersTest`). */
fun VaultItem.toVaultUiItem(): VaultUiItem =
    when (this) {
        is VaultItem.Folder -> {
            VaultUiItem(
                id = folder.folderId,
                name = folder.name,
                isFolder = true,
                category = MediaCategory.OTHER,
                sizeBytes = 0L,
                isStarred = folder.isStarred,
                isTrashed = folder.state == VaultItemState.TRASHED,
                createdAtEpochMs = folder.createdAtEpochMs,
                updatedAtEpochMs = folder.updatedAtEpochMs,
                parentId = folder.parentId,
            )
        }
        is VaultItem.File -> {
            VaultUiItem(
                id = file.fileId,
                name = file.name,
                isFolder = false,
                category = file.mediaCategory,
                sizeBytes = file.sizeBytes,
                mimeType = file.mimeType,
                isStarred = file.isStarred,
                isOfflineCached = file.isOfflineCached,
                isTrashed = file.state == VaultItemState.TRASHED,
                createdAtEpochMs = file.createdAtEpochMs,
                updatedAtEpochMs = file.updatedAtEpochMs,
                // Request thumbnails only for files the engine says have one —
                // docs/archives previously triggered a hydrate+scan per cell.
                thumbKey = if (file.hasThumbnail || file.localThumbPath != null) file.fileId else null,
                localThumbPath = file.localThumbPath,
                parentId = file.folderId,
            )
        }
    }

fun VaultQuotaSnapshot.toVaultUiQuota(): VaultUiQuota =
    VaultUiQuota(
        usedBytes = usedBytes,
        totalBytes = quotaBytes,
        byCategoryBytes = activeByCategoryBytes,
        offlineBytes = offlineCachedBytes,
        trashBytes = trashedBytes,
    )

/** Idle renders nothing (null); the host's sync row mirrors the old UI's live region copy. */
fun VaultSyncStatus.toVaultUiSyncLabel(formatTime: (Long) -> String): String? =
    when (this) {
        VaultSyncStatus.Idle -> null
        VaultSyncStatus.Syncing -> "Syncing Vault…"
        is VaultSyncStatus.Synced -> "Synced ${formatTime(syncedAtEpochMs)}"
        is VaultSyncStatus.Failed -> "Sync failed: ${error.message}"
    }

fun TransferState.toVaultUiTransfer(): VaultUiTransfer =
    VaultUiTransfer(
        transferId = transferId,
        fileId = fileId,
        fileName = fileName,
        isUpload = direction == TransferDirection.UPLOAD,
        status =
            when (status) {
                TransferStatus.QUEUED -> VaultUiTransferStatus.QUEUED
                TransferStatus.RUNNING -> VaultUiTransferStatus.RUNNING
                TransferStatus.PAUSED -> VaultUiTransferStatus.PAUSED
                TransferStatus.COMPLETED -> VaultUiTransferStatus.COMPLETED
                TransferStatus.FAILED -> VaultUiTransferStatus.FAILED
                TransferStatus.CANCELLED -> VaultUiTransferStatus.CANCELLED
            },
        bytesTransferred = bytesTransferred,
        totalBytes = totalBytes,
        errorMessage = errorMessage,
    )

fun VaultSort.toVaultUiSort(): VaultUiSort =
    when (this) {
        VaultSort.NAME_ASC -> VaultUiSort.NAME_ASC
        VaultSort.NAME_DESC -> VaultUiSort.NAME_DESC
        VaultSort.MODIFIED_DESC -> VaultUiSort.MODIFIED_DESC
        VaultSort.SIZE_DESC -> VaultUiSort.SIZE_DESC
    }

fun VaultUiSort.toVaultSort(): VaultSort =
    when (this) {
        VaultUiSort.NAME_ASC -> VaultSort.NAME_ASC
        VaultUiSort.NAME_DESC -> VaultSort.NAME_DESC
        VaultUiSort.MODIFIED_DESC -> VaultSort.MODIFIED_DESC
        VaultUiSort.SIZE_DESC -> VaultSort.SIZE_DESC
    }