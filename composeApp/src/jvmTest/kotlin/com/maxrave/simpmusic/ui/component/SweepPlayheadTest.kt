package com.maxrave.simpmusic.ui.component

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SweepPlayheadTest {
    @Test
    fun irregularTicksAdvanceMonotonicallyWithoutBackwardJumps() {
        var position = 1_000.0
        var reported = 1_000L
        var reportedAtMs = 0.0
        val frameMs = 16.67

        // Simulate irregular player reports arriving at 50 ms, 150 ms, and 300 ms.
        val reportScheduleMs = listOf(50.0 to 1_050L, 150.0 to 1_150L, 300.0 to 1_300L)
        var nextReportIdx = 0

        var t = 0.0
        while (t <= 350.0) {
            if (nextReportIdx < reportScheduleMs.size && t >= reportScheduleMs[nextReportIdx].first) {
                reportedAtMs = reportScheduleMs[nextReportIdx].first
                reported = reportScheduleMs[nextReportIdx].second
                nextReportIdx++
            }
            val next =
                advanceSweepPlayhead(
                    position = position,
                    reported = reported,
                    elapsedSinceReportMs = t - reportedAtMs,
                    stepMs = frameMs,
                )
            assertTrue(next >= position, "Playhead moved backwards from $position to $next at t=$t")
            assertTrue(
                next <= reported + SWEEP_MAX_EXTRAPOLATION_MS + 1e-6,
                "Playhead $next exceeded max extrapolation above $reported",
            )
            position = next
            t += frameMs
        }
    }

    @Test
    fun largeSeekSnapsImmediately() {
        val snappedForward =
            advanceSweepPlayhead(
                position = 1_000.0,
                reported = 12_000L,
                elapsedSinceReportMs = 0.0,
                stepMs = 16.67,
            )
        assertEquals(12_000.0, snappedForward)

        val snappedBackward =
            advanceSweepPlayhead(
                position = 12_000.0,
                reported = 2_000L,
                elapsedSinceReportMs = 0.0,
                stepMs = 16.67,
            )
        assertEquals(2_000.0, snappedBackward)
    }

    @Test
    fun stalledReportCapsExtrapolation() {
        val next =
            advanceSweepPlayhead(
                position = 5_000.0,
                reported = 5_000L,
                elapsedSinceReportMs = 450.0,
                stepMs = 16.67,
            )
        assertTrue(next <= 5_000.0 + SWEEP_MAX_EXTRAPOLATION_MS)
        assertTrue(next > 5_000.0)
    }
}
