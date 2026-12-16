package com.streamify.playback.session.tracking

import com.streamify.playback.contract.ContentKey
import com.streamify.playback.contract.EpochId
import com.streamify.playback.contract.PlaybackDomainEvent
import com.streamify.playback.contract.StreamProvider
import com.streamify.playback.contract.TrackChangeReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

/** Records every side effect so assertions can prove which ones fired. */
private class RecordingEffects : SessionSideEffects {
    val scrobbles = mutableListOf<String>()
    val ended = mutableListOf<Triple<String, Long, Long>>()
    val persists = mutableListOf<Pair<String, Long>>()
    val rpc = mutableListOf<String>()
    val sleepTicks = mutableListOf<Long>()
    var sleepExpired = false

    override fun onScrobbleStart(mediaId: String) {
        scrobbles += mediaId
    }

    override fun onPlaythroughEnded(mediaId: String, lastPositionMs: Long, lastDurationMs: Long) {
        ended += Triple(mediaId, lastPositionMs, lastDurationMs)
    }

    override fun onProgressPersist(mediaId: String, positionMs: Long) {
        persists += mediaId to positionMs
    }

    override fun onDiscordRpcUpdate(mediaId: String) {
        rpc += mediaId
    }

    override fun onSleepTick(remainingMs: Long) {
        sleepTicks += remainingMs
        if (remainingMs == 0L) sleepExpired = true
    }
}

