package com.streamify.vault.data.remote

import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.VaultFile
import com.streamify.vault.api.VaultFolder
import com.streamify.vault.api.VaultItemState
import com.streamify.vault.spi.UserVaultKeysRecord
import kotlinx.datetime.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
data class RemoteKdfParamsDto(
    val alg: String = "argon2id",
    val m: Int = 65_536,
    val t: Int = 3,
    val p: Int = 2,
)

@Serializable
data class RemoteUserVaultKeysDto(
    @SerialName("user_id") val userId: String,
    @SerialName("kdf_salt_b64") val kdfSaltB64: String,
    @SerialName("kdf_params_json") val kdfParamsJson: RemoteKdfParamsDto,
    @SerialName("wrapped_umk_passphrase") val wrappedUmkPassphrase: String,
    @SerialName("wrapped_umk_recovery") val wrappedUmkRecovery: String,
    @SerialName("key_version") val keyVersion: Int = 1,
) {
    fun toDomain(): UserVaultKeysRecord =
        UserVaultKeysRecord(
            userId = userId,
            kdfSaltB64 = kdfSaltB64,
            kdfMemLimit = kdfParamsJson.m,
            kdfOpsLimit = kdfParamsJson.t,
            kdfParallelism = kdfParamsJson.p,
            wrappedUmkPassphrase = wrappedUmkPassphrase,
            wrappedUmkRecovery = wrappedUmkRecovery,
            keyVersion = keyVersion,
        )

    companion object {
        fun fromDomain(record: UserVaultKeysRecord): RemoteUserVaultKeysDto =
            RemoteUserVaultKeysDto(
                userId = record.userId,
                kdfSaltB64 = record.kdfSaltB64,
                kdfParamsJson =
                    RemoteKdfParamsDto(
                        alg = "argon2id",
                        m = record.kdfMemLimit,
                        t = record.kdfOpsLimit,
                        p = record.kdfParallelism,
                    ),
                wrappedUmkPassphrase = record.wrappedUmkPassphrase,
                wrappedUmkRecovery = record.wrappedUmkRecovery,
                keyVersion = record.keyVersion,
            )
    }
}

