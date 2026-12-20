package com.maxrave.media3.video

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class DriftControllerTest {
    @Test
    fun hysteresisDeadbandAndSoftLockRateNudge() {
        val controller = DriftController()

        // Inside entry deadband (<= 80 ms) stays locked.
        val locked =
            controller.evaluate(
                videoPositionMs = 10_070L,
                targetPositionMs = 10_000L,
                baseSpeed = 1.0f,
                nowElapsedMs = 1_000L,
            )
        assertEquals(DriftAction.Locked(1.0f), locked)

        // Past entry deadband (> 80 ms) enters soft-lock and slows down when ahead.
        val slowDown =
            controller.evaluate(
                videoPositionMs = 10_120L,
                targetPositionMs = 10_000L,
                baseSpeed = 1.0f,
                nowElapsedMs = 1_300L,
            )
        assertEquals(DriftAction.RateNudge(0.95f), slowDown)

        // At 60 ms drift (between 40 ms exit and 80 ms entry), hysteresis keeps soft-lock active.
        val stillNudging =
            controller.evaluate(
                videoPositionMs = 10_060L,
                targetPositionMs = 10_000L,
                baseSpeed = 1.0f,
                nowElapsedMs = 1_600L,
            )
        assertEquals(DriftAction.RateNudge(0.95f), stillNudging)

        // Once drift drops <= 40 ms, exits cleanly back to locked.
        val reLocked =
            controller.evaluate(
                videoPositionMs = 10_035L,
                targetPositionMs = 10_000L,
                baseSpeed = 1.0f,
                nowElapsedMs = 1_900L,
            )
        assertEquals(DriftAction.Locked(1.0f), reLocked)

        // Behind (> 80 ms negative drift) nudges faster.
        val speedUp =
            controller.evaluate(
                videoPositionMs = 9_850L,
                targetPositionMs = 10_000L,
                baseSpeed = 1.0f,
                nowElapsedMs = 2_200L,
            )
        assertEquals(DriftAction.RateNudge(1.05f), speedUp)
    }

    @Test
    fun hardSnapAppliesLeadClampsDurationAndRespectsCooldown() {
        val controller = DriftController()

        val firstSnap =
            assertIs<DriftAction.HardSnap>(
                controller.evaluate(
                    videoPositionMs = 5_000L,
                    targetPositionMs = 10_000L,
                    baseSpeed = 1.25f,
                    nowElapsedMs = 1_000L,
                    videoDurationMs = 10_020L,
                ),
            )
        assertEquals(10_019L, firstSnap.targetPositionMs)
        assertEquals(1.25f, firstSnap.resetSpeed)

        // Inside 1_500 ms cooldown, falls back to rate nudge instead of GOP seek-thrashing.
        val throttled =
            controller.evaluate(
                videoPositionMs = 5_000L,
                targetPositionMs = 10_000L,
                baseSpeed = 1.0f,
                nowElapsedMs = 2_000L,
            )
        assertIs<DriftAction.RateNudge>(throttled)

        // After cooldown elapses, hard snap is permitted again.
        val secondSnap =
            assertIs<DriftAction.HardSnap>(
                controller.evaluate(
                    videoPositionMs = 5_000L,
                    targetPositionMs = 10_000L,
                    baseSpeed = 1.0f,
                    nowElapsedMs = 2_500L,
                ),
            )
        assertEquals(10_050L, secondSnap.targetPositionMs)
    }
}