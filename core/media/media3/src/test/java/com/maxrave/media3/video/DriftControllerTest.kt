package com.maxrave.media3.video

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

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
        assertEquals(DriftAction.RateNudge(0.96f), slowDown)

        // At 60 ms drift (between 40 ms exit and 80 ms entry), hysteresis keeps soft-lock active.
        val stillNudging =
            controller.evaluate(
                videoPositionMs = 10_060L,
                targetPositionMs = 10_000L,
                baseSpeed = 1.0f,
                nowElapsedMs = 1_600L,
            )
        assertEquals(DriftAction.RateNudge(0.96f), stillNudging)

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
        assertEquals(DriftAction.RateNudge(1.04f), speedUp)
    }

    @Test
    fun hardSnapAppliesAdaptiveLeadClampsDurationAndRespectsCooldown() {
        val controller = DriftController()
        assertEquals(250L, controller.seekLeadMs)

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

        // Inside 1_200 ms cooldown, falls back to rate nudge instead of GOP seek-thrashing.
        val throttled =
            controller.evaluate(
                videoPositionMs = 5_000L,
                targetPositionMs = 10_000L,
                baseSpeed = 1.0f,
                nowElapsedMs = 2_000L,
            )
        assertIs<DriftAction.RateNudge>(throttled)

        // After cooldown elapses, hard snap is permitted again using initial 250 ms lead.
        val secondSnap =
            assertIs<DriftAction.HardSnap>(
                controller.evaluate(
                    videoPositionMs = 5_000L,
                    targetPositionMs = 10_000L,
                    baseSpeed = 1.0f,
                    nowElapsedMs = 2_200L,
                ),
            )
        assertEquals(10_250L, secondSnap.targetPositionMs)
    }

    @Test
    fun ewmaSeekLeadConvergesAndTriggersForwardBiasedFallbackAbove600Ms() {
        val controller = DriftController()
        assertEquals(250L, controller.seekLeadMs)
        assertFalse(controller.preferForwardBiasedSeek)

        repeat(20) {
            controller.recordSeekLanded(320L)
        }
        assertTrue(controller.seekLeadMs in 315L..320L)
        assertFalse(controller.preferForwardBiasedSeek)

        // Slow exact decode (> 600 ms) switches caller to forward-biased SeekParameters.
        controller.recordSeekLanded(750L)
        assertTrue(controller.preferForwardBiasedSeek)

        // Fast latency clears fallback flag; reset restores initial 250 ms lead.
        controller.recordSeekLanded(180L)
        assertFalse(controller.preferForwardBiasedSeek)

        controller.reset()
        assertEquals(250L, controller.seekLeadMs)
        assertFalse(controller.preferForwardBiasedSeek)
    }

    @Test
    fun ewmaSeekLeadClampsToBounds() {
        val controller = DriftController()
        repeat(20) { controller.recordSeekLanded(5_000L) }
        assertEquals(DriftController.MAX_SEEK_LEAD_MS, controller.seekLeadMs)

        repeat(40) { controller.recordSeekLanded(0L) }
        assertEquals(DriftController.MIN_SEEK_LEAD_MS, controller.seekLeadMs)
    }
}