package com.maxrave.data.mediaservice.coordinators

import com.maxrave.data.mediaservice.RichPresenceClient
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.manager.DataStoreManager.Values.TRUE
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.repository.SongRepository
import com.maxrave.logger.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Immutable snapshot captured synchronously during `onSessionReleasing` before players tear down. */
internal data class PlaybackPersistenceSnapshot(
    val videoId: String?,
    val positionMs: Long,
    val queueState: QueueData.StateSource,
    val playlistName: String,
    val tracks: ArrayList<Track>,
    val shuffleEnabled: Boolean,
    val repeatMode: Int,
)

/**
 * Owns non-blocking teardown persistence on `PROCESS_SCOPE`, Discord RPC teardown, and
 * social/analytics jobs extracted from `MediaServiceHandlerImpl` (S06 Part 2 PR 5).
 */
internal class PlaybackPersistenceCoordinator(
    private val dataStoreManager: DataStoreManager,
    private val songRepository: SongRepository,
    private val processScope: CoroutineScope,
) {
    @Volatile
    var discordRPC: RichPresenceClient? = null

    var toggleLikeJob: Job? = null
    var jobWatchtime: Job? = null
    var rpcSenderJob: Job? = null

    fun persistSnapshotAsync(snapshot: PlaybackPersistenceSnapshot) {
        processScope.launch(Dispatchers.IO) {
            withTimeoutOrNull(PERSISTENCE_TIMEOUT_MS) {
                runCatching {
                    if (snapshot.videoId != null && snapshot.queueState == QueueData.StateSource.STATE_INITIALIZED) {
                        dataStoreManager.saveRecentSong(snapshot.videoId, snapshot.positionMs)
                        dataStoreManager.setPlaylistFromSaved(snapshot.playlistName)
                        songRepository.recoverQueue(snapshot.tracks)
                    }
                    if (dataStoreManager.saveStateOfPlayback.first() == TRUE) {
                        dataStoreManager.recoverShuffleAndRepeatKey(snapshot.shuffleEnabled, snapshot.repeatMode)
                    }
                }.onFailure { e ->
                    Logger.e("ServiceHandler", "Error persisting playback snapshot: ${e.message}")
                }
            }
        }
    }

    fun disconnectDiscordRpcAsync() {
        val rpcToClose = discordRPC
        discordRPC = null
        if (rpcToClose == null) return
        processScope.launch(Dispatchers.IO) {
            withTimeoutOrNull(PERSISTENCE_TIMEOUT_MS) {
                runCatching {
                    if (rpcToClose.isRpcRunning()) {
                        rpcToClose.closeRPC()
                    }
                }
            }
        }
    }

    fun cancelJobs() {
        toggleLikeJob?.cancel()
        toggleLikeJob = null
        jobWatchtime?.cancel()
        jobWatchtime = null
        rpcSenderJob?.cancel()
        rpcSenderJob = null
    }

    companion object {
        private const val PERSISTENCE_TIMEOUT_MS = 3_000L
    }
}
