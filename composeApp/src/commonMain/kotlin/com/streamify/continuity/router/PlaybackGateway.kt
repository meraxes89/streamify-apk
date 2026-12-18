package com.streamify.continuity.router

import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.utils.toTrack
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.QueueData
import com.streamify.continuity.protocol.ConnectQueueWindowItem
import com.streamify.continuity.queue.FractionalQueueEngine
import kotlin.concurrent.Volatile

/**
 * Single-chokepoint playback gateway in `composeApp/` above [MediaPlayerHandler].
 *
 * ViewModels and UI queue callers route through [PlaybackGateway] instead of calling
 * mutating methods on the local [MediaPlayerHandler] directly. When the session is in
 * `ConnectRole.CONTROLLER` (`surfaceRouter.state.value.isRemoteControlling`), commands are
 * translated to Connect remote commands without ever starting local audio.
 * In `IDLE`, `DORMANT`, and `ACTIVE_SPEAKER`, commands pass straight through to [localHandler].
 */
class PlaybackGateway(
    private val localHandler: MediaPlayerHandler,
    private val surfaceRouter: PlaybackSurfaceRouter,
) {
    @Volatile
    private var pendingQueueData: QueueData.Data? = null

    private val isRemoteControlling: Boolean
        get() = surfaceRouter.state.value.isRemoteControlling

    fun setQueueData(queueData: QueueData.Data) {
        if (isRemoteControlling) {
            pendingQueueData = queueData
            return
        }
        pendingQueueData = null
        localHandler.reset()
        localHandler.setQueueData(queueData)
    }

    suspend fun <T> loadMediaItem(
        anyTrack: T,
        type: String,
        index: Int? = null,
    ) {
        if (isRemoteControlling) {
            val track = extractTrack(anyTrack) ?: return
            val staged = pendingQueueData
            pendingQueueData = null
            if (staged != null && staged.listTracks.isNotEmpty()) {
                val items = staged.listTracks.mapIndexed { i, t ->
                    t.toConnectQueueWindowItem(index = i)
                }
                surfaceRouter.onSetQueueAndPlayRequested(
                    queueTracks = items,
                    startTrackId = track.videoId,
                    sourceContext = resolveSourceContext(staged.playlistType, type),
                    sourceId = staged.playlistId,
                )
            } else {
                surfaceRouter.onPlayTrackRequested(
                    trackId = track.videoId,
                    trackSummary = track.toConnectQueueWindowItem(),
                )
            }
            return
        }
        pendingQueueData = null
        localHandler.loadMediaItem(anyTrack = anyTrack, type = type, index = index)
    }

    suspend fun playNext(track: Track) {
        if (isRemoteControlling) {
            surfaceRouter.onQueueInsertRequested(
                items = listOf(track.toConnectQueueWindowItem()),
                insertNext = true,
            )
            return
        }
        localHandler.playNext(track)
    }

    suspend fun addToQueue(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        if (isRemoteControlling) {
            surfaceRouter.onQueueInsertRequested(
                items = tracks.mapIndexed { i, t -> t.toConnectQueueWindowItem(index = i) },
                insertNext = false,
            )
            return
        }
        localHandler.loadMoreCatalog(ArrayList(tracks), isAddToQueue = true)
    }

    suspend fun playMediaItemInMediaSource(
        index: Int,
        debounced: Boolean = false,
    ) {
        if (isRemoteControlling) {
            surfaceRouter.onPlayQueueIndexRequested(index = index, debounced = debounced)
            return
        }
        localHandler.playMediaItemInMediaSource(index)
    }

    fun shufflePlaylist(firstPlayIndex: Int = 0) {
        if (isRemoteControlling) {
            val staged = pendingQueueData
            pendingQueueData = null
            if (staged != null && staged.listTracks.isNotEmpty()) {
                val shuffled = staged.listTracks.shuffled()
                val startTrack = shuffled.getOrNull(firstPlayIndex.coerceIn(0, shuffled.lastIndex))
                    ?: shuffled.first()
                val items = shuffled.mapIndexed { i, t -> t.toConnectQueueWindowItem(index = i) }
                surfaceRouter.onSetQueueAndPlayRequested(
                    queueTracks = items,
                    startTrackId = startTrack.videoId,
                    sourceContext = resolveSourceContext(staged.playlistType, "SHUFFLE"),
                    sourceId = staged.playlistId,
                )
            } else {
                surfaceRouter.onToggleShuffle()
            }
            return
        }
        pendingQueueData = null
        localHandler.shufflePlaylist(firstPlayIndex)
    }

    private fun extractTrack(anyTrack: Any?): Track? = when (anyTrack) {
        is Track -> anyTrack
        is SongEntity -> anyTrack.toTrack()
        else -> null
    }

    private fun resolveSourceContext(
        playlistType: PlaylistType?,
        fallbackType: String,
    ): String = when (playlistType) {
        PlaylistType.ALBUM -> "ALBUM"
        PlaylistType.PLAYLIST -> "PLAYLIST"
        PlaylistType.LOCAL_PLAYLIST -> "LOCAL_PLAYLIST"
        PlaylistType.RADIO -> "RADIO"
        null -> fallbackType
    }

    private fun Track.toConnectQueueWindowItem(index: Int = 0): ConnectQueueWindowItem =
        ConnectQueueWindowItem(
            queueItemId = videoId,
            sortKey = FractionalQueueEngine.keyBetween(null, null) + "_$index",
            trackId = videoId,
            title = title,
            artist = artists?.joinToString(", ") { it.name }.orEmpty(),
            artworkUrl = thumbnails?.lastOrNull()?.url,
            durationMs = (durationSeconds ?: 0) * 1000L,
        )
}
