package com.maxrave.simpmusic.viewModel.base

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.maxrave.common.Config
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.streams.YouTubeWatchEndpoint
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.utils.isRadioQueueId
import com.maxrave.logger.LogLevel
import com.maxrave.logger.Logger
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import multiplatform.network.cmptoast.ToastDuration
import multiplatform.network.cmptoast.ToastGravity
import multiplatform.network.cmptoast.showToast
import org.jetbrains.compose.resources.StringResource
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.error
import simpmusic.composeapp.generated.resources.loading

abstract class BaseViewModel :
    ViewModel(),
    KoinComponent {
    protected val mediaPlayerHandler: MediaPlayerHandler by inject<MediaPlayerHandler>()
    protected val playbackGateway: com.streamify.continuity.router.PlaybackGateway? by lazy {
        getKoin().getOrNull()
    }

    /**
     * Get now playing video id
     * If empty, no video is playing
     */
    val nowPlayingVideoId: StateFlow<String> by lazy {
        combine(mediaPlayerHandler.nowPlayingState, mediaPlayerHandler.controlState) { nowPlayingState, controlState ->
            if (controlState.isPlaying) {
                nowPlayingState.songEntity?.videoId ?: ""
            } else {
                ""
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")
    }

    /**
     * Tag for logging
     */
    protected val tag: String = this::class.simpleName ?: "BaseViewModel"

    /**
     * Log with viewModel tag
     */
    protected fun log(
        message: String,
        logType: LogLevel = LogLevel.DEBUG,
    ) {
        when (logType) {
            LogLevel.DEBUG -> Logger.d(tag, message)
            LogLevel.INFO -> Logger.i(tag, message)
            LogLevel.WARN -> Logger.w(tag, message)
            LogLevel.ERROR -> Logger.e(tag, message)
        }
    }

    /**
     * Cancel all jobs
     */
    override fun onCleared() {
        super.onCleared()
        viewModelScope.cancel()
        log("ViewModel cleared", LogLevel.WARN)
    }

    fun makeToast(message: String?) {
        showToast(
            message = message ?: "NO MESSAGE",
            duration = ToastDuration.Short,
            gravity = ToastGravity.Bottom,
        )
    }

    protected fun getString(resId: StringResource): String =
        runBlocking {
            org.jetbrains.compose.resources
                .getString(resId)
        }

    protected suspend fun resolveString(resId: StringResource): String =
        org.jetbrains.compose.resources
            .getString(resId)

    // Loading dialog - initialized without runBlocking; UI renders localized fallback when message is empty
    private val _showLoadingDialog: MutableStateFlow<Pair<Boolean, String>> = MutableStateFlow(false to "")
    val showLoadingDialog: StateFlow<Pair<Boolean, String>> get() = _showLoadingDialog

    fun showLoadingDialog(message: String? = null) {
        _showLoadingDialog.value = true to (message ?: "")
    }

    fun hideLoadingDialog() {
        _showLoadingDialog.value = false to ""
    }

    /**
     * Communicate with SimpleMediaServiceHandler to load media item
     */
    fun setQueueData(queueData: QueueData.Data) {
        val gateway = playbackGateway
        if (gateway != null) {
            gateway.setQueueData(queueData)
        } else {
            mediaPlayerHandler.reset()
            mediaPlayerHandler.setQueueData(queueData)
        }
    }

    fun <T> loadMediaItem(
        anyTrack: T,
        type: String,
        index: Int? = null,
    ) {
        viewModelScope.launch {
            val gateway = playbackGateway
            if (gateway != null) {
                gateway.loadMediaItem(
                    anyTrack = anyTrack,
                    type = type,
                    index = index,
                )
            } else {
                mediaPlayerHandler.loadMediaItem(
                    anyTrack = anyTrack,
                    type = type,
                    index = index,
                )
            }
        }
    }

    fun shufflePlaylist(firstPlayIndex: Int = 0) {
        val gateway = playbackGateway
        if (gateway != null) {
            gateway.shufflePlaylist(firstPlayIndex)
        } else {
            mediaPlayerHandler.shufflePlaylist(firstPlayIndex)
        }
    }

    private val playbackSongRepository: SongRepository by inject<SongRepository>()

    /**
     * Plays what a YouTube play button points at, as the queue `/next` returns for it: a song's
     * radio (an `RD…` id), or a playlist, an album, a shelf's "Play all" as a plain list. Used by
     * Home's card play buttons and shelf headers, so they never need to open a page first.
     */
    fun playFromEndpoint(
        endpoint: YouTubeWatchEndpoint,
        name: String,
    ) {
        viewModelScope.launch {
            playbackSongRepository.getRadioFromEndpoint(endpoint).collectLatest { res ->
                val tracks = res.data?.first
                if (res is Resource.Success && !tracks.isNullOrEmpty()) {
                    val isRadio = endpoint.playlistId?.isRadioQueueId() == true
                    setQueueData(
                        QueueData.Data(
                            listTracks = tracks.toCollection(arrayListOf<Track>()),
                            firstPlayedTrack = tracks.first(),
                            playlistId = endpoint.playlistId,
                            playlistName = name,
                            playlistType = if (isRadio) PlaylistType.RADIO else PlaylistType.PLAYLIST,
                            continuation = res.data?.second,
                        ),
                    )
                    loadMediaItem(tracks.first(), if (isRadio) Config.RADIO_CLICK else Config.PLAYLIST_CLICK, 0)
                } else {
                    makeToast(res.message ?: getString(Res.string.error))
                }
            }
        }
    }
}