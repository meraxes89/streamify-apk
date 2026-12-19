package com.streamify.continuity.router

import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.utils.toTrack
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.QueueData
import com.streamify.continuity.protocol.ConnectQueueWindowItem
import com.streamify.continuity.queue.FractionalQueueEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlin.time.Clock

/**
 * Single-chokepoint playback gateway in `composeApp/` above [MediaPlayerHandler].
 *
 * ViewModels and UI queue callers route through [PlaybackGateway] instead of calling
 * mutating methods on the local [MediaPlayerHandler] directly. When the session is in
 * `ConnectRole.CONTROLLER` (`surfaceRouter.isControllingNow`), commands are
 * translated to Connect remote commands without ever starting local audio.
 * In `IDLE`, `DORMANT`, and `ACTIVE_SPEAKER`, commands pass straight through to [localHandler].
 */
class PlaybackGateway(
    private val localHandler: MediaPlayerHandler,
    private val surfaceRouter: PlaybackSurfaceRouter,
) {
    private data class StagedQueue(
        val activeDeviceId: String?,
        val handoffEpoch: Long,
        val data: QueueData.Data,
    )

    data class GatewayState(
        val pendingQueue: StagedQueueSnapshot? = null,
        val staleEpochDiscardedCount: Long = 0L,
    )

    data class StagedQueueSnapshot(
        val activeDeviceId: String?,
        val handoffEpoch: Long,
    )

    private val _state = MutableStateFlow(GatewayState())
    val state: StateFlow<GatewayState> = _state.asStateFlow()

    // Kept strictly synchronized with _state via CAS update blocks (never naked @Volatile).
    private val pendingQueueRef = MutableStateFlow<StagedQueue?>(null)

    private val isRemoteControlling: Boolean
        get() = surfaceRouter.isControllingNow

    private fun stageQueue(entry: StagedQueue?) {
        pendingQueueRef.update { entry }
        _state.update {
            it.copy(
                pendingQueue = entry?.let { e -> StagedQueueSnapshot(e.activeDeviceId, e.handoffEpoch) },
            )
        }
    }

    private fun takePendingQueue(): StagedQueue? {
        val taken = pendingQueueRef.getAndUpdate { null }
        if (taken != null) {
            _state.update { it.copy(pendingQueue = null) }
        }
        return taken
    }

    private fun recordStaleEpochDiscard() {
        _state.update { it.copy(staleEpochDiscardedCount = it.staleEpochDiscardedCount + 1L) }
    }

    fun setQueueData(queueData: QueueData.Data) {
        if (isRemoteControlling) {
            stageQueue(
                StagedQueue(
                    activeDeviceId = surfaceRouter.currentActiveDeviceId,
                    handoffEpoch = surfaceRouter.currentHandoffEpoch,
                    data = queueData,
                ),
            )
            return
        }
        stageQueue(null)
        localHandler.reset()
        localHandler.setQueueData(queueData)
    }

    suspend fun <T> loadMediaItem(
        anyTrack: T,
        type: String,
        index: Int? = null,
    ) {
        val startEpoch = surfaceRouter.currentHandoffEpoch
        val startDeviceId = surfaceRouter.currentActiveDeviceId
        val wasRemote = isRemoteControlling
        val stagedEntry = takePendingQueue()
        val staged = stagedEntry?.takeIf {
            wasRemote &&
                it.activeDeviceId == startDeviceId &&
                it.handoffEpoch == startEpoch
        }?.data

        if (wasRemote) {
            val track = extractTrack(anyTrack) ?: return
            val routed = if (staged != null && staged.listTracks.isNotEmpty()) {
                val items = buildConnectQueueItems(staged.listTracks)
                surfaceRouter.onSetQueueAndPlayRequested(
                    queueTracks = items,
                    startTrackId = track.videoId,
                    sourceContext = resolveSourceContext(staged.playlistType, type),
                    sourceId = staged.playlistId,
                    startIndex = index,
                )
            } else {
                surfaceRouter.onPlayTrackRequested(
                    trackId = track.videoId,
                    trackSummary = track.toSingleConnectQueueWindowItem(),
                )
            }
            if (routed) return

            // Re-validate epoch after suspension: if control ownership flipped while awaiting
            // the remote RPC, drop the stale staged queue rather than starting local audio on
            // the wrong epoch.
            if (surfaceRouter.currentHandoffEpoch != startEpoch) {
                recordStaleEpochDiscard()
                return
            }
        }

        // When falling back locally (role flipped away from CONTROLLER), preserve the staged
        // queue so local playback keeps its full playlist context.
        stagedEntry?.takeIf { !wasRemote || it.handoffEpoch == surfaceRouter.currentHandoffEpoch }?.data?.let {
            localHandler.reset()
            localHandler.setQueueData(it)
        }
        localHandler.loadMediaItem(anyTrack = anyTrack, type = type, index = index)
    }

    suspend fun playNext(track: Track) {
        if (isRemoteControlling) {
            val routed = surfaceRouter.onQueueInsertRequested(
                items = listOf(track.toSingleConnectQueueWindowItem()),
                insertNext = true,
            )
            if (routed) return
        }
        localHandler.playNext(track)
    }

    suspend fun addToQueue(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        if (isRemoteControlling) {
            val routed = surfaceRouter.onQueueInsertRequested(
                items = buildConnectQueueItems(tracks),
                insertNext = false,
            )
            if (routed) return
        }
        localHandler.loadMoreCatalog(ArrayList(tracks), isAddToQueue = true)
    }

    suspend fun playMediaItemInMediaSource(
        index: Int,
        debounced: Boolean = false,
    ) {
        if (isRemoteControlling) {
            val routed = surfaceRouter.onPlayQueueIndexRequested(index = index, debounced = debounced)
            if (routed) return
        }
        localHandler.playMediaItemInMediaSource(index)
    }

    suspend fun swap(from: Int, to: Int) {
        if (isRemoteControlling && surfaceRouter.onQueueMoveRequested(from, to)) return
        localHandler.swap(from, to)
    }

    suspend fun moveItemUp(index: Int) {
        if (index <= 0) return
        if (isRemoteControlling && surfaceRouter.onQueueMoveRequested(index, index - 1)) return
        localHandler.moveItemUp(index)
    }

    suspend fun moveItemDown(index: Int) {
        if (isRemoteControlling && surfaceRouter.onQueueMoveRequested(index, index + 1)) return
        localHandler.moveItemDown(index)
    }

    suspend fun moveItemToPlayNext(index: Int) {
        if (isRemoteControlling && surfaceRouter.onQueueMoveToPlayNextRequested(index)) return
        localHandler.moveItemToPlayNext(index)
    }

    suspend fun removeMediaItem(index: Int) {
        if (isRemoteControlling && surfaceRouter.onQueueDeleteRequested(index)) return
        localHandler.removeMediaItem(index)
    }

    fun shufflePlaylist(firstPlayIndex: Int = 0) {
        val startEpoch = surfaceRouter.currentHandoffEpoch
        val startDeviceId = surfaceRouter.currentActiveDeviceId
        val wasRemote = isRemoteControlling
        val stagedEntry = takePendingQueue()
        val staged = stagedEntry?.takeIf {
            wasRemote &&
                it.activeDeviceId == startDeviceId &&
                it.handoffEpoch == startEpoch
        }?.data

        if (wasRemote) {
            val routed = if (staged != null && staged.listTracks.isNotEmpty()) {
                val shuffled = staged.listTracks.shuffled()
                val startIdx = firstPlayIndex.coerceIn(0, shuffled.lastIndex)
                val startTrack = shuffled[startIdx]
                val items = buildConnectQueueItems(shuffled)
                surfaceRouter.onSetQueueAndPlayRequested(
                    queueTracks = items,
                    startTrackId = startTrack.videoId,
                    sourceContext = resolveSourceContext(staged.playlistType, "SHUFFLE"),
                    sourceId = staged.playlistId,
                    startIndex = startIdx,
                )
            } else {
                surfaceRouter.onToggleShuffle()
            }
            if (routed) return
            if (surfaceRouter.currentHandoffEpoch != startEpoch) {
                recordStaleEpochDiscard()
                return
            }
        }

        stagedEntry?.takeIf { it.handoffEpoch == surfaceRouter.currentHandoffEpoch }?.data?.let {
            localHandler.reset()
            localHandler.setQueueData(it)
        }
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

    private fun buildConnectQueueItems(tracks: List<Track>): List<ConnectQueueWindowItem> {
        var prevKey: String? = null
        val nowMs = Clock.System.now().toEpochMilliseconds()
        return tracks.map { track ->
            val key = FractionalQueueEngine.keyBetween(prevKey, null)
            prevKey = key
            track.toConnectQueueWindowItem(
                queueItemId = FractionalQueueEngine.generateUuidV7(nowMs),
                sortKey = key,
            )
        }
    }

    private fun Track.toSingleConnectQueueWindowItem(): ConnectQueueWindowItem =
        toConnectQueueWindowItem(
            queueItemId = FractionalQueueEngine.generateUuidV7(Clock.System.now().toEpochMilliseconds()),
            sortKey = FractionalQueueEngine.keyBetween(null, null),
        )

    private fun Track.toConnectQueueWindowItem(
        queueItemId: String,
        sortKey: String,
    ): ConnectQueueWindowItem =
        ConnectQueueWindowItem(
            queueItemId = queueItemId,
            sortKey = sortKey,
            trackId = videoId,
            title = title,
            artist = artists?.joinToString(", ") { it.name }.orEmpty(),
            artworkUrl = thumbnails?.lastOrNull()?.url,
            durationMs = (durationSeconds ?: 0) * 1000L,
        )
}
