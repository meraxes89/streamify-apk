package com.streamify.analytics

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 8 (#626): the [StreamifyTelemetryMultiplexer] is the single `PlaybackTelemetrySink`
 * registered with `PlaybackTelemetryBridge`, so it must forward synchronous player callbacks
 * into [PlaybackAnalyticsRecorder] faithfully — no drops, no reorder, no state of its own.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StreamifyTelemetryMultiplexerTest {

    private data class RecordedInsert(
        val videoId: String,
        val durationSecond: Long,
        val listenedSecond: Long,
    )

    private class RecorderHarness(
        val inserts: MutableList<RecordedInsert> = mutableListOf(),
        val wal: FakeWalStore = FakeWalStore(),
        val bus: AnalyticsInvalidationBus = AnalyticsInvalidationBus(),
    ) {
        var nowMs = 1_000L

        fun recorder(scope: CoroutineScope): PlaybackAnalyticsRecorder =
            PlaybackAnalyticsRecorder(
                isTrackingEnabled = { true },
                lookupSong = { null },
                insertEvent = { videoId, _, _, durationSecond, listenedSecond ->
                    inserts += RecordedInsert(videoId, durationSecond, listenedSecond)
                },
                invalidationBus = bus,
                walStore = wal,
                scope = scope,
                monotonicNowMs = { nowMs },
            )
    }

    private class FakeWalStore : PendingPlaybackWalStore {
        val entries = linkedMapOf<String, PendingPlaybackWalEntry>()
        override suspend fun upsert(entry: PendingPlaybackWalEntry) {
            entries[entry.sessionKey] = entry
        }
        override suspend fun remove(sessionKey: String) {
            entries.remove(sessionKey)
        }
        override suspend fun readAll(): List<PendingPlaybackWalEntry> = entries.values.toList()
        override suspend fun clear() {
            entries.clear()
        }
    }

    @Test
    fun multiplexerFansOutPlayerCallbacksIntoExactlyOneRecorderCommit() = runTest {
        val harness = RecorderHarness()
        val multiplexer = StreamifyTelemetryMultiplexer(harness.recorder(this))

        multiplexer.onTrackChanged("vid_mux", 200_000L)
        multiplexer.onIsPlayingChanged(true, 200_000L)
        harness.nowMs += 40_000L
        multiplexer.onTrackEnded("vid_mux", 200_000L)
        advanceUntilIdle()

        assertEquals(1, harness.inserts.size, "One full listen must produce exactly one analytics row")
        assertEquals("vid_mux", harness.inserts[0].videoId)
        assertEquals(200L, harness.inserts[0].durationSecond)
        assertEquals(40L, harness.inserts[0].listenedSecond)
        assertTrue(harness.wal.entries.isEmpty(), "Committed plays must leave no WAL residue")
        assertEquals(1L, harness.bus.ticks.value.epoch, "The commit must tick the invalidation bus once")
    }

    @Test
    fun nullMediaIdFinalizesTheActiveSessionLikeAnAppStop() = runTest {
        val harness = RecorderHarness()
        val multiplexer = StreamifyTelemetryMultiplexer(harness.recorder(this))

        multiplexer.onTrackChanged("vid_stop", 180_000L)
        multiplexer.onIsPlayingChanged(true, 180_000L)
        harness.nowMs += 35_000L
        // Player teardown fires onTrackChanged(null): the recorder must finalize, not leak the session.
        multiplexer.onTrackChanged(null, 0L)
        advanceUntilIdle()

        assertEquals(1, harness.inserts.size)
        assertEquals("vid_stop", harness.inserts[0].videoId)
        assertEquals(35L, harness.inserts[0].listenedSecond)
    }

    @Test
    fun quickSkipsForwardedThroughTheMultiplexerNeverReachTheLedger() = runTest {
        val harness = RecorderHarness()
        val multiplexer = StreamifyTelemetryMultiplexer(harness.recorder(this))

        // 5s then skip (below the 30s qualification threshold), then another 5s skip.
        multiplexer.onTrackChanged("vid_skip_a", 200_000L)
        multiplexer.onIsPlayingChanged(true, 200_000L)
        harness.nowMs += 5_000L
        multiplexer.onTrackChanged("vid_skip_b", 200_000L)
        harness.nowMs += 5_000L
        multiplexer.onTrackEnded("vid_skip_b", 200_000L)
        advanceUntilIdle()

        assertTrue(harness.inserts.isEmpty(), "Sub-threshold listens forwarded via the multiplexer must not commit")
    }
}
