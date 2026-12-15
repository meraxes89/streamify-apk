package com.streamify.vault.api

import kotlinx.serialization.Serializable

@Serializable
enum class MediaCategory {
    VIDEO,
    AUDIO,
    IMAGE,
    DOCUMENT,
    ARCHIVE,
    OTHER,
}

@Serializable
enum class VaultItemState {
    UPLOADING,
    ACTIVE,
    TRASHED,
    DELETED,
}

enum class VaultSort {
    NAME_ASC,
    NAME_DESC,
    MODIFIED_DESC,
    SIZE_DESC,
}

enum class VaultUnlockState {
    NOT_INITIALIZED,
    LOCKED,
    UNLOCKED,
    UNSUPPORTED,
}

@Serializable
data class VaultFolder(
    val folderId: String,
    val parentId: String?,
    val name: String,
    val colorHex: String? = null,
    val isStarred: Boolean = false,
    val state: VaultItemState = VaultItemState.ACTIVE,
    val trashedAtEpochMs: Long? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

@Serializable
data class VaultFile(
    val fileId: String,
    val folderId: String?,
    val name: String,
    val version: Int = 1,
    val sizeBytes: Long,
    val mimeType: String,
    val mediaCategory: MediaCategory,
    val cryptoVersion: Int = 1,
    val chunkSize: Int = 67_108_864,
    val chunkCount: Int,
    val frameSize: Int = 1_048_576,
    val blake3Hex: String,
    val isStarred: Boolean = false,
    val state: VaultItemState = VaultItemState.ACTIVE,
    val hasThumbnail: Boolean = false,
    val localThumbPath: String? = null,
    val localOfflinePath: String? = null,
    val isOfflineCached: Boolean = false,
    val lastOpenedAtEpochMs: Long? = null,
    val trashedAtEpochMs: Long? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

sealed interface VaultItem {
    val id: String
    val name: String
    val isStarred: Boolean
    val updatedAtEpochMs: Long

    data class Folder(
        val folder: VaultFolder,
    ) : VaultItem {
        override val id: String get() = folder.folderId
        override val name: String get() = folder.name
        override val isStarred: Boolean get() = folder.isStarred
        override val updatedAtEpochMs: Long get() = folder.updatedAtEpochMs
    }

    data class File(
        val file: VaultFile,
    ) : VaultItem {
        override val id: String get() = file.fileId
        override val name: String get() = file.name
        override val isStarred: Boolean get() = file.isStarred
        override val updatedAtEpochMs: Long get() = file.updatedAtEpochMs
    }
}

data class VaultQuotaBreakdown(
    val usedBytes: Long,
    val inFlightBytes: Long,
    val trashBytes: Long,
    val quotaBytes: Long,
    val fileCount: Int,
    val byCategoryBytes: Map<MediaCategory, Long> = emptyMap(),
) {
    val availableBytes: Long
        get() = (quotaBytes - usedBytes - inFlightBytes).coerceAtLeast(0L)
}

enum class TransferDirection {
    UPLOAD,
    DOWNLOAD,
}

enum class TransferStatus {
    QUEUED,
    RUNNING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED,
}

data class TransferState(
    val transferId: String,
    val fileId: String,
    val fileName: String,
    val direction: TransferDirection,
    val status: TransferStatus,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val completedChunks: Int,
    val totalChunks: Int,
    val errorMessage: String? = null,
)

data class InlinePreviewHandle(
    val fileId: String,
    val mimeType: String,
    val localPreviewPath: String,
    /** Original vault filename, so exports keep it instead of an opaque id. */
    val fileName: String = "",
)

@Serializable
data class VaultInputSource(
    val platformHandle: String,
    val displayName: String? = null,
    val mimeType: String? = null,
    val sizeBytes: Long? = null,
    val lastModifiedMs: Long? = null,
    /**
     * Path relative to a picked folder root ("sub/dir/file.bin"), set only by
     * folder picking/drag-and-drop. Null for flat multi-file picks. The upload
     * engine recreates this directory structure in the vault.
     */
    val relativePath: String? = null,
)

@Serializable
enum class VaultAutoLockPolicy(
    val backgroundTimeoutMs: Long?,
) {
    IMMEDIATE(0L),
    FIVE_MINUTES(5 * 60_000L),
    FIFTEEN_MINUTES(15 * 60_000L),
    UNTIL_APP_EXIT(null),
}

data class VaultQuotaSnapshot(
    val folderId: String? = null,
    val folderActiveBytes: Long = 0L,
    val activeByCategoryBytes: Map<MediaCategory, Long> = emptyMap(),
    val usedBytes: Long = 0L,
    val inFlightBytes: Long = 0L,
    val trashedBytes: Long = 0L,
    val freeBytes: Long = 0L,
    val quotaBytes: Long = 0L,
    val fileCount: Int = 0,
    val offlineCachedBytes: Long = 0L,
)

sealed interface RestoreOutcome {
    val itemId: String
    val isFolder: Boolean
    val originalPath: String
    val finalPath: String
    val finalName: String
    val renamedOnConflict: Boolean

    data class RestoredToOriginal(
        override val itemId: String,
        override val isFolder: Boolean,
        override val originalPath: String,
        override val finalPath: String,
        override val finalName: String,
        override val renamedOnConflict: Boolean = false,
    ) : RestoreOutcome

    data class RehomedToRoot(
        override val itemId: String,
        override val isFolder: Boolean,
        override val originalPath: String,
        override val finalPath: String,
        override val finalName: String,
        override val renamedOnConflict: Boolean = false,
    ) : RestoreOutcome
}