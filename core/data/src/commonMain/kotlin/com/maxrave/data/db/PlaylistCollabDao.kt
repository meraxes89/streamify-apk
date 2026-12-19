package com.maxrave.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.entities.PairSongLocalPlaylist
import com.maxrave.domain.data.entities.sync.PlaylistMemberCacheEntity
import com.maxrave.domain.data.entities.sync.PlaylistOutboxOpEntity
import com.maxrave.domain.data.entities.sync.PlaylistSyncCursorEntity
import com.maxrave.domain.utils.FractionalIndex

/**
 * Room v29 DAO for Plane G unified playlist sync: isolated `playlist_outbox_op`,
 * `playlist_member_cache`, `playlist_sync_cursor`, and atomic pair+outbox mutations.
 */
@Dao
interface PlaylistCollabDao {
    // ===== Member cache =====

    @Query("SELECT * FROM playlist_member_cache WHERE playlistSyncId = :playlistSyncId ORDER BY joinedAtEpochMs ASC")
    suspend fun getMemberCache(playlistSyncId: String): List<PlaylistMemberCacheEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMembers(members: List<PlaylistMemberCacheEntity>)

    @Query("DELETE FROM playlist_member_cache WHERE playlistSyncId = :playlistSyncId")
    suspend fun deleteMemberCacheForPlaylist(playlistSyncId: String)

    // ===== Sync cursor =====

    @Query("SELECT * FROM playlist_sync_cursor WHERE playlistSyncId = :playlistSyncId")
    suspend fun getCursor(playlistSyncId: String): PlaylistSyncCursorEntity?

    @Query("SELECT * FROM playlist_sync_cursor")
    suspend fun getAllCursors(): List<PlaylistSyncCursorEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCursor(cursor: PlaylistSyncCursorEntity)

    @Query("DELETE FROM playlist_sync_cursor WHERE playlistSyncId = :playlistSyncId")
    suspend fun deleteCursor(playlistSyncId: String)

    // ===== Outbox =====

    @Query(
        "SELECT * FROM playlist_outbox_op WHERE playlistSyncId = :playlistSyncId AND status = 'pending' ORDER BY createdAtEpochMs ASC",
    )
    suspend fun getPendingOutboxOps(playlistSyncId: String): List<PlaylistOutboxOpEntity>

    @Query("SELECT * FROM playlist_outbox_op WHERE status = 'pending' ORDER BY createdAtEpochMs ASC")
    suspend fun getAllPendingOutboxOps(): List<PlaylistOutboxOpEntity>

    @Query(
        "SELECT * FROM playlist_outbox_op WHERE playlistSyncId = :playlistSyncId AND status = 'dead_letter' ORDER BY createdAtEpochMs ASC",
    )
    suspend fun getDeadLetterOps(playlistSyncId: String): List<PlaylistOutboxOpEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOutboxOp(op: PlaylistOutboxOpEntity)

    @Query("UPDATE playlist_outbox_op SET status = :status, errorCode = :errorCode WHERE mutationId = :mutationId")
    suspend fun markOutboxStatus(
        mutationId: String,
        status: String,
        errorCode: String? = null,
    )

    @Query(
        "UPDATE playlist_outbox_op SET status = 'dead_letter', errorCode = :errorCode WHERE playlistSyncId = :playlistSyncId AND status IN ('pending', 'in_flight')",
    )
    suspend fun markPlaylistOutboxDeadLetter(
        playlistSyncId: String,
        errorCode: String,
    )

    @Query("DELETE FROM playlist_outbox_op WHERE mutationId = :mutationId")
    suspend fun deleteOutboxOp(mutationId: String)

    @Query("DELETE FROM playlist_outbox_op WHERE playlistSyncId = :playlistSyncId")
    suspend fun deleteOutboxForPlaylist(playlistSyncId: String)

    @Query("UPDATE playlist_outbox_op SET status = 'pending' WHERE status = 'in_flight'")
    suspend fun resetInFlightOps()

    // ===== Playlist & pair helpers =====

    @Query("SELECT * FROM local_playlist WHERE syncId = :syncId LIMIT 1")
    suspend fun getPlaylistBySyncId(syncId: String): LocalPlaylistEntity?

