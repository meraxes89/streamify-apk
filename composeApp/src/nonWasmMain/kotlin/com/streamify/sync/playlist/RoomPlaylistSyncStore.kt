package com.streamify.sync.playlist

import co.touchlab.kermit.Logger
import com.maxrave.common.Config
import com.maxrave.data.db.PlaylistCollabDao
import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.entities.PairSongLocalPlaylist
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.entities.sync.PlaylistMemberCacheEntity
import com.maxrave.domain.data.entities.sync.PlaylistOutboxOpEntity
import com.maxrave.domain.data.entities.sync.PlaylistSyncCursorEntity
import com.maxrave.domain.repository.SongRepository
import com.streamify.supabase.v5.PlaneGMemberDto
import com.streamify.supabase.v5.PlaneGOplogEntryDto
import com.streamify.supabase.v5.PlaneGSnapshotResponse
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Room-backed [PlaylistSyncStore] over [PlaylistCollabDao] (`patches/core/0040`).
 */
class RoomPlaylistSyncStore(
    private val dao: PlaylistCollabDao,
    private val songRepository: SongRepository? = null,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit = { block -> block() },
) : PlaylistSyncStore {
    private val changeVersion = MutableStateFlow(0L)

    private fun notifyChanged() {
        changeVersion.update { it + 1L }
    }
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

    override fun observeDeadLetterCount(playlistSyncId: String): Flow<Int> =
        changeVersion
            .map { dao.getDeadLetterOps(playlistSyncId).size }
            .distinctUntilChanged()

    override fun observeCollabState(playlistSyncId: String): Flow<PlaylistCollabStoreState?> =
        changeVersion
            .map {
                val local = dao.getPlaylistBySyncId(playlistSyncId) ?: return@map null
                val cachedMembers = dao.getMemberCache(playlistSyncId)
                val ownerEntry = cachedMembers.firstOrNull { it.role == "owner" }
                val members =
                    cachedMembers
                        .filter { it.role != "owner" }
                        .map { m ->
                            PlaneGMemberDto(
                                userId = m.userId,
                                role = m.role,
                                displayName = m.displayName,
                                avatarUrl = m.avatarUrl,
                                addedBy = m.addedByUserId,
                            )
                        }
                val deadCount = dao.getDeadLetterOps(playlistSyncId).size
                val trackAdders = dao.getOrderedPairs(local.id).associate { it.songId to it.addedByUserId }
                val accessState =
                    when (local.collabRole) {
                        "revoked" -> PlaylistSyncAccessState.REVOKED
                        "trashed" -> PlaylistSyncAccessState.TRASHED
                        else -> PlaylistSyncAccessState.ACTIVE
                    }
                PlaylistCollabStoreState(
                    playlistSyncId = playlistSyncId,
                    role = local.collabRole ?: "owner",
                    isCollaborative = local.isCollaborative,
                    memberCount = local.memberCount,
                    members = members,
                    accessState = accessState,
                    deadLetterCount = deadCount,
                    trackAdders = trackAdders,
                    ownerId = local.ownerId ?: ownerEntry?.userId,
                    ownerDisplayName = ownerEntry?.displayName,
                    ownerAvatarUrl = ownerEntry?.avatarUrl,
                )
            }
            .distinctUntilChanged()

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
        notifyChanged()
    }

    override suspend fun markAcked(mutationId: String) {
        dao.deleteOutboxOp(mutationId)
        notifyChanged()
    }

    override suspend fun markPlaylistDeadLetter(
        playlistSyncId: String,
        errorCode: String,
    ) {
        dao.markPlaylistOutboxDeadLetter(playlistSyncId, errorCode)
        notifyChanged()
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
        notifyChanged()
    }

    override suspend fun applySnapshot(snapshot: PlaneGSnapshotResponse) {
        val pl = snapshot.playlist ?: return
        val validTracks = snapshot.tracks.filter { it.trackId.isNotBlank() }
        val serverTrackIds = validTracks.mapTo(HashSet(validTracks.size)) { it.trackId }
        val pendingAdds =
            dao.getPendingOutboxOps(pl.id)
                .filter { it.opKind == "track_added" && it.targetKey.isNotBlank() && it.targetKey !in serverTrackIds }
        // pair_song_local_playlist.songId has a FOREIGN KEY to song(videoId).
        // On a second device (e.g. tablet on first login), tracks in a synced playlist may not exist in `song` yet.
        ensureSongsPresent(validTracks.map { it.trackId } + pendingAdds.map { it.targetKey })
        runInTransaction {
            val existing = dao.getPlaylistBySyncId(pl.id)
            val remoteCover = pl.coverUrl?.ifBlank { null }
            val preservedCover = remoteCover ?: existing?.thumbnail?.ifBlank { null }
            val localId =
                dao.insertPlaylist(
                    (existing ?: LocalPlaylistEntity(title = pl.name, syncId = pl.id)).copy(
                        title = pl.name,
                        thumbnail = preservedCover,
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
            val ownerCache =
                pl.ownerId.takeIf { it.isNotBlank() }?.let { oid ->
                    PlaylistMemberCacheEntity(
                        playlistSyncId = pl.id,
                        userId = oid,
                        role = "owner",
                        displayName = pl.ownerDisplayName,
                        avatarUrl = pl.ownerAvatarUrl,
                        addedByUserId = null,
                    )
                }
            dao.upsertMembers(
                listOfNotNull(ownerCache) +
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
            val existingInPlaylistBySongId =
                dao.getOrderedPairs(localId).associate { it.songId to it.inPlaylist }
            dao.deleteAllPairsForPlaylist(localId)
            val fallbackNowUtc = Clock.System.now().toLocalDateTime(TimeZone.UTC)
            validTracks.forEachIndexed { idx, t ->
                val resolvedInPlaylist =
                    parseAddedAtOrNull(t.addedAt)
                        ?: existingInPlaylistBySongId[t.trackId]
                        ?: fallbackNowUtc
                dao.insertPair(
                    PairSongLocalPlaylist(
                        playlistId = localId,
                        songId = t.trackId,
                        position = idx,
                        inPlaylist = resolvedInPlaylist,
                        sortKey = t.sortKey,
                        addedByUserId = t.addedBy,
                        entryEpoch = t.entryEpoch,
                        modifiedHlc = t.modifiedHlc,
                        modifiedBy = t.modifiedBy,
                    ),
                )
            }
            val lastServerKey = validTracks.lastOrNull()?.sortKey
            var pendingTailKey = lastServerKey
            pendingAdds.forEachIndexed { offset, op ->
                val payloadObj = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(op.payloadJson).jsonObject }.getOrNull()
                val sortKey =
                    payloadObj?.get("sort_key")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: com.maxrave.domain.utils.FractionalIndex.between(prev = pendingTailKey, next = null)
                pendingTailKey = sortKey
                dao.insertPair(
                    PairSongLocalPlaylist(
                        playlistId = localId,
                        songId = op.targetKey,
                        position = validTracks.size + offset,
                        sortKey = sortKey,
                        addedByUserId = payloadObj?.get("added_by")?.jsonPrimitive?.contentOrNull,
                        entryEpoch = op.expectedEntryEpoch,
                        modifiedHlc = op.hlc,
                        modifiedBy = op.deviceId,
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
        notifyChanged()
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
                val rawAddedAt = op.payload["added_at"]?.jsonPrimitive?.contentOrNull
                ensureSongsPresent(listOf(op.targetKey))
                runInTransaction {
                    val existingInPlaylist =
                        dao.getOrderedPairs(local.id)
                            .firstOrNull { it.songId == op.targetKey }
                            ?.inPlaylist
                    val resolvedInPlaylist =
                        parseAddedAtOrNull(rawAddedAt)
                            ?: existingInPlaylist
                            ?: Clock.System.now().toLocalDateTime(TimeZone.UTC)
                    dao.deletePairBySong(local.id, op.targetKey)
                    dao.insertPair(
                        PairSongLocalPlaylist(
                            playlistId = local.id,
                            songId = op.targetKey,
                            inPlaylist = resolvedInPlaylist,
                            sortKey = sortKey,
                            addedByUserId = op.actorId,
                            entryEpoch = epoch,
                            modifiedHlc = op.occurredHlc,
                            modifiedBy = op.actorId,
                        ),
                    )
                }
                notifyChanged()
                true
            }
            "track_removed" -> {
                dao.deletePairBySong(local.id, op.targetKey)
                notifyChanged()
                true
            }
            "order_rebalanced" -> {
                val keysObj = op.payload["keys"]?.jsonObject ?: return false
                val pairs = dao.getOrderedPairs(local.id)
                val updatedPairs =
                    pairs.mapIndexed { idx, pair ->
                        val newKey = keysObj[pair.songId]?.jsonPrimitive?.contentOrNull ?: return false
                        pair.copy(position = idx, sortKey = newKey)
                    }
                runInTransaction {
                    updatedPairs.forEach { dao.insertPair(it) }
                }
                notifyChanged()
                true
            }
            "playlist_deleted" -> {
                dao.updateCollabState(playlistSyncId, "trashed", local.isCollaborative, local.memberCount)
                notifyChanged()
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
    ): Boolean =
        (dao.cloneRevokedPlaylistToPersonal(revokedSyncId, newSyncId, newOwnerId, newTitle) != null).also {
            notifyChanged()
        }

    override suspend fun discardRevoked(revokedSyncId: String) {
        dao.discardRevokedPlaylist(revokedSyncId)
        notifyChanged()
    }

    private suspend fun ensureSongsPresent(videoIds: Iterable<String>) {
        val repo = songRepository ?: return
        val distinctIds = videoIds.filter { it.isNotBlank() }.distinct()
        if (distinctIds.isEmpty()) return
        for (chunk in distinctIds.chunked(500)) {
            val existingIds =
                repo.getSongsByListVideoId(chunk).firstOrNull()?.mapTo(HashSet()) { it.videoId }.orEmpty()
            for (videoId in chunk) {
                if (videoId in existingIds) continue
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
    }

    override suspend fun resetForAccountSwitch(newUserId: String?) {
        dao.resetForAccountSwitch(newUserId)
        notifyChanged()
    }

    override suspend fun getPlaylistTrackIds(playlistSyncId: String): List<String> {
        val local = dao.getPlaylistBySyncId(playlistSyncId) ?: return emptyList()
        return dao.getUnresolvedSongIds(local.id).filter { it.isNotBlank() }
    }

    private fun parseAddedAtOrNull(raw: String?): LocalDateTime? {
        val parsed = RoomPlaylistSyncStore.parseAddedAtOrNull(raw)
        if (raw != null && raw.isNotBlank() && parsed == null) {
            Logger.w("RoomPlaylistSyncStore") { "Unparseable server added_at timestamp: '$raw'" }
        }
        return parsed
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

    companion object {
        private val SHORT_TZ_OFFSET_REGEX = Regex("([+-]\\d{2})$")

        /**
         * Parses server `timestamptz` strings (both ISO-8601 and PostgreSQL space/2-digit-offset
         * forms) into UTC [LocalDateTime] matching `Converters.dateToTimestamp` / `fromTimestamp`.
         */
        internal fun parseAddedAtOrNull(raw: String?): LocalDateTime? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            val normalized =
                trimmed
                    .replace(' ', 'T')
                    .replace(SHORT_TZ_OFFSET_REGEX, "$1:00")
            return runCatching {
                Instant.parse(normalized).toLocalDateTime(TimeZone.UTC)
            }.getOrNull()
        }
    }
}