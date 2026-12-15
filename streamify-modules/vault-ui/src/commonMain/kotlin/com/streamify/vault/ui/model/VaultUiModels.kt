package com.streamify.vault.ui.model

import com.streamify.vault.api.MediaCategory

/** Vault workspace sections, in rail order. */
enum class VaultUiSection {
    FILES,
    RECENT,
    STARRED,
    OFFLINE_READY,
    TRASH,
}

/**
 * Presentation item fed to grid/list cells. Deliberately decoupled from the engine's
 * `VaultFile`/`VaultFolder`: the phase-2 repository adapter maps engine rows onto
 * this shape so TeleDrive-derived components never see vault-storage types.
 */
data class VaultUiItem(
    val id: String,
    val name: String,
    val isFolder: Boolean,
    val category: MediaCategory,
    val sizeBytes: Long,
    val isStarred: Boolean = false,
    val isOfflineCached: Boolean = false,
    val isTrashed: Boolean = false,
    /** Cache key for [com.streamify.vault.ui.seam.VaultThumbnailProvider] (phase 2: versioned). */
    val thumbKey: String? = null,
)

data class VaultUiQuota(
    val usedBytes: Long,
    val totalBytes: Long,
    val byCategoryBytes: Map<MediaCategory, Long> = emptyMap(),
    val offlineBytes: Long = 0L,
    val trashBytes: Long = 0L,
)