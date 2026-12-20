package com.maxrave.media3.video

import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.maxrave.domain.mediaservice.version.AudioClockEvent
import com.maxrave.domain.mediaservice.version.AudioClockSnapshot
import com.maxrave.domain.mediaservice.version.AudioMasterClock
import com.maxrave.domain.mediaservice.version.DiscontinuityReason
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Thin read-only [AudioMasterClock] adapter over the session [Player]
 * (typically `DelegatingForwardingPlayer`).
 *
 * Never mutates the player, never calls `swapDelegate()`, and continues
 * tracking seamlessly across fresh loads, precache promotions, crossfades,
 * and JioSaavn hot-swap promotions/rollbacks.
 */
@UnstableApi
class AudioMasterClockAdapter(
    private val playerProvider: () -> Player?,
    private val elapsedRealtimeMs: () -> Long = { SystemClock.elapsedRealtime() },
) : AudioMasterClock {
    private val _events = MutableSharedFlow<AudioClockEvent>(extraBufferCapacity = 32)
    override val events: SharedFlow<AudioClockEvent> = _events.asSharedFlow()

    private var attachedPlayer: Player? = null

    private val listener =
        object : Player.Listener {
            override fun onMediaItemTransition(
                mediaItem: androidx.media3.common.MediaItem?,
                reason: Int,
            ) {
                val player = attachedPlayer ?: return
                val id = mediaItem?.mediaId ?: return
                _events.tryEmit(
                    AudioClockEvent.TrackChanged(
                        mediaId = id,
                        videoType = mediaItem.mediaMetadata.description?.toString(),
                        durationMs = player.duration.takeIf { it > 0L } ?: 0L,
                    ),
                )
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                val id = attachedPlayer?.currentMediaItem?.mediaId ?: return
                val mappedReason =
                    when (reason) {
                        Player.DISCONTINUITY_REASON_SEEK -> DiscontinuityReason.USER_SEEK
                        Player.DISCONTINUITY_REASON_AUTO_TRANSITION -> DiscontinuityReason.OTHER
                        Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT -> DiscontinuityReason.OTHER
                        else -> DiscontinuityReason.OTHER
                    }
                _events.tryEmit(
                    AudioClockEvent.PositionDiscontinuity(
                        mediaId = id,
                        newPositionMs = newPosition.positionMs.coerceAtLeast(0L),
                        reason = mappedReason,
                    ),
                )
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                emitPlaybackState()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                emitPlaybackState()
            }

            override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                emitPlaybackState()
            }
        }

    fun attach() {
        val player = playerProvider() ?: return
        if (attachedPlayer === player) return
        attachedPlayer?.removeListener(listener)
        attachedPlayer = player
        player.addListener(listener)
    }

    fun detach() {
        attachedPlayer?.removeListener(listener)
        attachedPlayer = null
    }

    /** Optional hook for `CrossfadeExoPlayerAdapter` hot-swap promotion/rollback notifications. */
    fun notifyHotSwapPromotion(
        mediaId: String,
        positionMs: Long,
    ) {
        _events.tryEmit(
            AudioClockEvent.PositionDiscontinuity(
                mediaId = mediaId,
                newPositionMs = positionMs.coerceAtLeast(0L),
                reason = DiscontinuityReason.HOT_SWAP_PROMOTION,
            ),
        )
    }

    override fun snapshot(): AudioClockSnapshot? {
        val player = playerProvider() ?: return null
        val mediaId = player.currentMediaItem?.mediaId ?: return null
        return AudioClockSnapshot(
            mediaId = mediaId,
            positionMs = player.currentPosition.coerceAtLeast(0L),
            durationMs = player.duration.takeIf { it > 0L } ?: 0L,
            isPlaying = player.isPlaying,
            isBuffering = player.playbackState == Player.STATE_BUFFERING,
            playbackSpeed = player.playbackParameters.speed.takeIf { it > 0f } ?: 1f,
            capturedAtElapsedMs = elapsedRealtimeMs(),
        )
    }

    private fun emitPlaybackState() {
        val player = attachedPlayer ?: return
        _events.tryEmit(
            AudioClockEvent.PlaybackStateChanged(
                isPlaying = player.isPlaying,
                isBuffering = player.playbackState == Player.STATE_BUFFERING,
                playbackSpeed = player.playbackParameters.speed.takeIf { it > 0f } ?: 1f,
            ),
        )
    }
}