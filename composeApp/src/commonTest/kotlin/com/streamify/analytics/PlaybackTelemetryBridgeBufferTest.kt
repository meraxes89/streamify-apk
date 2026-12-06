package com.streamify.analytics

import com.maxrave.common.PlaybackTelemetryBridge
import com.maxrave.common.PlaybackTelemetrySink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlaybackTelemetryBridgeBufferTest {

    @Test
    fun `pre attach events are buffered in order and drained on attach`() {
        val received = mutableListOf<String>()
        val sink = object : PlaybackTelemetrySink {
            override fun onTrackChanged(mediaId: String?, durationMs: Long) {
                received += "track:$mediaId:$durationMs"
            }

            override fun onIsPlayingChanged(isPlaying: Boolean, durationMs: Long) {
                received += "playing:$isPlaying:$durationMs"
            }

            override fun onTrackEnded(mediaId: String?, durationMs: Long) {
                received += "ended:$mediaId:$durationMs"
            }
        }

        // Ensure clean state by attaching/detaching first
        PlaybackTelemetryBridge.attach(sink)
        PlaybackTelemetryBridge.detach(sink)
        received.clear()

        PlaybackTelemetryBridge.emitTrackChanged("vid-1", 180_000L)
        PlaybackTelemetryBridge.emitIsPlayingChanged(true, 180_000L)
        PlaybackTelemetryBridge.emitTrackEnded("vid-1", 180_000L)
        assertTrue(received.isEmpty())

        PlaybackTelemetryBridge.attach(sink)
        try {
            assertEquals(
                listOf("track:vid-1:180000", "playing:true:180000", "ended:vid-1:180000"),
                received,
            )
        } finally {
            PlaybackTelemetryBridge.detach(sink)
        }
    }
}
