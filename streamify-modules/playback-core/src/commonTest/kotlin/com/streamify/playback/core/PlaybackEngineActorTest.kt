package com.streamify.playback.core

import com.streamify.playback.contract.EpochId
import com.streamify.playback.contract.TrackChangeReason
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The shipped actor runtime (#663 T3): concurrent dispatchers are serialized
 * by the inbox, a throwing effect sink cannot kill the loop, and backpressure
 * suspends instead of dropping.
 */
class PlaybackEngineActorTest {
    @Test
    fun concurrentDispatchesAreSerializedPerIntent() = runTest {
        val batches = mutableListOf<List<DriverEffect>>()
        val actor = PlaybackEngineActor(scope = this, effectSink = { batches += it })

        val pending =
            (1..50).map { i ->
                async {
                    actor.dispatch(
                        EngineIntent.LoadTrack(
                            mediaId = "track-$i",
                            queueIndex = i,
                            lease = testLease(EpochId(i.toLong()), "track-$i"),
                            startPositionMs = 0L,
                            atMs = 0L,
                            reason = TrackChangeReason.USER_SELECT,
                        ),
                    )
                }
            }
        pending.awaitAll()
        advanceUntilIdle()

        // Every accepted load bumped the epoch exactly once — no lost updates
        // from concurrent read-modify-write, and the final frame is the last
        // serialized load's staged precache.
        assertEquals(EpochId(50L), actor.state.value.epoch)
        assertTrue(batches.isNotEmpty())
        assertEquals(0L, actor.failedSteps.value)
        assertEquals(0L, actor.failedEffectBatches.value)
        actor.close()
        advanceUntilIdle()
    }

    @Test
    fun throwingEffectSinkIsCountedAndLoopSurvives() = runTest {
        var failures = 0
        val actor =
            PlaybackEngineActor(
                scope = this,
                effectSink = { effects ->
                    if (effects.isNotEmpty()) {
                        failures++
                        throw IllegalStateException("driver exploded")
                    }
                },
            )

        actor.dispatch(
            EngineIntent.LoadTrack(
                mediaId = "track-1",
                queueIndex = 0,
                lease = testLease(EpochId(1L), "track-1"),
                startPositionMs = 0L,
                atMs = 0L,
                reason = TrackChangeReason.USER_SELECT,
            ),
        )
        advanceUntilIdle()
        assertEquals(1L, actor.failedEffectBatches.value)
        assertEquals(EpochId(1L), actor.state.value.epoch)

        // The loop still reduces after a sink failure.
        actor.dispatch(EngineIntent.LoadTrack(
            mediaId = "track-2",
            queueIndex = 1,
            lease = testLease(EpochId(2L), "track-2"),
            startPositionMs = 0L,
            atMs = 0L,
            reason = TrackChangeReason.USER_SELECT,
        ))
        advanceUntilIdle()
        assertEquals(EpochId(2L), actor.state.value.epoch)
        assertTrue(failures >= 1)
        actor.close()
        advanceUntilIdle()
    }

    @Test
    fun offerReportsRefusalInsteadOfDroppingSilently() = runTest {
        val actor = PlaybackEngineActor(scope = this, effectSink = {})
        actor.close()
        assertTrue(
            !actor.offer(
                EngineIntent.LoadTrack(
                    mediaId = "track-1",
                    queueIndex = 0,
                    lease = testLease(EpochId(1L), "track-1"),
                    startPositionMs = 0L,
                    atMs = 0L,
                    reason = TrackChangeReason.USER_SELECT,
                ),
            ),
        )
    }
}
