package com.maxrave.simpmusic.weft

import com.maxrave.simpmusic.ui.component.needsWholeWordShaping
import dev.weft.compose.text.WeftSweepSegments
import dev.weft.compose.threshold.WeftTieBreak
import dev.weft.compose.threshold.WeftTimestampIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WeftLyricsBridgeTest {
    @Test
    fun timestampIndexResolvesPreRollAndOffsetShiftedPlayback() {
        val index =
            WeftTimestampIndex(
                lineStartsMs = longArrayOf(1_000L, 4_000L, 8_000L),
                tieBreak = WeftTieBreak.LAST,
            )
        assertEquals(WeftTimestampIndex.NO_INDEX, index.resolve(500L))
        assertEquals(0, index.resolve(1_000L))
        val hint1 = index.resolve(4_500L, hintIndex = 0)
        assertEquals(1, hint1)
        // Bluetooth/lyrics offset subtraction moves 4_200 - 500 -> 3_700 (still line 0)
        assertEquals(0, index.resolve(4_200L - 500L, hintIndex = hint1))
        assertEquals(2, index.resolve(12_000L, hintIndex = hint1))
    }

    @Test
    fun sweepSegmentsCompileMonotonicallyIncludingIndicWords() {
        val words = listOf("नमस्ते", "दुनिया", "Hello")
        val text = words.joinToString(" ")
        assertTrue(words[0].needsWholeWordShaping())

        val startChars = intArrayOf(0, 7, 14)
        val endChars = intArrayOf(6, 13, text.length)
        val startMs = longArrayOf(1_000L, 1_500L, 2_000L)
        val endMs = longArrayOf(1_500L, 2_000L, 2_600L)

        val segments = WeftSweepSegments(startChars, endChars, startMs, endMs)
        assertEquals(3, segments.count)
        assertEquals(1_000L, segments.lineStartMs)
        assertEquals(2_600L, segments.lineEndMs)
    }
}