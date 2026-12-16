package com.streamify.sync.playlist

import com.maxrave.common.Config
import com.maxrave.data.db.PlaylistCollabDao
import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.entities.PairSongLocalPlaylist
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.entities.sync.PlaylistMemberCacheEntity
import com.maxrave.domain.data.entities.sync.PlaylistOutboxOpEntity
import com.maxrave.domain.data.entities.sync.PlaylistSyncCursorEntity
import com.maxrave.domain.repository.SongRepository
import com.streamify.supabase.v5.PlaneGOplogEntryDto
import com.streamify.supabase.v5.PlaneGSnapshotResponse
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Clock

/**
 * Room-backed [PlaylistSyncStore] over [PlaylistCollabDao] (`patches/core/0040`).
 */
class RoomPlaylistSyncStore(
    private val dao: PlaylistCollabDao,
    private val songRepository: SongRepository? = null,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : PlaylistSyncStore {
    override suspend fun getCursor(playlistSyncId: String): Long =
        dao.getCursor(playlistSyncId)?.lastSeenSeq ?: 0L

    override suspend fun setCursor(
        playlistSyncId: String,
        seq: Long,
        syncedAtEpochMs: Long,
    ) {
        dao.upsertCursor(
            PlaylistSyncCursorEntity(
                playlistSyncId = playlistSyncId,
                lastSeenSeq = seq,
                lastSyncedAtEpochMs = syncedAtEpochMs,
            ),
        )
    }

    override suspend fun getPendingOps(playlistSyncId: String): List<QueuedPlaylistOp> =
        dao.getPendingOutboxOps(playlistSyncId).map { it.toQueued() }

    override suspend fun getAllPendingPlaylistIds(): Set<String> =
        dao.getAllPendingOutboxOps().map { it.playlistSyncId }.toSet()

    override suspend fun getDeadLetterCount(playlistSyncId: String): Int =
        dao.getDeadLetterOps(playlistSyncId).size

    override suspend fun enqueueOp(op: QueuedPlaylistOp) {
        dao.upsertOutboxOp(
            PlaylistOutboxOpEntity(
                mutationId = op.mutationId,
                playlistSyncId = op.playlistSyncId,
                opKind = op.opKind,
                targetKey = op.targetKey,
                payloadJson = op.payloadJson,
                expectedEntryEpoch = op.expectedEntryEpoch,
                hlc = op.hlc,
                deviceId = op.deviceId,
                status = op.status,
                errorCode = op.errorCode,
                createdAtEpochMs = if (op.createdAtEpochMs > 0L) op.createdAtEpochMs else nowMs(),
            ),
        )
    }

    override suspend fun markAcked(mutationId: String) {
        dao.deleteOutboxOp(mutationId)
    }

    override suspend fun markPlaylistDeadLetter(
        playlistSyncId: String,
        errorCode: String,
    ) {
        dao.markPlaylistOutboxDeadLetter(playlistSyncId, errorCode)
    }

    override suspend fun setAccessState(
        playlistSyncId: String,
        state: PlaylistSyncAccessState,
        role: String?,
        isCollaborative: Boolean?,
        memberCount: Int?,
    ) {
        val current = dao.getPlaylistBySyncId(playlistSyncId) ?: return
        val mappedRole =
            when (state) {
                PlaylistSyncAccessState.REVOKED -> "revoked"
                PlaylistSyncAccessState.TRASHED -> "trashed"
                PlaylistSyncAccessState.ACTIVE -> role ?: current.collabRole
            }
        dao.updateCollabState(
            syncId = playlistSyncId,
            role = mappedRole,
            isCollaborative = isCollaborative ?: current.isCollaborative,
            memberCount = memberCount ?: current.memberCount,
        )
    }

    override suspend fun applySnapshot(snapshot: PlaneGSnapshotResponse) {
        val pl = snapshot.playlist ?: return
        val existing = dao.getPlaylistBySyncId(pl.id)
        val localId =
            dao.insertPlaylist(
                (existing ?: LocalPlaylistEntity(title = pl.name, syncId = pl.id)).copy(
                    title = pl.name,
                    thumbnail = pl.coverUrl,
                    youtubePlaylistId = pl.youtubePlaylistId,
                    syncId = pl.id,
                    ownerId = pl.ownerId,
                    collabRole = if (pl.deleted) "trashed" else (snapshot.role ?: "viewer"),
                    isCollaborative = pl.isCollaborative,
                    memberCount = pl.memberCount,
                    sortKeysReady = true,
                    tracks = null,
                ),
            )
        dao.deleteMemberCacheForPlaylist(pl.id)
        dao.upsertMembers(
            snapshot.members.map { m ->
                PlaylistMemberCacheEntity(
                    playlistSyncId = pl.id,
                    userId = m.userId,
                    role = m.role,
                    displayName = m.displayName,
                    avatarUrl = m.avatarUrl,
                    addedByUserId = m.addedBy,
                )
            },
        )
        dao.deleteAllPairsForPlaylist(localId)
        val validTracks = snapshot.tracks.filter { it.trackId.isNotBlank() }
        // pair_song_local_playlist.songId has a FOREIGN KEY to song(videoId).
        // On a second device (e.g. tablet on first login), tracks in a synced playlist may not exist in `song` yet.
        ensureSongsPresent(validTracks.map { it.trackId })
        validTracks.forEachIndexed { idx, t ->
            dao.insertPair(
                PairSongLocalPlaylist(
                    playlistId = localId,
                    songId = t.trackId,
                    position = idx,
                    sortKey = t.sortKey,
                    addedByUserId = t.addedBy,
                    entryEpoch = t.entryEpoch,
                    modifiedHlc = t.modifiedHlc,
                    modifiedBy = t.modifiedBy,
                ),
            )
        }
        dao.upsertCursor(
            PlaylistSyncCursorEntity(
                playlistSyncId = pl.id,
                lastSeenSeq = snapshot.snapshotSeq,
                lastSyncedAtEpochMs = nowMs(),
            ),
        )
    }

    override suspend fun applyDeltaOp(
        playlistSyncId: String,
        op: PlaneGOplogEntryDto,
    ): Boolean {
        val local = dao.getPlaylistBySyncId(playlistSyncId) ?: return false
        return when (op.opKind) {
            "track_added", "track_moved" -> {
                if (op.targetKey.isBlank()) return true
                val sortKey = op.payload["sort_key"]?.jsonPrimitive?.contentOrNull ?: "V"
                val epoch = op.payload["entry_epoch"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                ensureSongsPresent(listOf(op.targetKey))
                dao.deletePairBySong(local.id, op.targetKey)
                dao.insertPair(
                    PairSongLocalPlaylist(
                        playlistId = local.id,
                        songId = op.targetKey,
                        sortKey = sortKey,
                        addedByUserId = op.actorId,
                        entryEpoch = epoch,
                        modifiedHlc = op.occurredHlc,
                        modifiedBy = op.actorId,
                    ),
                )
                true
            }
            "track_removed" -> {
                dao.deletePairBySong(local.id, op.targetKey)
                true
            }
            "order_rebalanced" -> {
                val keysObj = op.payload["keys"]?.jsonObject ?: return false
                val pairs = dao.getOrderedPairs(local.id)
                pairs.forEachIndexed { idx, pair ->
                    val newKey = keysObj[pair.songId]?.jsonPrimitive?.contentOrNull ?: return false
                    dao.insertPair(pair.copy(position = idx, sortKey = newKey))
                }
                true
            }
            "playlist_deleted" -> {
                dao.updateCollabState(playlistSyncId, "trashed", local.isCollaborative, local.memberCount)
                true
            }
            "playlist_restored", "member_joined", "member_left", "member_removed", "member_role_changed", "member_tracks_removed", "meta_updated" -> {
                false // Trigger clean snapshot re-hydration
            }
            else -> true
        }
    }

    override suspend fun cloneRevokedToPersonal(
        revokedSyncId: String,
        newSyncId: String,
        newOwnerId: String,
        newTitle: String,
    ): Boolean = dao.cloneRevokedPlaylistToPersonal(revokedSyncId, newSyncId, newOwnerId, newTitle) != null

    override suspend fun discardRevoked(revokedSyncId: String) {
        dao.discardRevokedPlaylist(revokedSyncId)
    }

    private suspend fun ensureSongsPresent(videoIds: Iterable<String>) {
        val repo = songRepository ?: return
        for (videoId in videoIds.distinct()) {
            if (videoId.isBlank()) continue
            if (repo.getSongById(videoId).firstOrNull() != null) continue
            val placeholder =
                SongEntity(
                    videoId = videoId,
                    title = "Synced Track",
                    artistName = listOf("Unknown Artist"),
                    albumName = "Streamify",
                    duration = "",
                    durationSeconds = 0,
                    thumbnails = null,
                    isAvailable = true,
                    isExplicit = false,
                    likeStatus = "INDIFFERENT",
                    liked = false,
                    inLibrary = Config.REMOVED_SONG_DATE_TIME,
                    videoType = "MUSIC_VIDEO_TYPE_ATV",
                    category = null,
                    resultType = null,
                )
            repo.insertSong(placeholder).lastOrNull()
        }
    }

    override suspend fun resetForAccountSwitch(newUserId: String?) {
        dao.resetForAccountSwitch(newUserId)
    }

    private fun PlaylistOutboxOpEntity.toQueued(): QueuedPlaylistOp =
        QueuedPlaylistOp(
            mutationId = mutationId,
            playlistSyncId = playlistSyncId,
            opKind = opKind,
            targetKey = targetKey,
            payloadJson = payloadJson,
            expectedEntryEpoch = expectedEntryEpoch,
            hlc = hlc,
            deviceId = deviceId,
            status = status,
            errorCode = errorCode,
            createdAtEpochMs = createdAtEpochMs,
        )
}