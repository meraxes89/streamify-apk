package com.streamify.sync.playlist

import com.streamify.supabase.v5.PlaneGRealtimeClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map

data class PlaylistDoorbellPing(
    val playlistId: String,
    val headSeq: Long,
)

/**
 * Content-free Realtime doorbell interface. Pull-Only fallback uses [NoOpPlaylistRealtimeDoorbell];
 * Phase 3 wires [KtorPlaylistRealtimeDoorbell] over [PlaneGRealtimeClient] without touching
 * [PlaylistSyncEngine].
 */
interface PlaylistRealtimeDoorbell {
    fun observePings(playlistIds: Set<String>): Flow<PlaylistDoorbellPing>

    suspend fun unsubscribe()
}

class NoOpPlaylistRealtimeDoorbell : PlaylistRealtimeDoorbell {
    override fun observePings(playlistIds: Set<String>): Flow<PlaylistDoorbellPing> = emptyFlow()

    override suspend fun unsubscribe() {
        client.disconnect()
    }
}

class KtorPlaylistRealtimeDoorbell(
    private val client: PlaneGRealtimeClient,
) : PlaylistRealtimeDoorbell {
    override fun observePings(playlistIds: Set<String>): Flow<PlaylistDoorbellPing> =
        client.observeHeadSeqPings(playlistIds).map { event ->
            PlaylistDoorbellPing(
                playlistId = event.playlistId,
                headSeq = event.headSeq,
            )
        }

    override suspend fun unsubscribe() {
        client.disconnect()
    }
}
