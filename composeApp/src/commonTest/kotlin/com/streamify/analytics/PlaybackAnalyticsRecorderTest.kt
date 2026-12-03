package com.streamify.analytics

import com.maxrave.common.PlaybackTelemetryBridge
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackAnalyticsRecorderTest {

    private data class RecordedInsert(
        val videoId: String,
        val durationSecond: Long,
        val listenedSecond: Long,
    )

    private class FakeWalStore : PendingPlaybackWalStore {
        val entries = linkedMapOf<String, PendingPlaybackWalEntry>()
        var clearCount: Int = 0

        override suspend fun upsert(entry: PendingPlaybackWalEntry) {
            entries[entry.sessionKey] = entry
        }

        override suspend fun remove(sessionKey: String) {
            entries.remove(sessionKey)
        }

        override suspend fun readAll(): List<PendingPlaybackWalEntry> = entries.values.toList()

        override suspend fun clear() {
            entries.clear()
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
            scope = backgroundScope,
            monotonicNowMs = { nowMs },
        )

        // Track A: 200s song, played only 5s (simulating seek-then-skip) -> below 30s threshold
        recorder.onTrackChanged("vid_a", 200_000L)
        recorder.onIsPlayingChanged(true, 200_000L)
        nowMs += 5_000L
        recorder.onTrackChanged("vid_b", 200_000L)
        runCurrent()
        assertEquals(0, inserts.size)

        // Track B: played 35s -> qualifies and commits once on transition
        nowMs += 35_000L
        recorder.onTrackChanged("vid_c", 180_000L)
        runCurrent()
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
        assertTrue(wal.entries.isEmpty())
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
            scope = backgroundScope,
            monotonicNowMs = { nowMs },
        )

        // 25s with duration=0 -> skipped
        recorder.onTrackChanged("stream_1", 0L)
        recorder.onIsPlayingChanged(true, 0L)
        nowMs += 25_000L
        recorder.onTrackChanged("stream_2", 0L)
        runCurrent()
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
    fun longPauseCheckpointsWalAndResumeAccumulatesFullDuration() = runTest {
        var nowMs = 1_000L
        val inserts = mutableListOf<RecordedInsert>()
        val wal = FakeWalStore()
        val recorder = PlaybackAnalyticsRecorder(
            isTrackingEnabled = { true },
            lookupSong = { null },
            insertEvent = { videoId, _, _, durationSecond, listenedSecond ->
                inserts += RecordedInsert(videoId, durationSecond, listenedSecond)
            },
            invalidationBus = AnalyticsInvalidationBus(),
            walStore = wal,
            scope = this,
            monotonicNowMs = { nowMs },
            walIntervalMs = 60_000L,
            idleExpiryMs = 30L * 60L * 1000L,
        )

        recorder.onTrackChanged("pause_song", 240_000L)
        recorder.onIsPlayingChanged(true, 240_000L)
        nowMs += 35_000L
        recorder.onIsPlayingChanged(false, 240_000L)

        // Pause for 90s: WAL checkpointed immediately, DB count still 0.
        advanceTimeBy(90_000L)
        assertEquals(0, inserts.size)
        assertEquals(1, wal.entries.size)
        assertEquals(35L, wal.entries.values.first().listenedSecond)

        // Resume for 120s and finish -> commits 1 DB row with 155s.
        recorder.onIsPlayingChanged(true, 240_000L)
        nowMs += 120_000L
        recorder.onTrackEnded("pause_song", 240_000L)
        advanceUntilIdle()
        assertEquals(1, inserts.size)
        assertEquals(155L, inserts[0].listenedSecond)
        assertTrue(wal.entries.isEmpty())
    }

    @Test
    fun endedTrackReplayAndPausedLoad() = runTest {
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
        )

        // Play A to STATE_ENDED -> 1 commit.
        recorder.onTrackChanged("song_a", 120_000L)
        recorder.onIsPlayingChanged(true, 120_000L)
        nowMs += 40_000L
        recorder.onTrackEnded("song_a", 120_000L)
        advanceUntilIdle()
        assertEquals(1, inserts.size)

        // Replay A without onTrackChanged -> play #2 commits cleanly.
        recorder.onIsPlayingChanged(true, 120_000L)
        nowMs += 45_000L
        recorder.onTrackEnded("song_a", 120_000L)
        advanceUntilIdle()
        assertEquals(2, inserts.size)
        assertEquals(45L, inserts[1].listenedSecond)

        // Load B while paused after STATE_ENDED -> 0ms accumulated until onIsPlayingChanged(true).
        recorder.onTrackChanged("song_b", 120_000L)
        nowMs += 60_000L // paused wall time must not count
        recorder.onIsPlayingChanged(true, 120_000L)
        nowMs += 35_000L
        recorder.onTrackEnded("song_b", 120_000L)
        advanceUntilIdle()
        assertEquals(3, inserts.size)
        assertEquals("song_b", inserts[2].videoId)
        assertEquals(35L, inserts[2].listenedSecond)
    }

    @Test
    fun slowCommitWalIsolationAndRetry() = runTest {
        var nowMs = 1_000L
        val inserts = mutableListOf<RecordedInsert>()
        val wal = FakeWalStore()
        var failBOnce = true
        val recorder = PlaybackAnalyticsRecorder(
            isTrackingEnabled = { true },
            lookupSong = { null },
            insertEvent = { videoId, _, _, durationSecond, listenedSecond ->
                if (videoId == "vid_a") {
                    kotlinx.coroutines.delay(500L)
                }
                if (videoId == "vid_b" && failBOnce) {
                    failBOnce = false
                    error("transient sqlite busy")
                }
                inserts += RecordedInsert(videoId, durationSecond, listenedSecond)
            },
            invalidationBus = AnalyticsInvalidationBus(),
            walStore = wal,
            scope = this,
            monotonicNowMs = { nowMs },
            walIntervalMs = 1_000L,
            retryDelaysMs = listOf(100L),
        )

        // Play A for 35s, then switch to B -> A enters slow commit.
        recorder.onTrackChanged("vid_a", 180_000L)
        recorder.onIsPlayingChanged(true, 180_000L)
        nowMs += 35_000L
        recorder.onTrackChanged("vid_b", 180_000L)

        // Play B past 35s and trigger WAL heartbeat while A is still inserting.
        nowMs += 35_000L
        advanceTimeBy(100L)
        recorder.onIsPlayingChanged(false, 180_000L) // checkpoints B to WAL
        advanceTimeBy(450L) // A finishes and removes ONLY A's WAL key
        assertEquals(1, inserts.size)
        assertEquals("vid_a", inserts[0].videoId)
        assertEquals(1, wal.entries.size)
        assertEquals("vid_b", wal.entries.values.first().videoId)

        // End B: first insert fails (stays in WAL), retry succeeds and clears WAL.
        recorder.onTrackEnded("vid_b", 180_000L)
        advanceUntilIdle()
        assertEquals(2, inserts.size)
        assertEquals("vid_b", inserts[1].videoId)
        assertTrue(wal.entries.isEmpty())
    }

    @Test
    fun crashRecoveryFlushesWalOnceAndClearsFile() = runTest {
        val inserts = mutableListOf<RecordedInsert>()
        val wal = FakeWalStore().apply {
            entries["crashed:100"] = PendingPlaybackWalEntry(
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
        assertTrue(wal.entries.isEmpty())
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
