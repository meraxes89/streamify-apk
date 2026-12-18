package com.maxrave.data.mediaservice.coordinators

import com.maxrave.domain.data.player.GenericCastState
import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.data.player.PlayerConstants
import com.maxrave.domain.mediaservice.handler.ControlState
import com.maxrave.domain.mediaservice.handler.RepeatState
import com.maxrave.domain.mediaservice.handler.SimpleMediaState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Owns derived playback UI state, unified [LoadingState], and projection jobs
 * extracted from `MediaServiceHandlerImpl` (S06 Part 2 PR 5).
 */
internal class PlaybackStateProjector {
    enum class LoadingState {
        IDLE,
        RESOLVING,
        BUFFERING,
    }

    val simpleMediaState = MutableStateFlow<SimpleMediaState>(SimpleMediaState.Initial)
    val nowPlaying = MutableStateFlow<GenericMediaItem?>(null)
    val controlState =
        MutableStateFlow(
            ControlState(
                isPlaying = false,
                isShuffle = false,
                repeatState = RepeatState.None,
                isLiked = false,
                isNextAvailable = false,
                isPreviousAvailable = false,
                isCrossfading = false,
                volume = 1f,
            ),
        )
    val currentSongIndex = MutableStateFlow(0)
    val castState = MutableStateFlow(GenericCastState.NOT_CASTING)

    @Volatile
    var loadingState: LoadingState = LoadingState.IDLE

    var progressJob: Job? = null
    var bufferedJob: Job? = null
    var updateNotificationJob: Job? = null

    fun setLoadingState(
        next: LoadingState,
        bufferedPercentage: Int = 0,
        durationMs: Long = 0L,
        positionMs: Long = 0L,
    ) {
        loadingState = next
        simpleMediaState.value =
            when (next) {
                LoadingState.IDLE -> SimpleMediaState.Ready(durationMs)
                LoadingState.RESOLVING -> SimpleMediaState.Loading(bufferedPercentage, durationMs)
                LoadingState.BUFFERING -> SimpleMediaState.Buffering(positionMs)
            }
    }

    fun hydrateFromSnapshot(
        currentItem: GenericMediaItem?,
        currentIndex: Int,
        isPlaying: Boolean,
        isShuffle: Boolean,
        repeatMode: Int,
        hasNext: Boolean,
        hasPrevious: Boolean,
    ) {
        nowPlaying.value = currentItem
        currentSongIndex.value = currentIndex
        val repeat =
            when (repeatMode) {
                PlayerConstants.REPEAT_MODE_ONE -> RepeatState.One
                PlayerConstants.REPEAT_MODE_ALL -> RepeatState.All
                else -> RepeatState.None
            }
        controlState.update {
            it.copy(
                isPlaying = isPlaying,
                isShuffle = isShuffle,
                repeatState = repeat,
                isNextAvailable = hasNext,
                isPreviousAvailable = hasPrevious,
            )
        }
    }

    fun cancelJobs() {
        progressJob?.cancel()
        progressJob = null
        bufferedJob?.cancel()
        bufferedJob = null
        updateNotificationJob?.cancel()
        updateNotificationJob = null
    }
}
