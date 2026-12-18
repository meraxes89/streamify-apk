package com.maxrave.data.mediaservice

import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.data.player.GenericPlaybackParameters
import com.maxrave.domain.mediaservice.arbiter.CommandEnvelope
import com.maxrave.domain.mediaservice.arbiter.CommandResult
import com.maxrave.domain.mediaservice.arbiter.CommandSource
import com.maxrave.domain.mediaservice.arbiter.PlaybackCommand
import com.maxrave.domain.mediaservice.arbiter.PlaybackCommandArbiter
import com.maxrave.domain.mediaservice.arbiter.PlaybackLease
import com.maxrave.domain.mediaservice.handler.ControlState
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.SimpleMediaState
import com.maxrave.domain.mediaservice.roles.AudioEffectsController
import com.maxrave.domain.mediaservice.roles.MutablePlaybackEventBus
import com.maxrave.domain.mediaservice.roles.PlaybackEventBus
import com.maxrave.domain.mediaservice.roles.PlaybackStateReader
import com.maxrave.domain.mediaservice.roles.PlaybackUiEvent
import com.maxrave.domain.mediaservice.roles.QueueController
import com.maxrave.domain.mediaservice.roles.TransportController
import com.maxrave.domain.mediaservice.roles.VersionedQueueState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * Common strangler facade sitting in front of any platform [MediaPlayerHandler].
 *
 * Gives Android, Desktop, iOS, and WasmJS immediate access to [PlaybackCommandArbiter],
 * lease enforcement, `queueEpoch` fencing, and the 5 narrow role interfaces with zero
 * simultaneous per-platform rewrites.
 */