    @Query("SELECT * FROM local_playlist WHERE id = :id LIMIT 1")
    suspend fun getPlaylistById(id: Long): LocalPlaylistEntity?

    @Query(
        "SELECT * FROM pair_song_local_playlist WHERE playlistId = :playlistId " +
            "ORDER BY CASE WHEN sortKey IS NULL OR sortKey = '' THEN 1 ELSE 0 END ASC, " +
            "sortKey COLLATE BINARY ASC, position ASC, id ASC",
    )
    suspend fun getOrderedPairs(playlistId: Long): List<PairSongLocalPlaylist>

    @Query(
        "SELECT songId FROM pair_song_local_playlist WHERE playlistId = :playlistId " +
            "ORDER BY CASE WHEN sortKey IS NULL OR sortKey = '' THEN 1 ELSE 0 END ASC, " +
            "sortKey COLLATE BINARY ASC, position ASC, id ASC",
    )
    suspend fun getOrderedSongIds(playlistId: Long): List<String>

    @Query(
        "SELECT p.songId FROM pair_song_local_playlist p " +
            "LEFT JOIN song s ON s.videoId = p.songId " +
            "WHERE p.playlistId = :playlistId AND (" +
            "s.videoId IS NULL OR trim(s.title) = '' OR s.title = s.videoId " +
            "OR lower(trim(s.title)) IN ('synced track', 'unknown track', 'unknown title', 'unknown', 'untitled', 'loading...') " +
            "OR s.artistName IS NULL OR s.artistName = '' OR s.artistName = '[]' " +
            "OR s.artistName = '[\"Unknown Artist\"]' OR s.artistName = '[\"Unknown\"]' " +
            "OR s.thumbnails IS NULL OR trim(s.thumbnails) = ''" +
            ") ORDER BY CASE WHEN p.sortKey IS NULL OR p.sortKey = '' THEN 1 ELSE 0 END ASC, " +
            "p.sortKey COLLATE BINARY ASC, p.position ASC, p.id ASC",
    )
    suspend fun getUnresolvedSongIds(playlistId: Long): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylist(playlist: LocalPlaylistEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPair(pair: PairSongLocalPlaylist)

    @Query("DELETE FROM pair_song_local_playlist WHERE id = :pairId")
    suspend fun deletePairById(pairId: Int)

    @Query("DELETE FROM pair_song_local_playlist WHERE playlistId = :playlistId AND songId = :songId")
    suspend fun deletePairBySong(
        playlistId: Long,
        songId: String,
    )

    @Query("DELETE FROM pair_song_local_playlist WHERE playlistId = :playlistId")
    suspend fun deleteAllPairsForPlaylist(playlistId: Long)

    @Query("DELETE FROM local_playlist WHERE id = :playlistId")
    suspend fun deletePlaylistById(playlistId: Long)

    @Query("UPDATE local_playlist SET sortKeysReady = 1, ownerId = COALESCE(ownerId, :fallbackOwnerId) WHERE id = :playlistId")
    suspend fun markSortKeysReady(
        playlistId: Long,
        fallbackOwnerId: String?,
    )

    @Query("UPDATE local_playlist SET collabRole = :role, isCollaborative = :isCollaborative, memberCount = :memberCount WHERE syncId = :syncId")
    suspend fun updateCollabState(
        syncId: String,
        role: String,
        isCollaborative: Boolean,
        memberCount: Int,
    )

    /**
     * Lazy one-time backfill for pre-v29 playlists: orders pairs by `(position, id)`,
     * deduplicates repeated `songId` rows keeping the earliest occurrence, assigns
     * evenly spaced Base62 `sortKey` values, and marks `sortKeysReady = 1`.
     */
    @Transaction
    suspend fun backfillSortKeysIfNeeded(
        playlistId: Long,
        fallbackOwnerId: String?,
    ): Int {
        val playlist = getPlaylistById(playlistId) ?: return 0
        if (playlist.sortKeysReady) return 0

        val existing = getOrderedPairs(playlistId)
        val seen = HashSet<String>(existing.size)
        val unique = ArrayList<PairSongLocalPlaylist>(existing.size)
        var deduped = 0
        for (pair in existing) {
            if (seen.add(pair.songId)) {
                unique.add(pair)
            } else {
                deletePairById(pair.id)
                deduped++
            }
        }

        val keys = FractionalIndex.rebalance(unique.size)
        unique.forEachIndexed { idx, pair ->
            insertPair(
                pair.copy(
                    position = idx,
                    sortKey = pair.sortKey ?: keys[idx],
                    addedByUserId = pair.addedByUserId ?: playlist.ownerId ?: fallbackOwnerId,
                ),
            )
        }
        markSortKeysReady(playlistId, fallbackOwnerId)
        return deduped
    }

    /**
     * Atomic local track mutation + outbox enqueue in one SQLite WAL transaction.
     */
    @Transaction
    suspend fun upsertPairWithOutbox(
        pair: PairSongLocalPlaylist,
        outboxOp: PlaylistOutboxOpEntity?,
    ) {
        insertPair(pair)
        if (outboxOp != null) {
            upsertOutboxOp(outboxOp)
        }
    }

    @Transaction
    suspend fun removePairWithOutbox(
        playlistId: Long,
        songId: String,
        outboxOp: PlaylistOutboxOpEntity?,
    ) {
        deletePairBySong(playlistId, songId)
        if (outboxOp != null) {
            upsertOutboxOp(outboxOp)
        }
    }

    /**
     * Dead-letter "Keep a Copy": clones local tracks into a brand-new personal playlist
     * and removes the revoked playlist + cursor + member cache + dead-letter rows atomically.
     */
    @Transaction
    suspend fun cloneRevokedPlaylistToPersonal(
        revokedSyncId: String,
        newSyncId: String,
        newOwnerId: String,
        newTitle: String,
    ): Long? {
        val revoked = getPlaylistBySyncId(revokedSyncId) ?: return null
        val pairs = getOrderedPairs(revoked.id)
        val newPlaylistId =
            insertPlaylist(
                revoked.copy(
                    id = 0L,
                    title = newTitle,
                    syncId = newSyncId,
                    ownerId = newOwnerId,
                    collabRole = "owner",
                    isCollaborative = false,
                    memberCount = 1,
                    sortKeysReady = true,
                    tracks = null,
                ),
            )
        val freshKeys = FractionalIndex.rebalance(pairs.size)
        pairs.forEachIndexed { idx, pair ->
            insertPair(
                PairSongLocalPlaylist(
                    id = 0,
                    playlistId = newPlaylistId,
                    songId = pair.songId,
                    position = idx,
                    inPlaylist = pair.inPlaylist,
                    sortKey = freshKeys[idx],
                    addedByUserId = newOwnerId,
                    entryEpoch = null,
                    modifiedHlc = null,
                    modifiedBy = null,
                ),
            )
        }
        deleteOutboxForPlaylist(revokedSyncId)
        deleteMemberCacheForPlaylist(revokedSyncId)
        deleteCursor(revokedSyncId)
        deletePlaylistById(revoked.id)
        return newPlaylistId
    }

    @Transaction
    suspend fun discardRevokedPlaylist(revokedSyncId: String) {
        val revoked = getPlaylistBySyncId(revokedSyncId)
        deleteOutboxForPlaylist(revokedSyncId)
        deleteMemberCacheForPlaylist(revokedSyncId)
        deleteCursor(revokedSyncId)
        if (revoked != null) {
            deletePlaylistById(revoked.id)
        }
    }

    // ===== Account-switch teardown =====

    @Query("DELETE FROM playlist_outbox_op")
    suspend fun clearAllOutboxOps()

    @Query("DELETE FROM playlist_member_cache")
    suspend fun clearAllMemberCache()

    @Query("DELETE FROM playlist_sync_cursor")
    suspend fun clearAllCursors()

    @Query("DELETE FROM local_playlist WHERE ownerId IS NOT NULL AND ownerId <> :newUserId")
    suspend fun deleteForeignOwnedPlaylists(newUserId: String)

    @Transaction
    suspend fun resetForAccountSwitch(newUserId: String?) {
        clearAllOutboxOps()
        clearAllMemberCache()
        clearAllCursors()
        if (newUserId != null) {
            deleteForeignOwnedPlaylists(newUserId)
        }
    }
}
