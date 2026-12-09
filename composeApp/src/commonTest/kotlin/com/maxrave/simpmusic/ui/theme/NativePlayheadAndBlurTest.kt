package com.maxrave.simpmusic.ui.theme

import androidx.compose.ui.unit.dp
import com.maxrave.simpmusic.ui.component.quantizeBlurDp
import kotlin.test.Test
import kotlin.test.assertEquals

class NativePlayheadAndBlurTest {
    @Test
    fun playheadClockExtrapolatesOnlyWhilePlayingAndNotBuffering() {
        var nowNs = 1_000_000_000L
        val clock = NativePlayheadClock(nanoClock = { nowNs })

        clock.update(positionMs = 10_000L, durationMs = 20_000L, isPlaying = true, isBuffering = false)
        nowNs += 500_000_000L // +500 ms
        assertEquals(10_500L, clock.extrapolatedPositionMs())

        // Clamps at durationMs
        nowNs += 30_000_000_000L
        assertEquals(20_000L, clock.extrapolatedPositionMs())

        // Paused or buffering returns exact sampled positionMs
        clock.update(positionMs = 5_000L, durationMs = 20_000L, isPlaying = false, isBuffering = false)
        nowNs += 1_000_000_000L
        assertEquals(5_000L, clock.extrapolatedPositionMs())

        clock.update(positionMs = 5_000L, durationMs = 20_000L, isPlaying = true, isBuffering = true)
        nowNs += 1_000_000_000L
        assertEquals(5_000L, clock.extrapolatedPositionMs())
    }

    @Test
    fun findActiveLyricIndexBinarySearchesSortedTimestamps() {
        val timestamps = longArrayOf(1000L, 4500L, 9000L, 15000L)
        assertEquals(-1, findActiveLyricIndex(timestamps, 500L))
        assertEquals(0, findActiveLyricIndex(timestamps, 1000L))
        assertEquals(0, findActiveLyricIndex(timestamps, 4499L))
        assertEquals(1, findActiveLyricIndex(timestamps, 4500L))
        assertEquals(3, findActiveLyricIndex(timestamps, 25000L))
        assertEquals(-1, findActiveLyricIndex(LongArray(0), 1000L))
    }

    @Test
    fun quantizeBlurDpBucketsToHalfDpSteps() {
        assertEquals(0.dp, quantizeBlurDp(0.dp))
        assertEquals(0.dp, quantizeBlurDp((-1).dp))
        assertEquals(1.5.dp, quantizeBlurDp(1.4.dp))
        assertEquals(1.5.dp, quantizeBlurDp(1.6.dp))
        assertEquals(2.0.dp, quantizeBlurDp(1.8.dp))
    }
}