class ArbiterPlaybackFacade(
    private val delegate: MediaPlayerHandler,
    val arbiter: PlaybackCommandArbiter,
    scope: CoroutineScope,
    private val eventBus: PlaybackEventBus = MutablePlaybackEventBus(),
) : PlaybackStateReader,
    TransportController,
    QueueController,
    AudioEffectsController,
    PlaybackEventBus by eventBus {
    override val playbackState: StateFlow<SimpleMediaState> = delegate.simpleMediaState
    override val nowPlaying: StateFlow<GenericMediaItem?> = delegate.nowPlaying
    override val controlState: StateFlow<ControlState> = delegate.controlState
    override val activeLease: StateFlow<PlaybackLease> = arbiter.activeLease

    override val queueState: StateFlow<VersionedQueueState> =
        combine(delegate.queueData, arbiter.queueEpoch) { queue, epoch ->
            VersionedQueueState(queueData = queue, queueEpoch = epoch)
        }.stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = VersionedQueueState(queueData = delegate.queueData.value, queueEpoch = arbiter.queueEpoch.value),
        )

    fun acquireLease(
        lease: PlaybackLease,
        source: CommandSource,
    ): CommandResult = arbiter.dispatch(CommandEnvelope(source = source, command = PlaybackCommand.AcquireLease(lease)))

    fun releaseLease(
        lease: PlaybackLease,
        source: CommandSource,
    ): CommandResult = arbiter.dispatch(CommandEnvelope(source = source, command = PlaybackCommand.ReleaseLease(lease)))

    fun transferToLocal(source: CommandSource = CommandSource.UI): CommandResult =
        arbiter.dispatch(CommandEnvelope(source = source, command = PlaybackCommand.TransferToLocal))

    override fun play(source: CommandSource): CommandResult =
        arbiter.dispatch(CommandEnvelope(source = source, command = PlaybackCommand.Play)) {
            delegate.player.play()
        }

    override fun pause(source: CommandSource): CommandResult =
        arbiter.dispatch(CommandEnvelope(source = source, command = PlaybackCommand.Pause)) {
            delegate.player.pause()
        }

    override fun stop(source: CommandSource): CommandResult =
        arbiter.dispatch(CommandEnvelope(source = source, command = PlaybackCommand.Stop)) {
            delegate.player.stop()
        }

    override fun seekTo(
        positionMs: Long,
        source: CommandSource,
    ): CommandResult =
        arbiter.dispatch(CommandEnvelope(source = source, command = PlaybackCommand.SeekTo(positionMs))) {
            delegate.player.seekTo(positionMs.coerceAtLeast(0L))
        }

    override fun skipNext(source: CommandSource): CommandResult =
        arbiter.dispatch(CommandEnvelope(source = source, command = PlaybackCommand.SkipNext)) {
            delegate.player.seekToNext()
        }

    override fun skipPrevious(source: CommandSource): CommandResult =
        arbiter.dispatch(CommandEnvelope(source = source, command = PlaybackCommand.SkipPrevious)) {
            delegate.player.seekToPrevious()
        }

    override fun setRepeatMode(
        repeatMode: Int,
        source: CommandSource,
    ): CommandResult =
        arbiter.dispatch(CommandEnvelope(source = source, command = PlaybackCommand.SetRepeatMode(repeatMode))) {
            delegate.player.repeatMode = repeatMode
        }

    override fun setShuffleMode(
        enabled: Boolean,
        source: CommandSource,
    ): CommandResult =
        arbiter.dispatch(CommandEnvelope(source = source, command = PlaybackCommand.SetShuffleMode(enabled))) {
            delegate.player.shuffleModeEnabled = enabled
        }

    override fun setPlaybackSpeed(
        speed: Float,
        pitch: Float,
        source: CommandSource,
    ): CommandResult =
        arbiter.dispatch(CommandEnvelope(source = source, command = PlaybackCommand.SetPlaybackSpeed(speed, pitch))) {
            delegate.player.playbackParameters = GenericPlaybackParameters(speed = speed, pitch = pitch)
        }

    override fun replaceQueue(
        items: List<GenericMediaItem>,
        startIndex: Int,
        playWhenReady: Boolean,
        source: CommandSource,
    ): CommandResult =
        arbiter.dispatch(
            CommandEnvelope(
                source = source,
                command = PlaybackCommand.ReplaceQueue(items, startIndex, playWhenReady),
            ),
        ) {
            delegate.clearMediaItems()
            if (items.isNotEmpty()) {
                delegate.addMediaItemList(items)
                val targetIndex = startIndex.coerceIn(0, items.lastIndex)
                delegate.playMediaItemInMediaSource(targetIndex)
                if (!playWhenReady) {
                    delegate.player.pause()
                }
            }
        }

    override fun addItems(
        items: List<GenericMediaItem>,
        playWhenReady: Boolean,
        source: CommandSource,
    ): CommandResult =
        arbiter.dispatch(CommandEnvelope(source = source, command = PlaybackCommand.AddItems(items, playWhenReady))) {
            if (items.size == 1) {
                delegate.addMediaItem(items.first(), playWhenReady = playWhenReady)
            } else if (items.isNotEmpty()) {
                delegate.addMediaItemList(items)
            }
        }

    override fun removeItem(
        index: Int,
        expectedQueueEpoch: Long?,
        source: CommandSource,
    ): CommandResult =
        arbiter.dispatch(
            CommandEnvelope(
                source = source,
                command = PlaybackCommand.RemoveItem(index),
                expectedQueueEpoch = expectedQueueEpoch,
            ),
        ) {
            delegate.removeMediaItem(index)
        }

    override fun moveItem(
        fromIndex: Int,
        toIndex: Int,
        expectedQueueEpoch: Long?,
        source: CommandSource,
    ): CommandResult =
        arbiter.dispatch(
            CommandEnvelope(
                source = source,
                command = PlaybackCommand.MoveItem(fromIndex, toIndex),
                expectedQueueEpoch = expectedQueueEpoch,
            ),
        ) {
            delegate.player.moveMediaItem(fromIndex, toIndex)
        }

    override fun playIndex(
        index: Int,
        expectedQueueEpoch: Long?,
        source: CommandSource,
    ): CommandResult =
        arbiter.dispatch(
            CommandEnvelope(
                source = source,
                command = PlaybackCommand.PlayIndex(index),
                expectedQueueEpoch = expectedQueueEpoch,
            ),
        ) {
            delegate.playMediaItemInMediaSource(index)
        }

    override fun clearQueue(source: CommandSource): CommandResult =
        arbiter.dispatch(CommandEnvelope(source = source, command = PlaybackCommand.ClearQueue)) {
            delegate.clearMediaItems()
        }

    override fun setMasterVolume(
        volume: Float,
        source: CommandSource,
    ): CommandResult =
        arbiter.dispatch(CommandEnvelope(source = source, command = PlaybackCommand.SetVolume(volume))) {
            delegate.player.volume = volume.coerceIn(0f, 1f)
        }

    override fun startSleepTimer(minutes: Int) {
        delegate.sleepStart(minutes)
    }

    override fun stopSleepTimer() {
        delegate.sleepStop()
    }

    override fun resetCrossfade() {
        delegate.resetCrossfade()
    }

    fun emitError(error: com.maxrave.domain.data.player.PlayerError) {
        emit(PlaybackUiEvent.Error(error))
    }

    fun emitToast(type: com.maxrave.domain.mediaservice.handler.ToastType) {
        emit(PlaybackUiEvent.Toast(type))
    }
}
