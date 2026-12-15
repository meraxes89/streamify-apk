package com.streamify.vault.data.remote

import com.streamify.vault.api.MediaCategory
import com.streamify.vault.spi.UserVaultKeysRecord
import kotlinx.serialization.json.JsonElement

/**
 * Pure relational metadata and RPC port against Supabase Postgres (`S28`).
 * Abstracts PostgREST / RPC transport so sync and domain tests run offline with fakes or `MockEngine`.
 */
interface VaultMetadataPort {
    suspend fun fetchUserVaultKeys(): Result<UserVaultKeysRecord?>

    suspend fun upsertUserVaultKeys(record: UserVaultKeysRecord): Result<Unit>

    suspend fun ensureUserQuota(): Result<RemoteQuotaDto>

    suspend fun fetchAllActiveAndTrashedFolders(): Result<List<RemoteFolderDto>>

    suspend fun fetchAllActiveAndTrashedFiles(): Result<List<RemoteFileDto>>

    suspend fun fetchChunksForFile(
        fileId: String,
        version: Int,
    ): Result<List<RemoteChunkDto>>

    suspend fun fetchSyncLogSince(
        afterSeq: Long,
        limit: Int = 500,
    ): Result<List<RemoteSyncLogDto>>

    suspend fun createFolder(
        parentId: String?,
        name: String,
        colorHex: String? = null,
    ): Result<RemoteFolderDto>

    suspend fun renameItem(
        id: String,
        isFolder: Boolean,
        newName: String,
    ): Result<Unit>

    suspend fun setStarred(
        id: String,
        isFolder: Boolean,
        starred: Boolean,
    ): Result<Unit>

    suspend fun moveItems(
        folderIds: List<String>,
        fileIds: List<String>,
        targetFolderId: String?,
    ): Result<Unit>

    suspend fun touchFileOpened(fileId: String): Result<Unit>

    suspend fun trashFolderRecursive(folderId: String): Result<Unit>

    suspend fun trashFiles(fileIds: List<String>): Result<Unit>

    suspend fun restoreItems(
        folderIds: List<String>,
        fileIds: List<String>,
    ): Result<Unit>

    suspend fun emptyTrash(): Result<Long>

    suspend fun reserveVaultUpload(
        folderId: String?,
        name: String,
        sizeBytes: Long,
        mimeType: String,
        mediaCategory: MediaCategory,
        chunkSize: Int,
        chunkCount: Int,
        frameSize: Int,
        wrappedDekB64: String,
        blake3Hex: String = "",
        mediaMeta: JsonElement? = null,
        fileId: String? = null,
    ): Result<RemoteUploadReservationDto>

    suspend fun commitVaultFile(
        fileId: String,
        thumbReleasePk: Long? = null,
        thumbAssetId: String? = null,
        thumbPackOffset: Long? = null,
        thumbStoredSize: Int? = null,
        blake3Hex: String? = null,
    ): Result<RemoteFileDto>

    suspend fun abortVaultUpload(
        fileId: String,
        uploadedAssets: List<RemoteOrphanAssetDto> = emptyList(),
    ): Result<Boolean>
}