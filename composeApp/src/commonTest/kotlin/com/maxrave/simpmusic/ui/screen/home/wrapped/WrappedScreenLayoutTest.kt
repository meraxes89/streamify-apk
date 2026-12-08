package com.maxrave.simpmusic.ui.screen.home.wrapped

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WrappedScreenLayoutTest {
    @Test
    fun computeWrappedStageHeightDpClampsToMinAndMaxBounds() {
        // Short landscape screen clamps to 220dp floor
        assertEquals(220f, computeWrappedStageHeightDp(maxHeightDp = 400f, topInsetDp = 24f, bottomInsetDp = 24f))
        // Typical phone screen scales proportionally
        assertEquals(392f, computeWrappedStageHeightDp(maxHeightDp = 800f, topInsetDp = 24f, bottomInsetDp = 24f))
        // Tall tablet clamps to 440dp ceiling
        assertEquals(440f, computeWrappedStageHeightDp(maxHeightDp = 1200f, topInsetDp = 24f, bottomInsetDp = 24f))
    }

    @Test
    fun resolveWrappedTapActionRespectsLtrAndRtlZones() {
        assertEquals(-1, resolveWrappedTapAction(tapX = 100f, width = 1000f, isRtl = false))
        assertEquals(1, resolveWrappedTapAction(tapX = 350f, width = 1000f, isRtl = false))

        assertEquals(-1, resolveWrappedTapAction(tapX = 800f, width = 1000f, isRtl = true))
        assertEquals(1, resolveWrappedTapAction(tapX = 650f, width = 1000f, isRtl = true))
    }

    @Test
    fun computeWrappedAdvanceDurationMillisSlowsWhenReading() {
        assertEquals(5_000L, computeWrappedAdvanceDurationMillis(remainingFraction = 0.5f, reading = false))
        assertEquals(20_000L, computeWrappedAdvanceDurationMillis(remainingFraction = 0.5f, reading = true))
        assertEquals(0L, computeWrappedAdvanceDurationMillis(remainingFraction = -0.2f, reading = true))
    }

    @Test
    fun computeListeningWindowTrimsLongSilentGapAndPreservesEveningWrap() {
        val counts = IntArray(24)
        counts[22] = 5
        counts[23] = 8
        counts[0] = 3
        val window = computeListeningWindow(counts)
        assertTrue(window.size >= 9)
        assertTrue(22 in window && 23 in window && 0 in window)
        assertTrue(window.indexOf(22) < window.indexOf(0))
    }
}
