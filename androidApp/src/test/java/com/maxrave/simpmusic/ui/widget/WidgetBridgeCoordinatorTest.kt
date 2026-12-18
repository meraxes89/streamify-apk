package com.maxrave.simpmusic.ui.widget

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure-JVM acceptance suite for S06 Part 1 Phase 4 (T9, P1-5) verifying single-collector
 * enforcement, position-tick suppression, Insights track-only filtering, and per-widget
 * fault isolation across all three Glance widgets.
 */
class WidgetBridgeCoordinatorTest {
    private val trackA =
        WidgetPlaybackKey(
            mediaId = "vid-1",
            title = "Track A",
            artist = "Artist A",
            artworkUri = "https://example.com/a.jpg",
            isPlaying = false,
        )

    private val trackB =
        WidgetPlaybackKey(
            mediaId = "vid-2",
            title = "Track B",
            artist = "Artist B",
            artworkUri = "https://example.com/b.jpg",
            isPlaying = true,
        )

    @Test
    fun t9_repeatedRefreshesAcrossRestartsKeepStrictlyOneCollector() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val activeCollectors = AtomicInteger(0)
            val source = MutableStateFlow(trackA)
            val bridge =
                WidgetBridgeCoordinator(
                    scope = scope,
                    playbackKeys =
                        source
                            .onStart { activeCollectors.incrementAndGet() }
                            .onCompletion { activeCollectors.decrementAndGet() },
                    onTurntableUpdate = {},
                    onPlaylistsUpdate = {},
                    onInsightsUpdate = {},
                    ioDispatcher = Dispatchers.Unconfined,
                    throttleMs = 0L,
                )

            assertTrue(bridge.ensureStarted())
            repeat(3) {
                repeat(20) {
                    assertFalse(bridge.ensureStarted())
                }
            }
            assertEquals(1, activeCollectors.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun t9_positionTicksAreSuppressedByPositionFreeRenderKey() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var turntableCount = 0
            var playlistsCount = 0
            var insightsCount = 0
            // Pair with a monotonic tick counter so upstream truly emits 50 times with identical keys.
            val positionTicks = MutableStateFlow(0 to trackA)
            val bridge =
                WidgetBridgeCoordinator(
                    scope = scope,
                    playbackKeys = positionTicks.map { it.second },
                    onTurntableUpdate = { turntableCount++ },
                    onPlaylistsUpdate = { playlistsCount++ },
                    onInsightsUpdate = { insightsCount++ },
                    ioDispatcher = Dispatchers.Unconfined,
                    throttleMs = 0L,
                )

            bridge.ensureStarted()
            repeat(50) { tick ->
                positionTicks.value = (tick + 1) to trackA
            }

            assertEquals(1, turntableCount)
            assertEquals(1, playlistsCount)
            assertEquals(1, insightsCount)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun t9_playPauseTogglesDoNotWakeInsightsWidget() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var turntableCount = 0
            var playlistsCount = 0
            var insightsCount = 0
            val source = MutableStateFlow(trackA)
            val bridge =
                WidgetBridgeCoordinator(
                    scope = scope,
                    playbackKeys = source,
                    onTurntableUpdate = { turntableCount++ },
                    onPlaylistsUpdate = { playlistsCount++ },
                    onInsightsUpdate = { insightsCount++ },
                    ioDispatcher = Dispatchers.Unconfined,
                    throttleMs = 0L,
                )

            bridge.ensureStarted()
            var playing = false
            repeat(5) {
                playing = !playing
                source.value = trackA.copy(isPlaying = playing)
            }

            assertEquals(6, turntableCount)
            assertEquals(6, playlistsCount)
            assertEquals(1, insightsCount)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun t9_turntableFaultDoesNotKillBridgeOrBlockOtherWidgets() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var turntableCalls = 0
            var playlistsCalls = 0
            var insightsCalls = 0
            val source = MutableStateFlow(trackA)
            val bridge =
                WidgetBridgeCoordinator(
                    scope = scope,
                    playbackKeys = source,
                    onTurntableUpdate = {
                        turntableCalls++
                        if (turntableCalls == 1) throw RuntimeException("DeadObjectException")
                    },
                    onPlaylistsUpdate = { playlistsCalls++ },
                    onInsightsUpdate = { insightsCalls++ },
                    ioDispatcher = Dispatchers.Unconfined,
                    throttleMs = 0L,
                )

            bridge.ensureStarted()
            source.value = trackB

            assertEquals(2, turntableCalls)
            assertEquals(2, playlistsCalls)
            assertEquals(2, insightsCalls)
        } finally {
            scope.cancel()
        }
    }
}