@Serializable
data class RemoteQuotaDto(
    @SerialName("user_id") val userId: String,
    @SerialName("used_bytes") val usedBytes: Long = 0L,
    @SerialName("in_flight_bytes") val inFlightBytes: Long = 0L,
    @SerialName("trash_bytes") val trashBytes: Long = 0L,
    @SerialName("quota_bytes") val quotaBytes: Long = 107_374_182_400L,
    @SerialName("file_count") val fileCount: Int = 0,
    @SerialName("last_sync_seq") val lastSyncSeq: Long = 0L,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class RemoteFolderDto(
    @SerialName("folder_id") val folderId: String,
    @SerialName("user_id") val userId: String,
    @SerialName("parent_id") val parentId: String? = null,
    val name: String,
    @SerialName("color_hex") val colorHex: String? = null,
    @SerialName("is_starred") val isStarred: Boolean = false,
    val state: String = "ACTIVE",
    @SerialName("trash_root_id") val trashRootId: String? = null,
    @SerialName("trashed_at") val trashedAt: String? = null,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
) {
    fun toDomain(): VaultFolder =
        VaultFolder(
            folderId = folderId,
            parentId = parentId,
            name = name,
            colorHex = colorHex,
            isStarred = isStarred,
            state = parseVaultState(state),
            trashedAtEpochMs = parseTimestampMs(trashedAt),
            createdAtEpochMs = parseTimestampMs(createdAt) ?: 0L,
            updatedAtEpochMs = parseTimestampMs(updatedAt) ?: 0L,
        )
}

@Serializable
data class RemoteFileDto(
    @SerialName("file_id") val fileId: String,
    @SerialName("user_id") val userId: String,
    @SerialName("folder_id") val folderId: String? = null,
    val name: String,
    val version: Int = 1,
    @SerialName("size_bytes") val sizeBytes: Long,
    @SerialName("mime_type") val mimeType: String,
    @SerialName("media_category") val mediaCategory: String,
    @SerialName("crypto_version") val cryptoVersion: Int = 1,
    @SerialName("chunk_size") val chunkSize: Int = 67_108_864,
    @SerialName("chunk_count") val chunkCount: Int,
    @SerialName("frame_size") val frameSize: Int = 1_048_576,
    @SerialName("wrapped_dek_b64") val wrappedDekB64: String,
    @SerialName("thumb_release_pk") val thumbReleasePk: Long? = null,
    @SerialName("thumb_asset_id") val thumbAssetId: String? = null,
    @SerialName("thumb_pack_offset") val thumbPackOffset: Long? = null,
    @SerialName("thumb_stored_size") val thumbStoredSize: Int? = null,
    @SerialName("blake3_hex") val blake3Hex: String,
    @SerialName("is_starred") val isStarred: Boolean = false,
    @SerialName("last_opened_at") val lastOpenedAt: String? = null,
    val state: String = "ACTIVE",
    @SerialName("trash_root_id") val trashRootId: String? = null,
    @SerialName("trashed_at") val trashedAt: String? = null,
    @SerialName("upload_expires_at") val uploadExpiresAt: String? = null,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
) {
    fun toDomain(
        localThumbPath: String? = null,
        localOfflinePath: String? = null,
        isOfflineCached: Boolean = false,
    ): VaultFile =
        VaultFile(
            fileId = fileId,
            folderId = folderId,
            name = name,
            version = version,
            sizeBytes = sizeBytes,
            mimeType = mimeType,
            mediaCategory = parseMediaCategory(mediaCategory),
            cryptoVersion = cryptoVersion,
            chunkSize = chunkSize,
            chunkCount = chunkCount,
            frameSize = frameSize,
            blake3Hex = blake3Hex,
            isStarred = isStarred,
            state = parseVaultState(state),
            hasThumbnail = thumbAssetId != null && thumbStoredSize != null && thumbStoredSize > 0,
            localThumbPath = localThumbPath,
            localOfflinePath = localOfflinePath,
            isOfflineCached = isOfflineCached,
            lastOpenedAtEpochMs = parseTimestampMs(lastOpenedAt),
            trashedAtEpochMs = parseTimestampMs(trashedAt),
            createdAtEpochMs = parseTimestampMs(createdAt) ?: 0L,
            updatedAtEpochMs = parseTimestampMs(updatedAt) ?: 0L,
        )
}

@Serializable
data class RemoteChunkDto(
    @SerialName("file_id") val fileId: String,
    val version: Int,
    @SerialName("chunk_index") val chunkIndex: Int,
    @SerialName("release_pk") val releasePk: Long,
    @SerialName("remote_asset_id") val remoteAssetId: String,
    @SerialName("pack_offset") val packOffset: Long = 0L,
    @SerialName("plain_size") val plainSize: Int,
    @SerialName("stored_size") val storedSize: Int,
    @SerialName("blake3_hex") val blake3Hex: String,
)

@Serializable
data class RemoteSyncLogDto(
    @SerialName("user_id") val userId: String,
    val seq: Long,
    @SerialName("entity_type") val entityType: String,
    val op: String,
    @SerialName("entity_id") val entityId: String,
    @SerialName("snapshot_json") val snapshotJson: JsonElement? = null,
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class RemoteUploadReservationDto(
    @SerialName("file_id") val fileId: String,
    val version: Int,
    @SerialName("upload_expires_at") val uploadExpiresAt: String,
    val status: String = "RESERVED",
)

@Serializable
data class RemoteOrphanAssetDto(
    @SerialName("release_pk") val releasePk: Long,
    @SerialName("remote_asset_id") val remoteAssetId: String,
)

@Serializable
data class PostgrestErrorDto(
    val code: String? = null,
    val message: String? = null,
    val details: String? = null,
    val hint: String? = null,
)

internal fun parseVaultState(raw: String): VaultItemState =
    when (raw.uppercase()) {
        "UPLOADING" -> VaultItemState.UPLOADING
        "ACTIVE" -> VaultItemState.ACTIVE
        "TRASHED" -> VaultItemState.TRASHED
        "DELETED" -> VaultItemState.DELETED
        else -> VaultItemState.ACTIVE
    }

internal fun parseMediaCategory(raw: String): MediaCategory =
    when (raw.uppercase()) {
        "VIDEO" -> MediaCategory.VIDEO
        "AUDIO" -> MediaCategory.AUDIO
        "IMAGE" -> MediaCategory.IMAGE
        "DOCUMENT" -> MediaCategory.DOCUMENT
        "ARCHIVE" -> MediaCategory.ARCHIVE
        else -> MediaCategory.OTHER
    }

internal fun parseTimestampMs(iso: String?): Long? {
    if (iso.isNullOrBlank()) return null
    val normalized =
        if (iso.contains(' ') && !iso.contains('T')) {
            iso.replace(' ', 'T').let { if (it.endsWith("+00")) "${it.dropLast(3)}Z" else it }
        } else if (iso.endsWith("+00")) {
            "${iso.dropLast(3)}Z"
        } else {
            iso
        }
    return runCatching { Instant.parse(normalized).toEpochMilliseconds() }.getOrNull()
}