/**
 * With [UnconfinedTestDispatcher] each `emit` is processed by the tracker's collector before
 * `emit` returns, so assertions after an emission see the side effects already recorded.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackSessionTrackerTest {
    private fun changed(
        mediaId: String,
        epoch: EpochId,
        reason: TrackChangeReason = TrackChangeReason.USER_SELECT,
    ) = PlaybackDomainEvent.LogicalTrackChanged(epoch, mediaId, queueIndex = 0, reason = reason)

    private fun progress(
        mediaId: String,
        epoch: EpochId,
        positionMs: Long,
        playing: Boolean = true,
    ) = PlaybackDomainEvent.PlaybackProgress(epoch, mediaId, positionMs, durationMs = 240_000L, isPlaying = playing)

    private fun upgraded(
        mediaId: String,
        epoch: EpochId,
    ) = PlaybackDomainEvent.StreamQualityUpgraded(
        epoch,
        mediaId,
        previousKey = ContentKey(StreamProvider.YOUTUBE, mediaId, "251"),
        newKey = ContentKey(StreamProvider.SAAVN, mediaId, "320000"),
        verifiedBitrateBps = 320_000,
    )

    @Test
    fun logicalTrackChangedFiresScrobbleAndRpc() = runTest(UnconfinedTestDispatcher()) {
        val fx = RecordingEffects()
        val tracker = PlaybackSessionTracker(fx)
        val events = MutableSharedFlow<PlaybackDomainEvent>()
        tracker.attach(this, events)
        events.emit(changed("t1", EpochId(0L)))
        tracker.detach()
        assertEquals(listOf("t1"), fx.scrobbles)
        assertEquals(listOf("t1"), fx.rpc)
        assertTrue(fx.ended.isEmpty()) // nothing was playing before the first track
    }

    @Test
    fun trackChangeClosesThePreviousPlaythrough() = runTest(UnconfinedTestDispatcher()) {
        var now = 0L
        val fx = RecordingEffects()
        val tracker = PlaybackSessionTracker(fx)
        val events = MutableSharedFlow<PlaybackDomainEvent>()
        tracker.attach(this, events)
        events.emit(changed("t1", EpochId(0L)))
        now = 5_000_000_000L
        events.emit(progress("t1", EpochId(0L), positionMs = 120_000L)) // persist boundary
        events.emit(changed("t2", EpochId(1L)))
        tracker.detach()
        // The ended playthrough carries the last sampled position/duration, not zeros.
        assertEquals(listOf(Triple("t1", 120_000L, 240_000L)), fx.ended)
        assertEquals(listOf("t1", "t2"), fx.scrobbles)
    }

    @Test
    fun streamQualityUpgradedNeverResetsScrobbleHistoryOrRpc() = runTest(UnconfinedTestDispatcher()) {
        var now = 0L
        val fx = RecordingEffects()
        val tracker = PlaybackSessionTracker(fx)
        val events = MutableSharedFlow<PlaybackDomainEvent>()
        tracker.attach(this, events)
        events.emit(changed("t1", EpochId(0L)))
        now = 5_000_000_000L
        events.emit(progress("t1", EpochId(0L), positionMs = 120_000L))
        // The hot-swap promotion lands mid-play, interleaved with real progress traffic.
        events.emit(upgraded("t1", EpochId(0L)))
        now = 10_000_000_000L
        events.emit(progress("t1", EpochId(0L), positionMs = 200_000L))
        events.emit(changed("t2", EpochId(1L)))
        tracker.detach()
        // Exactly what the logical events say — the upgrade contributed nothing anywhere.
        assertEquals(listOf("t1", "t2"), fx.scrobbles)
        assertEquals(listOf("t1", "t2"), fx.rpc)
        assertEquals(listOf(Triple("t1", 200_000L, 240_000L)), fx.ended)
        assertEquals(2, fx.persists.size)
    }

    @Test
    fun progressEventsPersistPerEmitterCadence() = runTest(UnconfinedTestDispatcher()) {
        val fx = RecordingEffects()
        val tracker = PlaybackSessionTracker(fx)
        val events = MutableSharedFlow<PlaybackDomainEvent>()
        tracker.attach(this, events)
        events.emit(changed("t1", EpochId(0L)))
        // Single cadence owner: the emitter (handler ticker) already paces these
        // events on the 5 s monotonic deadline, so the tracker persists per event.
        listOf(5_000L, 10_000L, 15_000L).forEach { position ->
            events.emit(progress("t1", EpochId(0L), positionMs = position))
        }
        tracker.detach()
        assertEquals(3, fx.persists.size)
        assertEquals("t1", fx.persists.first().first)
        assertEquals(5_000L, fx.persists.first().second)
    }

    @Test
    fun sleepTimerCountsDownOnCadenceAndExpires() = runTest(UnconfinedTestDispatcher()) {
        val fx = RecordingEffects()
        val tracker = PlaybackSessionTracker(fx)
        val events = MutableSharedFlow<PlaybackDomainEvent>()
        tracker.attach(this, events)
        tracker.armSleepTimer(10_000L)
        repeat(4) { i ->
            events.emit(progress("t1", EpochId(0L), positionMs = (i + 1) * 5_000L))
        }
        tracker.detach()
        // 10s armed − one 5s step per playing progress event; disarms at 0, so
        // later events emit no further ticks (previously [5000, 0, 0, 0] forever).
        assertEquals(listOf(5_000L, 0L), fx.sleepTicks)
        assertTrue(fx.sleepExpired)
    }

    @Test
    fun sleepTimerOnlyCountsWhilePlaying() = runTest(UnconfinedTestDispatcher()) {
        var now = 0L
        val fx = RecordingEffects()
        val tracker = PlaybackSessionTracker(fx)
        val events = MutableSharedFlow<PlaybackDomainEvent>()
        tracker.attach(this, events)
        tracker.armSleepTimer(10_000L)
        repeat(3) { i ->
            now = i * 5_000_000_000L
            events.emit(progress("t1", EpochId(0L), positionMs = 0, playing = false))
        }
        tracker.detach()
        assertTrue(fx.sleepTicks.isEmpty()) // paused → no countdown
    }

    @Test
    fun sleepTimerCanBeCancelled() = runTest(UnconfinedTestDispatcher()) {
        var now = 0L
        val fx = RecordingEffects()
        val tracker = PlaybackSessionTracker(fx)
        val events = MutableSharedFlow<PlaybackDomainEvent>()
        tracker.attach(this, events)
        tracker.armSleepTimer(10_000L)
        tracker.cancelSleepTimer()
        now = 5_000_000_000L
        events.emit(progress("t1", EpochId(0L), positionMs = 5_000L))
        tracker.detach()
        assertTrue(fx.sleepTicks.isEmpty())
    }

    @Test
    fun repeatOneReplayRestartsRpcAndScrobbleAndClosesThePlaythrough() = runTest(UnconfinedTestDispatcher()) {
        val fx = RecordingEffects()
        val tracker = PlaybackSessionTracker(fx)
        val events = MutableSharedFlow<PlaybackDomainEvent>()
        tracker.attach(this, events)
        events.emit(changed("t1", EpochId(0L)))
        events.emit(changed("t1", EpochId(1L), reason = TrackChangeReason.REPEAT))
        tracker.detach()
        assertEquals(listOf("t1", "t1"), fx.scrobbles) // new play session for the same track
        assertEquals(listOf("t1", "t1"), fx.rpc) // RPC timestamps restart with the replay
        assertEquals(1, fx.ended.size) // the first playthrough got its listening event
    }

    @Test
    fun recoveryRevertIsStillASessionBoundaryForRpcAndScrobble() = runTest(UnconfinedTestDispatcher()) {
        val fx = RecordingEffects()
        val tracker = PlaybackSessionTracker(fx)
        val events = MutableSharedFlow<PlaybackDomainEvent>()
        tracker.attach(this, events)
        events.emit(changed("t2", EpochId(1L), reason = TrackChangeReason.RECOVERY_REVERT))
        tracker.detach()
        assertEquals(listOf("t2"), fx.scrobbles)
        assertEquals(listOf("t2"), fx.rpc)
        assertTrue(fx.ended.isEmpty()) // nothing was actively tracked before the revert
    }

    @Test
    fun autoAdvanceAndQueueMutationAreTrackedLikeUserSelect() = runTest(UnconfinedTestDispatcher()) {
        val fx = RecordingEffects()
        val tracker = PlaybackSessionTracker(fx)
        val events = MutableSharedFlow<PlaybackDomainEvent>()
        tracker.attach(this, events)
        events.emit(changed("t1", EpochId(0L), reason = TrackChangeReason.AUTO_ADVANCE))
        events.emit(changed("t2", EpochId(1L), reason = TrackChangeReason.QUEUE_MUTATION))
        tracker.detach()
        assertEquals(listOf("t1", "t2"), fx.scrobbles)
        assertEquals(listOf("t1", "t2"), fx.rpc)
        assertEquals(listOf(Triple("t1", 0L, 0L)), fx.ended) // t1 ended unplayed
    }

    @Test
    fun detachStopsTracking() = runTest(UnconfinedTestDispatcher()) {
        var now = 0L
        val fx = RecordingEffects()
        val tracker = PlaybackSessionTracker(fx)
        val events = MutableSharedFlow<PlaybackDomainEvent>()
        tracker.attach(this, events)
        events.emit(changed("t1", EpochId(0L)))
        tracker.detach()
        now = 10_000_000_000L
        events.emit(progress("t1", EpochId(0L), positionMs = 10_000L))
        events.emit(changed("t2", EpochId(1L)))
        assertEquals(listOf("t1"), fx.scrobbles)
        assertTrue(fx.persists.isEmpty())
    }

    @Test
    fun flushClosesTheFinalPlaythroughExactlyOnce() = runTest(UnconfinedTestDispatcher()) {
        val fx = RecordingEffects()
        val tracker = PlaybackSessionTracker(fx)
        val events = MutableSharedFlow<PlaybackDomainEvent>()
        tracker.attach(this, events)
        events.emit(changed("t1", EpochId(0L)))
        events.emit(progress("t1", EpochId(0L), positionMs = 200_000L))
        tracker.flush()
        tracker.flush() // second flush is a no-op: the playthrough is already closed
        tracker.detach()
        assertEquals(listOf(Triple("t1", 200_000L, 240_000L)), fx.ended)
    }

    @Test
    fun queueMutationOfSameTrackIsNotAPlaythroughBoundary() = runTest(UnconfinedTestDispatcher()) {
        val fx = RecordingEffects()
        val tracker = PlaybackSessionTracker(fx)
        val events = MutableSharedFlow<PlaybackDomainEvent>()
        tracker.attach(this, events)
        events.emit(changed("t1", EpochId(0L)))
        events.emit(progress("t1", EpochId(0L), positionMs = 100_000L))
        // Pure reorder: same current track, QUEUE_MUTATION reason — no ended/start pair.
        events.emit(changed("t1", EpochId(1L), reason = TrackChangeReason.QUEUE_MUTATION))
        tracker.detach()
        assertEquals(listOf("t1"), fx.scrobbles)
        assertEquals(listOf("t1"), fx.rpc)
        assertTrue(fx.ended.isEmpty())
    }

    @Test
    fun staleEpochProgressDoesNotOverwriteActiveTrack() = runTest(UnconfinedTestDispatcher()) {
        val fx = RecordingEffects()
        val tracker = PlaybackSessionTracker(fx)
        val events = MutableSharedFlow<PlaybackDomainEvent>()
        tracker.attach(this, events)
        events.emit(changed("t1", EpochId(0L)))
        events.emit(progress("t1", EpochId(0L), positionMs = 100_000L))
        events.emit(changed("t2", EpochId(1L)))
        // Late progress stamped with the previous epoch must be fenced out.
        events.emit(progress("t1", EpochId(0L), positionMs = 240_000L))
        events.emit(changed("t3", EpochId(2L)))
        tracker.detach()
        assertEquals(
            listOf(Triple("t1", 100_000L, 240_000L), Triple("t2", 0L, 0L)),
            fx.ended,
        )
    }

    @Test
    fun nonPositiveDurationSamplesNeverOverwriteAKnownDuration() = runTest(UnconfinedTestDispatcher()) {
        val fx = RecordingEffects()
        val tracker = PlaybackSessionTracker(fx)
        val events = MutableSharedFlow<PlaybackDomainEvent>()
        tracker.attach(this, events)
        events.emit(changed("t1", EpochId(0L)))
        events.emit(progress("t1", EpochId(0L), positionMs = 60_000L))
        // C.TIME_UNSET (-1) while buffering: must not clobber the known duration.
        events.emit(
            PlaybackDomainEvent.PlaybackProgress(
                epoch = EpochId(0L),
                mediaId = "t1",
                positionMs = 90_000L,
                durationMs = -1L,
                isPlaying = true,
            ),
        )
        events.emit(changed("t2", EpochId(1L)))
        tracker.detach()
        assertEquals(listOf(Triple("t1", 90_000L, 240_000L)), fx.ended)
    }

    @Test
    fun cadenceIsFiveSeconds() {
        assertEquals(5_000L, PlaybackSessionTracker.CADENCE.inWholeMilliseconds)
    }

    @Test
    fun armSleepTimerRejectsNonPositiveDuration() {
        val fx = RecordingEffects()
        val tracker = PlaybackSessionTracker(fx)
        val e = runCatching { tracker.armSleepTimer(0L) }.exceptionOrNull()
        assertTrue(e is IllegalArgumentException, "expected IllegalArgumentException, got $e")
    }
}
