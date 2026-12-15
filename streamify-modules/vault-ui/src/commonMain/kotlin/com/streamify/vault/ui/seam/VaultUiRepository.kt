package com.streamify.vault.ui.seam

import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.model.VaultUiQuota
import com.streamify.vault.ui.model.VaultUiSection
import kotlinx.coroutines.flow.Flow

/**
 * Backend seam for the vault-ui module. Phase 1 ships only the fake implementation;
 * phase 2 implements this over the engine's `VaultApi` + SQLDelight catalog flows
 * in composeApp (list-based `Flow<List<…>>`, no Paging3 — see RFC-008 risks).
 */
interface VaultUiRepository {
    fun observeItems(section: VaultUiSection): Flow<List<VaultUiItem>>

    /** Null while loading (quota card renders its loading row). */
    fun observeQuota(): Flow<VaultUiQuota?>

    /** Human sync status line ("Synced 12:58" / failure), null when idle. */
    fun observeSyncLabel(): Flow<String?>

    suspend fun setStarred(
        itemId: String,
        isFolder: Boolean,
        starred: Boolean,
    )
}

/**
 * Thumbnail seam (phase 2: Coil fetcher serving decrypted bytes with a versioned
 * cache key, viewport-throttled). Returns null for "no thumbnail".
 */
interface VaultThumbnailProvider {
    suspend fun thumbnailBytes(item: VaultUiItem): ByteArray?
}