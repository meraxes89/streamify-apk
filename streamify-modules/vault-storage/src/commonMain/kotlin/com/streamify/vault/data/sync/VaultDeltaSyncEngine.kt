package com.streamify.vault.data.sync

import com.streamify.vault.api.VaultError
import com.streamify.vault.api.VaultSyncStatus
import com.streamify.vault.data.remote.RemoteFileDto
import com.streamify.vault.data.remote.RemoteFolderDto
import com.streamify.vault.data.remote.RemoteQuotaDto
import com.streamify.vault.data.remote.RemoteSyncLogDto
import com.streamify.vault.data.remote.SupabaseVaultMetadataClient
import com.streamify.vault.data.remote.VaultMetadataPort
import com.streamify.vault.data.remote.parseTimestampMs
import com.streamify.vault.db.VaultDatabase
import com.streamify.vault.spi.VaultAuthTokenPort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlin.time.Clock

/**
 * Single-flight cursor-based delta sync engine.
 * Hydrates from full snapshots on cold start (`last_sync_seq == 0`) and replays
 * ordered `vault_sync_log` events inside atomic SQLDelight transactions.
 */
class VaultDeltaSyncEngine(
    private val database: VaultDatabase?,
    private val metadata: VaultMetadataPort,
    private val authTokenPort: VaultAuthTokenPort,
    private val json: Json = SupabaseVaultMetadataClient.defaultJson,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val mutex = Mutex()
    private val _syncStatus = MutableStateFlow<VaultSyncStatus>(VaultSyncStatus.Idle)
    val syncStatus: StateFlow<VaultSyncStatus> = _syncStatus.asStateFlow()

    /** Records a failure that never entered [syncNow] (e.g. unsupported platform) so observers see it. */
    fun markFailed(error: VaultError) {
        _syncStatus.value = VaultSyncStatus.Failed(error)
    }

    suspend fun syncNow(): Result<Unit> =
        mutex.withLock {
            val db = database
            if (db == null) {
                val err = VaultError.UnsupportedPlatform()
                _syncStatus.value = VaultSyncStatus.Failed(err)
                return@withLock Result.failure(err)
            }
            val userId = authTokenPort.currentUserId()
            if (userId == null) {
                val err = VaultError.Unauthenticated()
                _syncStatus.value = VaultSyncStatus.Failed(err)
                return@withLock Result.failure(err)
            }

            _syncStatus.value = VaultSyncStatus.Syncing

            return@withLock try {
                val queries = db.vaultDatabaseQueries
                var currentSeq = queries.getSyncState(userId).executeAsOneOrNull()?.last_sync_seq ?: 0L

                if (currentSeq == 0L) {
                    currentSeq = performColdHydration(db, userId)
                }

                // Tail incremental events up to current tip
                while (true) {
                    val events = metadata.fetchSyncLogSince(afterSeq = currentSeq, limit = SYNC_BATCH_SIZE).getOrThrow()
                    if (events.isEmpty()) break
                    applyEventBatch(db, userId, events)
                    currentSeq = events.last().seq
                    if (events.size < SYNC_BATCH_SIZE) break
                }

                // Always refresh quota watermark cleanly since upload leases / aggregate counters live on user_quotas
                val latestQuota = metadata.ensureUserQuota().getOrThrow()
                db.transaction {
                    upsertRemoteQuota(db, latestQuota)
                    if (latestQuota.lastSyncSeq > currentSeq && currentSeq > 0L) {
                        // Do not skip ahead of unapplied events; only sync watermark if no pending events existed.
                        queries.upsertSyncState(userId, latestQuota.lastSyncSeq, nowMs())
                    }
                }
                val finalSeq = maxOf(currentSeq, queries.getSyncState(userId).executeAsOneOrNull()?.last_sync_seq ?: 0L)
                _syncStatus.value = VaultSyncStatus.Synced(lastSeq = finalSeq, syncedAtEpochMs = nowMs())
                Result.success(Unit)
            } catch (err: VaultError) {
                _syncStatus.value = VaultSyncStatus.Failed(err)
                Result.failure(err)
            } catch (t: Throwable) {
                val wrapped = VaultError.Network(t.message ?: "Delta sync failed", t)
                _syncStatus.value = VaultSyncStatus.Failed(wrapped)
                Result.failure(wrapped)
            }
        }

    private suspend fun performColdHydration(
        db: VaultDatabase,
        userId: String,
    ): Long {
        val quota = metadata.ensureUserQuota().getOrThrow()
        val folders = metadata.fetchAllActiveAndTrashedFolders().getOrThrow()
        val files = metadata.fetchAllActiveAndTrashedFiles().getOrThrow()
        val timestamp = nowMs()
        val queries = db.vaultDatabaseQueries

        db.transaction {
            val existingCaches = mutableMapOf<String, Triple<String?, String?, Long>>()
            folders.forEach { _ -> Unit }
            files.forEach { file ->
                val prev = queries.getFileById(file.fileId).executeAsOneOrNull()
                if (prev != null) {
                    val sameThumb = prev.thumb_asset_id == file.thumbAssetId
                    existingCaches[file.fileId] =
                        Triple(
                            if (sameThumb) prev.local_thumb_path else null,
                            prev.local_offline_path,
                            prev.is_offline_cached,
                        )
                }
            }

            queries.clearUserFolders(userId)
            queries.clearUserFiles(userId)
            queries.clearUserFilesFts(userId)

            upsertRemoteQuota(db, quota)
            folders.forEach { folder ->
                upsertRemoteFolder(db, folder)
            }
            files.forEach { file ->
                val cache = existingCaches[file.fileId]
                upsertRemoteFile(
                    db = db,
                    file = file,
                    localThumbPath = cache?.first,
                    localOfflinePath = cache?.second,
                    isOfflineCached = cache?.third ?: 0L,
                )
            }
            queries.upsertSyncState(userId, quota.lastSyncSeq, timestamp)
        }
        return quota.lastSyncSeq
    }

    private fun applyEventBatch(
        db: VaultDatabase,
        userId: String,
        events: List<RemoteSyncLogDto>,
    ) {
        val queries = db.vaultDatabaseQueries
        val timestamp = nowMs()
        db.transaction {
            for (event in events) {
                when (event.entityType.uppercase()) {
                    "FOLDER" -> {
                        if (event.op.equals("DELETE", ignoreCase = true) || event.snapshotJson == null) {
                            queries.deleteFolderById(event.entityId)
                        } else {
                            val folder = json.decodeFromJsonElement<RemoteFolderDto>(event.snapshotJson)
                            if (folder.state.equals("DELETED", ignoreCase = true)) {
                                queries.deleteFolderById(folder.folderId)
                            } else {
                                upsertRemoteFolder(db, folder)
                            }
                        }
                    }

                    "FILE" -> {
                        if (event.op.equals("DELETE", ignoreCase = true) || event.snapshotJson == null) {
                            queries.deleteFileById(event.entityId)
                            queries.deleteFileFts(event.entityId)
                            queries.deleteChunksForFile(event.entityId)
                        } else {
                            val file = json.decodeFromJsonElement<RemoteFileDto>(event.snapshotJson)
                            if (file.state.equals("DELETED", ignoreCase = true)) {
                                queries.deleteFileById(file.fileId)
                                queries.deleteFileFts(file.fileId)
                                queries.deleteChunksForFile(file.fileId)
                            } else {
                                val existing = queries.getFileById(file.fileId).executeAsOneOrNull()
                                val sameThumb = existing != null && existing.thumb_asset_id == file.thumbAssetId
                                upsertRemoteFile(
                                    db = db,
                                    file = file,
                                    localThumbPath = if (sameThumb) existing?.local_thumb_path else null,
                                    localOfflinePath = existing?.local_offline_path,
                                    isOfflineCached = existing?.is_offline_cached ?: 0L,
                                )
                            }
                        }
                    }

                    "QUOTA" -> {
                        if (!event.op.equals("DELETE", ignoreCase = true) && event.snapshotJson != null) {
                            val quota = json.decodeFromJsonElement<RemoteQuotaDto>(event.snapshotJson)
                            upsertRemoteQuota(db, quota)
                        }
                    }
                }
            }
            queries.upsertSyncState(userId, events.last().seq, timestamp)
        }
    }

    private fun upsertRemoteQuota(
        db: VaultDatabase,
        quota: RemoteQuotaDto,
    ) {
        val updatedMs = parseTimestampMs(quota.updatedAt) ?: nowMs()
        db.vaultDatabaseQueries.upsertQuota(
            user_id = quota.userId,
            used_bytes = quota.usedBytes,
            in_flight_bytes = quota.inFlightBytes,
            trash_bytes = quota.trashBytes,
            quota_bytes = quota.quotaBytes,
            file_count = quota.fileCount.toLong(),
            updated_at_ms = updatedMs,
        )
    }

    private fun upsertRemoteFolder(
        db: VaultDatabase,
        folder: RemoteFolderDto,
    ) {
        val now = nowMs()
        db.vaultDatabaseQueries.upsertFolder(
            folder_id = folder.folderId,
            user_id = folder.userId,
            parent_id = folder.parentId,
            name = folder.name,
            color_hex = folder.colorHex,
            is_starred = if (folder.isStarred) 1L else 0L,
            state = folder.state,
            trash_root_id = folder.trashRootId,
            trashed_at_ms = parseTimestampMs(folder.trashedAt),
            created_at_ms = parseTimestampMs(folder.createdAt) ?: now,
            updated_at_ms = parseTimestampMs(folder.updatedAt) ?: now,
        )
    }

    private fun upsertRemoteFile(
        db: VaultDatabase,
        file: RemoteFileDto,
        localThumbPath: String?,
        localOfflinePath: String?,
        isOfflineCached: Long,
    ) {
        val now = nowMs()
        val queries = db.vaultDatabaseQueries
        queries.upsertFile(
            file_id = file.fileId,
            user_id = file.userId,
            folder_id = file.folderId,
            name = file.name,
            version = file.version.toLong(),
            size_bytes = file.sizeBytes,
            mime_type = file.mimeType,
            media_category = file.mediaCategory,
            crypto_version = file.cryptoVersion.toLong(),
            chunk_size = file.chunkSize.toLong(),
            chunk_count = file.chunkCount.toLong(),
            frame_size = file.frameSize.toLong(),
            wrapped_dek_b64 = file.wrappedDekB64,
            thumb_asset_id = file.thumbAssetId,
            thumb_pack_offset = file.thumbPackOffset,
            thumb_stored_size = file.thumbStoredSize?.toLong(),
            blake3_hex = file.blake3Hex,
            is_starred = if (file.isStarred) 1L else 0L,
            state = file.state,
            trash_root_id = file.trashRootId,
            local_thumb_path = localThumbPath,
            local_offline_path = localOfflinePath,
            is_offline_cached = isOfflineCached,
            last_opened_at_ms = parseTimestampMs(file.lastOpenedAt),
            trashed_at_ms = parseTimestampMs(file.trashedAt),
            created_at_ms = parseTimestampMs(file.createdAt) ?: now,
            updated_at_ms = parseTimestampMs(file.updatedAt) ?: now,
        )
        queries.deleteFileFts(file.fileId)
        if (file.state.equals("ACTIVE", ignoreCase = true)) {
            queries.insertFileFts(
                file_id = file.fileId,
                user_id = file.userId,
                name = file.name,
                mime_type = file.mimeType,
            )
        }
    }

    companion object {
        private const val SYNC_BATCH_SIZE = 500
    }
}