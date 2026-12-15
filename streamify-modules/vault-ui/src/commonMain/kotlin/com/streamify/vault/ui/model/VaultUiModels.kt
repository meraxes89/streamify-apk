package com.streamify.vault.ui.model

import androidx.compose.runtime.Immutable
import com.streamify.vault.api.MediaCategory

/** Vault workspace sections, in rail order. */
enum class VaultUiSection {
    FILES,
    RECENT,
    STARRED,
    OFFLINE_READY,
    TRASH,
}

/** Mirrors the engine's `VaultSort` values for the seam layer. */
enum class VaultUiSort {
    NAME_ASC,
    NAME_DESC,
    MODIFIED_DESC,
    SIZE_DESC,
}

/**
 * One-shot browse query handed to [com.streamify.vault.ui.seam.VaultUiRepository]:
 * section + optional folder scope + text/category filters + sort. The adapter
 * decides how each field maps onto engine flows (phase 2.1).
 */
data class VaultUiQuery(
    val section: VaultUiSection = VaultUiSection.FILES,
    val folderId: String? = null,
    val searchText: String = "",
    val category: MediaCategory? = null,
    val sort: VaultUiSort = VaultUiSort.NAME_ASC,
)

/**
 * Presentation item fed to grid/list cells. Deliberately decoupled from the engine's
 * `VaultFile`/`VaultFolder`: the composeApp adapter maps engine rows onto this
 * shape so TeleDrive-derived components never see vault-storage types.
 * All-stable fields, so cells can skip recomposition when the instance is unchanged.
 */
@Immutable
data class VaultUiItem(
    val id: String,
    val name: String,
    val isFolder: Boolean,
    val category: MediaCategory,
    val sizeBytes: Long,
    val mimeType: String = "application/octet-stream",
    val isStarred: Boolean = false,
    val isOfflineCached: Boolean = false,
    val isTrashed: Boolean = false,
    val createdAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L,
    /** Cache key for [com.streamify.vault.ui.seam.VaultThumbnailProvider] (phase 2: versioned). */
    val thumbKey: String? = null,
    /** Local decrypted thumbnail path once hydrated (adapter-filled; null = monogram cell). */
    val localThumbPath: String? = null,
    /**
     * Containing folder id (folder's own parent, file's folder); null at root.
     * Drives breadcrumb-stack construction and move-picker descendant exclusion.
     */
    val parentId: String? = null,
)

data class VaultUiQuota(
    val usedBytes: Long,
    val totalBytes: Long,
    val byCategoryBytes: Map<MediaCategory, Long> = emptyMap(),
    val offlineBytes: Long = 0L,
    val trashBytes: Long = 0L,
)

enum class VaultUiTransferStatus {
    QUEUED,
    RUNNING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED,
}

@Immutable
data class VaultUiTransfer(
    val transferId: String,
    val fileId: String,
    val fileName: String,
    val isUpload: Boolean,
    val status: VaultUiTransferStatus,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val errorMessage: String? = null,
)