package com.streamify.sync.playlist

import com.streamify.supabase.v5.PlaneGOplogEntryDto
import com.streamify.supabase.v5.PlaneGSnapshotResponse

data class QueuedPlaylistOp(
    val mutationId: String,
    val playlistSyncId: String,
    val opKind: String,
    val targetKey: String,
    val payloadJson: String,
    val expectedEntryEpoch: Long? = null,
    val hlc: Long,
    val deviceId: String,
    val status: String = STATUS_PENDING,
    val errorCode: String? = null,
    val createdAtEpochMs: Long = 0L,
) {
    companion object {
        const val STATUS_PENDING = "pending"
        const val STATUS_IN_FLIGHT = "in_flight"
        const val STATUS_DEAD_LETTER = "dead_letter"
    }
}

enum class PlaylistSyncAccessState {
    ACTIVE,
    REVOKED,
    TRASHED,
}

/**
 * Persistence seam for [PlaylistSyncEngine] (backed by Room `PlaylistCollabDao` in production
 * and [InMemoryPlaylistSyncStore] in commonTest / Wasm).
 */
interface PlaylistSyncStore {
    suspend fun getCursor(playlistSyncId: String): Long

    suspend fun setCursor(
        playlistSyncId: String,
        seq: Long,
        syncedAtEpochMs: Long,
    )

    suspend fun getPendingOps(playlistSyncId: String): List<QueuedPlaylistOp>

    suspend fun getAllPendingPlaylistIds(): Set<String>

    suspend fun getDeadLetterCount(playlistSyncId: String): Int

    suspend fun enqueueOp(op: QueuedPlaylistOp)

    suspend fun markAcked(mutationId: String)

    suspend fun markPlaylistDeadLetter(
        playlistSyncId: String,
        errorCode: String,
    )

    suspend fun setAccessState(
        playlistSyncId: String,
        state: PlaylistSyncAccessState,
        role: String? = null,
        isCollaborative: Boolean? = null,
        memberCount: Int? = null,
    )

    suspend fun applySnapshot(snapshot: PlaneGSnapshotResponse)

    suspend fun applyDeltaOp(
        playlistSyncId: String,
        op: PlaneGOplogEntryDto,
    ): Boolean

    suspend fun cloneRevokedToPersonal(
        revokedSyncId: String,
        newSyncId: String,
        newOwnerId: String,
        newTitle: String,
    ): Boolean

    suspend fun discardRevoked(revokedSyncId: String)

    suspend fun resetForAccountSwitch(newUserId: String?)
}

class InMemoryPlaylistSyncStore : PlaylistSyncStore {
    val cursors = mutableMapOf<String, Long>()
    val ops = mutableListOf<QueuedPlaylistOp>()
    val accessStates = mutableMapOf<String, PlaylistSyncAccessState>()
    val snapshots = mutableMapOf<String, PlaneGSnapshotResponse>()
    val appliedDeltas = mutableListOf<Pair<String, PlaneGOplogEntryDto>>()
    val clonedPersonalPlaylists = mutableListOf<String>()

    override suspend fun getCursor(playlistSyncId: String): Long = cursors[playlistSyncId] ?: 0L

    override suspend fun setCursor(
        playlistSyncId: String,
        seq: Long,
        syncedAtEpochMs: Long,
    ) {
        cursors[playlistSyncId] = seq
    }

    override suspend fun getPendingOps(playlistSyncId: String): List<QueuedPlaylistOp> =
        ops.filter { it.playlistSyncId == playlistSyncId && it.status == QueuedPlaylistOp.STATUS_PENDING }

    override suspend fun getAllPendingPlaylistIds(): Set<String> =
        ops.filter { it.status == QueuedPlaylistOp.STATUS_PENDING }.map { it.playlistSyncId }.toSet()

    override suspend fun getDeadLetterCount(playlistSyncId: String): Int =
        ops.count { it.playlistSyncId == playlistSyncId && it.status == QueuedPlaylistOp.STATUS_DEAD_LETTER }

    override suspend fun enqueueOp(op: QueuedPlaylistOp) {
        ops.removeAll { it.mutationId == op.mutationId }
        ops.add(op)
    }

    override suspend fun markAcked(mutationId: String) {
        ops.removeAll { it.mutationId == mutationId }
    }

    override suspend fun markPlaylistDeadLetter(
        playlistSyncId: String,
        errorCode: String,
    ) {
        for (i in ops.indices) {
            val cur = ops[i]
            if (cur.playlistSyncId == playlistSyncId && cur.status != QueuedPlaylistOp.STATUS_DEAD_LETTER) {
                ops[i] = cur.copy(status = QueuedPlaylistOp.STATUS_DEAD_LETTER, errorCode = errorCode)
            }
        }
    }

    override suspend fun setAccessState(
        playlistSyncId: String,
        state: PlaylistSyncAccessState,
        role: String?,
        isCollaborative: Boolean?,
        memberCount: Int?,
    ) {
        accessStates[playlistSyncId] = state
    }

    override suspend fun applySnapshot(snapshot: PlaneGSnapshotResponse) {
        val id = snapshot.playlist?.id ?: return
        snapshots[id] = snapshot
        cursors[id] = snapshot.snapshotSeq
        accessStates[id] =
            if (snapshot.playlist?.deleted == true) {
                PlaylistSyncAccessState.TRASHED
            } else {
                PlaylistSyncAccessState.ACTIVE
            }
    }

    override suspend fun applyDeltaOp(
        playlistSyncId: String,
        op: PlaneGOplogEntryDto,
    ): Boolean {
        appliedDeltas.add(playlistSyncId to op)
        if (op.opKind == "playlist_deleted") {
            accessStates[playlistSyncId] = PlaylistSyncAccessState.TRASHED
        } else if (op.opKind == "playlist_restored") {
            return false // Trigger snapshot re-hydration
        }
        return true
    }

    override suspend fun cloneRevokedToPersonal(
        revokedSyncId: String,
        newSyncId: String,
        newOwnerId: String,
        newTitle: String,
    ): Boolean {
        clonedPersonalPlaylists.add(newSyncId)
        ops.removeAll { it.playlistSyncId == revokedSyncId }
        accessStates.remove(revokedSyncId)
        cursors.remove(revokedSyncId)
        return true
    }

    override suspend fun discardRevoked(revokedSyncId: String) {
        ops.removeAll { it.playlistSyncId == revokedSyncId }
        accessStates.remove(revokedSyncId)
        cursors.remove(revokedSyncId)
    }

    override suspend fun resetForAccountSwitch(newUserId: String?) {
        cursors.clear()
        ops.clear()
        accessStates.clear()
        snapshots.clear()
        appliedDeltas.clear()
    }
}
