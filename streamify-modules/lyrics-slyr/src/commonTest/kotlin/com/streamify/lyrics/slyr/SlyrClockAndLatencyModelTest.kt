package com.streamify.lyrics.slyr

import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Presentation-time clock contracts (#625, S14), all under virtual time:
 * `HeardTime = PlayerPresentationPosition − L_output − UserOffset`, the
 * monotonic non-decreasing guarantee during active playback, explicit seek
 * snaps, pause behaviour, and user-offset application.
 *
 * The interpolation loops are launched in [kotlinx.coroutines.test.TestScope.backgroundScope]
 * so they advance on the test scheduler (no wall-clock waits) and are cancelled
 * automatically when the test completes — the same determinism contract the
 * #615 harness pins.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SlyrClockTest {
    @Test
    fun heardTimeSubtractsLatencyAndUserOffset() =
        runTest {
            val latency = LatencyModel(backgroundScope)
            latency.updateLatency(
                halBufferMs = 40L,
                linkMs = 60L,
                confidence = LatencyConfidence.MEASURED,
                routeName = "Bluetooth",
            )
            // Ensure the slewed delay reflects the new target immediately.
            latency.snapToTarget()
            val clock = SlyrClock(latency, backgroundScope)

            // Paused anchor: the raw formula applies verbatim.
            clock.updatePosition(positionMs = 10_000L, playing = false)
            assertEquals(9_900L, clock.heardTimeMs.value)

            clock.setUserOffsetMs(offsetMs = 150L)
            assertEquals(9_750L, clock.heardTimeMs.value)
        }

    @Test
    fun seekSnapsImmediatelyWhileGlitchesNeverMoveTimeBackwards() =
        runTest {
            val latency = LatencyModel(backgroundScope)
            latency.updateLatency(halBufferMs = 0L, linkMs = 0L, confidence = LatencyConfidence.DEFAULT, routeName = "Speaker")
            latency.snapToTarget()
            val clock = SlyrClock(latency, backgroundScope)

            clock.updatePosition(10_000L, playing = true)
            assertEquals(10_000L, clock.heardTimeMs.value)

            // A backward non-seek position update during playback is held back:
            // monotonic progression must survive HAL position glitches.
            clock.updatePosition(9_200L, playing = true, isSeek = false)
            assertEquals(10_000L, clock.heardTimeMs.value, "non-seek backward jump moved the clock backwards")

            // A real seek snaps hard to the new position — forwards…
            clock.updatePosition(20_000L, playing = true, isSeek = true)
            assertEquals(20_000L, clock.heardTimeMs.value)
            // …and backwards too.
            clock.updatePosition(5_000L, playing = true, isSeek = true)
            assertEquals(5_000L, clock.heardTimeMs.value)
        }

    @Test
    fun pausedClockFollowsPositionExactlyAndInterpolatesWhenPlaying() =
        runTest {
            val latency = LatencyModel(backgroundScope)
            val clock = SlyrClock(latency, backgroundScope)

            // Paused: values are applied verbatim, even lower ones.
            clock.updatePosition(3_000L, playing = false)
            assertEquals(3_000L, clock.heardTimeMs.value)
            clock.updatePosition(2_000L, playing = false)
            assertEquals(2_000L, clock.heardTimeMs.value)

            // Playing: the ~60 Hz interpolation loop advances heard time from the
            // monotonic anchor without any further position pushes. The anchor
            // marks real monotonic time, so only monotonicity is pinned here.
            clock.updatePosition(2_000L, playing = true)
            advanceTimeBy(200L)
            val heardAfterTick = clock.heardTimeMs.value
            assertTrue(heardAfterTick >= 2_000L, "interpolation must not go backwards")
            advanceTimeBy(200L)
            assertTrue(clock.heardTimeMs.value >= heardAfterTick, "interpolation must be monotonic across ticks")

            // Pausing freezes the value in place: the paused recompute applies the
            // pushed position verbatim, then the parked loop never touches it.
            clock.updatePosition(2_000L, playing = false)
            assertEquals(2_000L, clock.heardTimeMs.value)
            advanceTimeBy(200L)
            assertEquals(2_000L, clock.heardTimeMs.value)
        }
}

/**
 * Latency decomposition + slew contracts (#625, S14): `L_output = L_hal + L_link`
 * clamped at zero, ~250 ms smooth slewing toward a new target (no abrupt visual
 * jumps on route change), and hard snaps for track change/seek.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LatencyModelTest {
    @Test
    fun updateLatencyStoresSnapshotAndSlewsTowardTarget() =
        runTest {
            val model = LatencyModel(backgroundScope)
            assertEquals(0L, model.slewedDelayMs.value)

            model.updateLatency(
                halBufferMs = 180L,
                linkMs = 40L,
                confidence = LatencyConfidence.CODEC_PROFILE,
                routeName = "Bluetooth A2DP",
            )
            val snapshot = model.snapshot.value
            assertEquals(180L, snapshot.halBufferMs)
            assertEquals(40L, snapshot.linkMs)
            assertEquals(220L, snapshot.totalDelayMs)
            assertEquals(LatencyConfidence.CODEC_PROFILE, snapshot.confidence)
            assertEquals("Bluetooth A2DP", snapshot.routeName)

            // Mid-slew the delay is between the old and new targets…
            advanceTimeBy(32L)
            val mid = model.slewedDelayMs.value
            assertTrue(mid > 0L, "slew must start immediately")
            assertTrue(mid < 220L, "slew must not reach the target on the first tick")

            // …and it converges without overshooting.
            advanceTimeBy(1_000L)
            assertEquals(220L, model.slewedDelayMs.value)
        }

    @Test
    fun negativeDelaysClampToZeroAndSnapReachesTargetInstantly() =
        runTest {
            val model = LatencyModel(backgroundScope)
            model.updateLatency(halBufferMs = -30L, linkMs = -20L, confidence = LatencyConfidence.DEFAULT, routeName = "Wired")
            assertEquals(0L, model.snapshot.value.totalDelayMs)

            model.updateLatency(halBufferMs = 140L, linkMs = 0L, confidence = LatencyConfidence.CALIBRATED, routeName = "AUX")
            model.snapToTarget()
            assertEquals(140L, model.slewedDelayMs.value)
        }

    @Test
    fun profileConstantsMatchDocumentedCodecLatencies() {
        assertEquals(40L, LatencyModel.PROFILE_LE_AUDIO_MS)
        assertEquals(180L, LatencyModel.PROFILE_A2DP_SBC_MS)
        assertEquals(140L, LatencyModel.PROFILE_A2DP_AAC_MS)
        assertEquals(90L, LatencyModel.PROFILE_A2DP_APTX_MS)
        assertEquals(130L, LatencyModel.PROFILE_A2DP_LDAC_MS)
        assertEquals(80L, LatencyModel.PROFILE_SCO_MS)
        assertEquals(0L, LatencyModel.PROFILE_WIRED_SPEAKER_MS)
    }
}
