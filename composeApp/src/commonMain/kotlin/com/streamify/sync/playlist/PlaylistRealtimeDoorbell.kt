package com.streamify.sync.playlist

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

data class PlaylistDoorbellPing(
    val playlistId: String,
    val headSeq: Long,
)

/**
 * Content-free Realtime doorbell interface. Per the M1 spike, v1 uses [NoOpPlaylistRealtimeDoorbell]
 * (Pull-Only via `sync_playlist_heads` + 30s active-screen poll). Phase 3 can swap in a Ktor WS
 * implementation without touching [PlaylistSyncEngine].
 */
interface PlaylistRealtimeDoorbell {
    fun observePings(playlistIds: Set<String>): Flow<PlaylistDoorbellPing>

    suspend fun unsubscribe()
}

class NoOpPlaylistRealtimeDoorbell : PlaylistRealtimeDoorbell {
    override fun observePings(playlistIds: Set<String>): Flow<PlaylistDoorbellPing> = emptyFlow()

    override suspend fun unsubscribe() = Unit
}
