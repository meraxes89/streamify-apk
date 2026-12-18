package com.maxrave.domain.mediaservice.roles

import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.data.player.PlayerError
import com.maxrave.domain.mediaservice.arbiter.CommandResult
import com.maxrave.domain.mediaservice.arbiter.CommandSource
import com.maxrave.domain.mediaservice.arbiter.PlaybackLease
import com.maxrave.domain.mediaservice.handler.ControlState
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.mediaservice.handler.SimpleMediaState
import com.maxrave.domain.mediaservice.handler.ToastType
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Snapshot combining the current queue payload with its monotonic arbiter `queueEpoch`. */
data class VersionedQueueState(
    val queueData: QueueData?,
    val queueEpoch: Long,
)

/** Role 1: Read-only playback state surface for ViewModels, Composables, widgets, and bridges. */
interface PlaybackStateReader {
    val playbackState: StateFlow<SimpleMediaState>
    val queueState: StateFlow<VersionedQueueState>
    val nowPlaying: StateFlow<GenericMediaItem?>
    val controlState: StateFlow<ControlState>
    val activeLease: StateFlow<PlaybackLease>
}

/** Role 2: Synchronous transport controls routed through `PlaybackCommandArbiter`. */
interface TransportController {
    fun play(source: CommandSource = CommandSource.UI): CommandResult

    fun pause(source: CommandSource = CommandSource.UI): CommandResult

    fun stop(source: CommandSource = CommandSource.UI): CommandResult

    fun seekTo(
        positionMs: Long,
        source: CommandSource = CommandSource.UI,
    ): CommandResult

    fun skipNext(source: CommandSource = CommandSource.UI): CommandResult

    fun skipPrevious(source: CommandSource = CommandSource.UI): CommandResult

    fun setRepeatMode(
        repeatMode: Int,
        source: CommandSource = CommandSource.UI,
    ): CommandResult

    fun setShuffleMode(
        enabled: Boolean,
        source: CommandSource = CommandSource.UI,
    ): CommandResult

    fun setPlaybackSpeed(
        speed: Float,
        pitch: Float = 1.0f,
        source: CommandSource = CommandSource.UI,
    ): CommandResult
}

/** Role 3: Epoch-fenced queue mutations routed through `PlaybackCommandArbiter`. */
interface QueueController {
    fun replaceQueue(
        items: List<GenericMediaItem>,
        startIndex: Int = 0,
        playWhenReady: Boolean = true,
        source: CommandSource = CommandSource.UI,
    ): CommandResult

    fun addItems(
        items: List<GenericMediaItem>,
        playWhenReady: Boolean = false,
        source: CommandSource = CommandSource.UI,
    ): CommandResult

    fun removeItem(
        index: Int,
        expectedQueueEpoch: Long? = null,
        source: CommandSource = CommandSource.UI,
    ): CommandResult

    fun moveItem(
        fromIndex: Int,
        toIndex: Int,
        expectedQueueEpoch: Long? = null,
        source: CommandSource = CommandSource.UI,
    ): CommandResult

    fun playIndex(
        index: Int,
        expectedQueueEpoch: Long? = null,
        source: CommandSource = CommandSource.UI,
    ): CommandResult

    fun clearQueue(source: CommandSource = CommandSource.UI): CommandResult
}

/** Role 4: Volume, sleep timer, and DSP settings isolated from transport/queue. */
interface AudioEffectsController {
    fun setMasterVolume(
        volume: Float,
        source: CommandSource = CommandSource.UI,
    ): CommandResult

    fun startSleepTimer(minutes: Int)

    fun stopSleepTimer()

    fun resetCrossfade()
}

/** One-shot UI events replacing mutable `pushPlayerError` / `showToast` callback vars. */
sealed interface PlaybackUiEvent {
    data class Error(
        val error: PlayerError,
    ) : PlaybackUiEvent

    data class Toast(
        val type: ToastType,
    ) : PlaybackUiEvent
}

/** Role 5: Bounded event bus for playback errors and toast messages. */
interface PlaybackEventBus {
    val uiEvents: SharedFlow<PlaybackUiEvent>

    fun emit(event: PlaybackUiEvent)
}

/** Default bounded [PlaybackEventBus] (`extraBufferCapacity = 16`, `DROP_OLDEST`). */
class MutablePlaybackEventBus : PlaybackEventBus {
    private val _uiEvents =
        MutableSharedFlow<PlaybackUiEvent>(
            extraBufferCapacity = DEFAULT_BUFFER_CAPACITY,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    override val uiEvents: SharedFlow<PlaybackUiEvent> = _uiEvents.asSharedFlow()

    override fun emit(event: PlaybackUiEvent) {
        _uiEvents.tryEmit(event)
    }

    companion object {
        const val DEFAULT_BUFFER_CAPACITY = 16
    }
}
