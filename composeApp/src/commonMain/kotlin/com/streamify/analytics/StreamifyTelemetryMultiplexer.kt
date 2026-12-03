package com.streamify.analytics

import com.maxrave.common.PlaybackTelemetrySink

/**
 * Single multiplexer registered with `PlaybackTelemetryBridge` at startup so synchronous player
 * callbacks fan out cleanly without locks or listener lists inside `core/`.
 */
class StreamifyTelemetryMultiplexer(
    private val analyticsRecorder: PlaybackAnalyticsRecorder,
) : PlaybackTelemetrySink {
    override fun onTrackChanged(mediaId: String?, durationMs: Long) {
        analyticsRecorder.onTrackChanged(mediaId, durationMs)
    }

    override fun onIsPlayingChanged(isPlaying: Boolean, durationMs: Long) {
        analyticsRecorder.onIsPlayingChanged(isPlaying, durationMs)
    }

    override fun onTrackEnded(mediaId: String?, durationMs: Long) {
        analyticsRecorder.onTrackEnded(mediaId, durationMs)
    }
}
