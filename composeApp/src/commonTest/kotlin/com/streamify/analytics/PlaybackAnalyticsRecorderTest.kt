package com.streamify.analytics

import com.maxrave.common.PlaybackTelemetryBridge
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackAnalyticsRecorderTest {

    private data class RecordedInsert(
        val videoId: String,
        val durationSecond: Long,
        val listenedSecond: Long,
    )

    private class FakeWalStore : PendingPlaybackWalStore {
        var entry: PendingPlaybackWalEntry? = null
        var clearCount: Int = 0

        override suspend fun read(): PendingPlaybackWalEntry? = entry

        override suspend fun write(entry: PendingPlaybackWalEntry) {
            this.entry = entry
        }

        override suspend fun clear() {
            entry = null
            clearCount++
        }
    }

    @AfterTest
    fun tearDownBridge() {
        // Ensure bridge stays clean across tests.
        val dummy = object : com.maxrave.common.PlaybackTelemetrySink {
            override fun onTrackChanged(mediaId: String?, durationMs: Long) {}
            override fun onIsPlayingChanged(isPlaying: Boolean, durationMs: Long) {}
            override fun onTrackEnded(mediaId: String?, durationMs: Long) {}
        }
        PlaybackTelemetryBridge.attach(dummy)
        PlaybackTelemetryBridge.detach(dummy)
    }

    @Test
    fun quickSkipIsIgnoredEvenIfDurationIsLong_andFullPlayCommitsOnce() = runTest {
        var nowMs = 1_000L
        val inserts = mutableListOf<RecordedInsert>()
        val wal = FakeWalStore()
        val bus = AnalyticsInvalidationBus()

        val recorder = PlaybackAnalyticsRecorder(
            isTrackingEnabled = { true },
            lookupSong = { null },
            insertEvent = { videoId, _, _, durationSecond, listenedSecond ->
                inserts += RecordedInsert(videoId, durationSecond, listenedSecond)
            },
            invalidationBus = bus,
            walStore = wal,
            scope = this,
            monotonicNowMs = { nowMs },
        )

        // Track A: 200s song, played only 5s (simulating seek-then-skip) -> below 30s threshold
        recorder.onTrackChanged("vid_a", 200_000L)
        recorder.onIsPlayingChanged(true, 200_000L)
        nowMs += 5_000L
        recorder.onTrackChanged("vid_b", 200_000L)
        advanceUntilIdle()
        assertEquals(0, inserts.size)

        // Track B: played 35s -> qualifies and commits once on transition
        nowMs += 35_000L
        recorder.onTrackChanged("vid_c", 180_000L)
        advanceUntilIdle()
        assertEquals(1, inserts.size)
        assertEquals("vid_b", inserts[0].videoId)
        assertEquals(35L, inserts[0].listenedSecond)
        assertEquals(1L, bus.ticks.value.epoch)
    }

    @Test
    fun lastTrackInQueueEndedViaStateEndedCommitsExactlyOnce() = runTest {
        var nowMs = 10_000L
        val inserts = mutableListOf<RecordedInsert>()
        val wal = FakeWalStore()
        val bus = AnalyticsInvalidationBus()

        val recorder = PlaybackAnalyticsRecorder(
            isTrackingEnabled = { true },
            lookupSong = { null },
            insertEvent = { videoId, _, _, durationSecond, listenedSecond ->
                inserts += RecordedInsert(videoId, durationSecond, listenedSecond)
            },
            invalidationBus = bus,
            walStore = wal,
            scope = this,
            monotonicNowMs = { nowMs },
        )

        recorder.onTrackChanged("last_song", 120_000L)
        recorder.onIsPlayingChanged(true, 120_000L)
        nowMs += 42_000L
        recorder.onTrackEnded("last_song", 120_000L)
        // Subsequent transition or shutdown flush must not double-commit.
        recorder.flushPendingOnShutdown()
        recorder.onTrackChanged(null, 0L)
        advanceUntilIdle()

        assertEquals(1, inserts.size)
        assertEquals("last_song", inserts[0].videoId)
        assertEquals(42L, inserts[0].listenedSecond)
        assertNull(wal.entry)
    }

    @Test
    fun unknownDurationFallsBackToThirtySecondsThreshold() = runTest {
        var nowMs = 5_000L
        val inserts = mutableListOf<RecordedInsert>()
        val recorder = PlaybackAnalyticsRecorder(
            isTrackingEnabled = { true },
            lookupSong = { null },
            insertEvent = { videoId, _, _, durationSecond, listenedSecond ->
                inserts += RecordedInsert(videoId, durationSecond, listenedSecond)
            },
            invalidationBus = AnalyticsInvalidationBus(),
            walStore = FakeWalStore(),
            scope = this,
            monotonicNowMs = { nowMs },
        )

        // 25s with duration=0 -> skipped
        recorder.onTrackChanged("stream_1", 0L)
        recorder.onIsPlayingChanged(true, 0L)
        nowMs += 25_000L
        recorder.onTrackChanged("stream_2", 0L)
        advanceUntilIdle()
        assertEquals(0, inserts.size)

        // 31s with duration=0 -> recorded
        nowMs += 31_000L
        recorder.onTrackEnded("stream_2", 0L)
        advanceUntilIdle()
        assertEquals(1, inserts.size)
        assertEquals("stream_2", inserts[0].videoId)
        assertEquals(31L, inserts[0].listenedSecond)
    }

    @Test
    fun idlePauseCommitsAfterDelay_andResumeCancelsIdleCommit() = runTest {
        var nowMs = 1_000L
        val inserts = mutableListOf<RecordedInsert>()
        val recorder = PlaybackAnalyticsRecorder(
            isTrackingEnabled = { true },
            lookupSong = { null },
            insertEvent = { videoId, _, _, durationSecond, listenedSecond ->
                inserts += RecordedInsert(videoId, durationSecond, listenedSecond)
            },
            invalidationBus = AnalyticsInvalidationBus(),
            walStore = FakeWalStore(),
            scope = this,
            monotonicNowMs = { nowMs },
            walIntervalMs = 60_000L,
            idlePauseCommitDelayMs = 15_000L,
        )

        recorder.onTrackChanged("pause_song", 180_000L)
        recorder.onIsPlayingChanged(true, 180_000L)
        nowMs += 35_000L
        recorder.onIsPlayingChanged(false, 180_000L)

        // Resume before 15s -> idle commit cancelled
        advanceTimeBy(10_000L)
        recorder.onIsPlayingChanged(true, 180_000L)
        advanceTimeBy(10_000L)
        assertEquals(0, inserts.size)

        // Pause again and wait past 15s -> commits once
        nowMs += 5_000L
        recorder.onIsPlayingChanged(false, 180_000L)
        advanceTimeBy(16_000L)
        assertEquals(1, inserts.size)
        assertEquals(40L, inserts[0].listenedSecond)
    }

    @Test
    fun crashRecoveryFlushesWalOnceAndClearsFile() = runTest {
        val inserts = mutableListOf<RecordedInsert>()
        val wal = FakeWalStore().apply {
            entry = PendingPlaybackWalEntry(
                sessionKey = "crashed:100",
                videoId = "crashed_vid",
                durationSecond = 210L,
                listenedSecond = 95L,
            )
        }
        val bus = AnalyticsInvalidationBus()
        val recorder = PlaybackAnalyticsRecorder(
            isTrackingEnabled = { true },
            lookupSong = { null },
            insertEvent = { videoId, _, _, durationSecond, listenedSecond ->
                inserts += RecordedInsert(videoId, durationSecond, listenedSecond)
            },
            invalidationBus = bus,
            walStore = wal,
            scope = this,
        )

        recorder.recoverPendingWal()
        recorder.recoverPendingWal()

        assertEquals(1, inserts.size)
        assertEquals("crashed_vid", inserts[0].videoId)
        assertEquals(95L, inserts[0].listenedSecond)
        assertNull(wal.entry)
        assertEquals(1L, bus.ticks.value.epoch)
    }

    @Test
    fun telemetryBridgeExternalActiveReflectsAttachment() {
        assertFalse(PlaybackTelemetryBridge.externalAnalyticsActive)
        val sink = object : com.maxrave.common.PlaybackTelemetrySink {
            override fun onTrackChanged(mediaId: String?, durationMs: Long) {}
            override fun onIsPlayingChanged(isPlaying: Boolean, durationMs: Long) {}
            override fun onTrackEnded(mediaId: String?, durationMs: Long) {}
        }
        PlaybackTelemetryBridge.attach(sink)
        assertTrue(PlaybackTelemetryBridge.externalAnalyticsActive)
        PlaybackTelemetryBridge.detach(sink)
        assertFalse(PlaybackTelemetryBridge.externalAnalyticsActive)
    }
}
