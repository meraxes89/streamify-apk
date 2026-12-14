package com.streamify.analytics

import com.maxrave.common.PlaybackTelemetrySink
import com.streamify.playback.PlaybackOrigin
import com.streamify.playback.PlaybackOriginGate

/**
 * Single multiplexer registered with `PlaybackTelemetryBridge` at startup so synchronous player
 * callbacks fan out cleanly without locks or listener lists inside `core/`.
 *
 * Strictly quarantines [PlaybackOrigin.VAULT_PRIVATE] playback from reaching
 * [PlaybackAnalyticsRecorder], WAL checkpoints, `playback_event`, or `ListeningTelemetrySpine`.
 */
class StreamifyTelemetryMultiplexer(
    private val analyticsRecorder: PlaybackAnalyticsRecorder,
    private val originGate: PlaybackOriginGate = PlaybackOriginGate.shared,
) : PlaybackTelemetrySink {
    override fun onTrackChanged(
        mediaId: String?,
        durationMs: Long,
    ) {
        if (originGate.isVaultPrivateMedia(mediaId)) {
            // Seal any preceding catalog track cleanly, but never register the Vault media ID.
            analyticsRecorder.onTrackChanged(null, 0L)
            return
        }
        analyticsRecorder.onTrackChanged(mediaId, durationMs)
    }

    override fun onIsPlayingChanged(
        isPlaying: Boolean,
        durationMs: Long,
    ) {
        if (originGate.currentOrigin() == PlaybackOrigin.VAULT_PRIVATE) return
        analyticsRecorder.onIsPlayingChanged(isPlaying, durationMs)
    }

    override fun onTrackEnded(
        mediaId: String?,
        durationMs: Long,
    ) {
        if (originGate.isVaultPrivateMedia(mediaId)) return
        analyticsRecorder.onTrackEnded(mediaId, durationMs)
    }
}