package com.maxrave.media3.cast

import androidx.media3.common.Player
import com.maxrave.domain.data.player.GenericMediaItem

/** Snapshot captured immediately before handing local playback over to a Cast receiver. */
data class CastHandoffSnapshot(
    val startIndex: Int,
    val startPositionMs: Long,
    val playWhenReady: Boolean,
)

/**
 * Narrow public seam decoupling [CastHandoffManager] from `CrossfadeExoPlayerAdapter`
 * (eliminating the `get<MediaPlayerInterface>() as CrossfadeExoPlayerAdapter` downcast).
 */
interface CastPlaybackPort {
    val isSessionActive: Boolean
    val forwardingPlayerRef: Player
    val currentMediaItemIndex: Int
    val mediaItemCount: Int
    val shuffleModeEnabled: Boolean
    val repeatMode: Int

    var castPlaybackRouter: ((Int, Long, Boolean) -> Unit)?

    fun hasNextMediaItem(): Boolean

    fun getMediaItemAt(index: Int): GenericMediaItem?

    fun captureHandoffSnapshot(): CastHandoffSnapshot?

    fun ensureSessionStarted()

    fun setCastActive(
        remotePlayer: Player?,
        deviceName: String?,
    )

    fun resumeLocalFromCastHandoff(
        resumeIndex: Int,
        positionMs: Long,
    )

    fun seekToNext()

    fun notifyRemoteIsPlaying(isPlaying: Boolean)

    fun notifyRemotePlaybackState(playbackState: Int)

    fun notifyRemoteTransition(playlistIndex: Int)
}
