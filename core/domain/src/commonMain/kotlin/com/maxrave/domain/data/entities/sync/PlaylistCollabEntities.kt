package com.maxrave.domain.data.entities.sync

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "playlist_member_cache",
    primaryKeys = ["playlistSyncId", "userId"],
)
data class PlaylistMemberCacheEntity(
    val playlistSyncId: String,
    val userId: String,
    val role: String,
    val displayName: String? = null,
    val avatarUrl: String? = null,
    val addedByUserId: String? = null,
    val joinedAtEpochMs: Long = 0L,
)

@Entity(tableName = "playlist_sync_cursor")
data class PlaylistSyncCursorEntity(
    @PrimaryKey val playlistSyncId: String,
    val lastSeenSeq: Long = 0L,
    val lastSyncedAtEpochMs: Long = 0L,
)

@Entity(
    tableName = "playlist_outbox_op",
    indices = [
        Index(value = ["playlistSyncId", "status", "createdAtEpochMs"]),
    ],
)
data class PlaylistOutboxOpEntity(
    @PrimaryKey val mutationId: String,
    val playlistSyncId: String,
    val opKind: String,
    val targetKey: String,
    val payloadJson: String,
    val expectedEntryEpoch: Long? = null,
    val hlc: Long,
    val deviceId: String,
    val status: String = STATUS_PENDING,
    val errorCode: String? = null,
    val retryCount: Int = 0,
    val createdAtEpochMs: Long,
) {
    companion object {
        const val STATUS_PENDING = "pending"
        const val STATUS_IN_FLIGHT = "in_flight"
        const val STATUS_DEAD_LETTER = "dead_letter"
    }
}
