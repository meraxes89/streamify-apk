package com.streamify.lyrics.slyr

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Timing/alignment contracts for the incremental cursor engine (#625, S14):
 * O(log N) binary search, amortized O(1) forward advance (including the
 * one-line look-ahead fast path), seek fallback, strictly linear syllable
 * sweep, and the non-linear visual envelope helpers.
 */
class LyricsPlaybackEngineTest {
    private fun lines(vararg times: Long): List<LyricsLine> = times.map { LyricsLine(timeMs = it, text = "line $it") }

    private fun syllable(
        start: Long,
        end: Long,
    ): Syllable = Syllable(text = "syl", startMs = start, endMs = end)

    @Test
    fun binarySearchFindsLastLineStartedAtOrBeforePosition() {
        val lines = lines(1_000L, 3_000L, 3_000L, 7_000L, 12_000L)

        assertEquals(-1, LyricsPlaybackEngine.findActiveLineIndex(lines, 999L))
        assertEquals(0, LyricsPlaybackEngine.findActiveLineIndex(lines, 1_000L))
        assertEquals(0, LyricsPlaybackEngine.findActiveLineIndex(lines, 2_999L))
        // Duplicate stamps resolve to the last of the equal pair.
        assertEquals(2, LyricsPlaybackEngine.findActiveLineIndex(lines, 3_500L))
        assertEquals(3, LyricsPlaybackEngine.findActiveLineIndex(lines, 7_000L))
        assertEquals(4, LyricsPlaybackEngine.findActiveLineIndex(lines, 999_999L))
        assertEquals(-1, LyricsPlaybackEngine.findActiveLineIndex(emptyList(), 100L))
    }

    @Test
    fun incrementalCursorAdvancesWithoutBinarySearchAndHandlesLookahead() {
        val lines = lines(1_000L, 3_000L, 5_000L, 7_000L, 9_000L)

        // Still on current line.
        assertEquals(0, LyricsPlaybackEngine.findActiveLineIndexIncremental(lines, 1_500L, 0))
        // One-line look-ahead fast path (skip the binary search).
        assertEquals(1, LyricsPlaybackEngine.findActiveLineIndexIncremental(lines, 3_200L, 0))
        // Sequential walk across several frames without a seek.
        var cursor = 0
        for (t in 1_000L..9_000L step 250L) {
            val next = LyricsPlaybackEngine.findActiveLineIndexIncremental(lines, t, cursor)
            assertEquals(LyricsPlaybackEngine.findActiveLineIndex(lines, t), next, "at $t ms")
            cursor = next
        }
        // Before the first line, regardless of the cursor hint.
        assertEquals(-1, LyricsPlaybackEngine.findActiveLineIndexIncremental(lines, 500L, 3))
        // A backward jump falls back to binary search.
        assertEquals(0, LyricsPlaybackEngine.findActiveLineIndexIncremental(lines, 1_200L, 4))
    }

    @Test
    fun syllableProgressIsStrictlyLinearAndClamped() {
        val syl = syllable(4_000L, 5_000L)
        assertEquals(0.0f, LyricsPlaybackEngine.getSyllableProgress(syl, 3_000L))
        assertEquals(0.0f, LyricsPlaybackEngine.getSyllableProgress(syl, 4_000L))
        assertEquals(1.0f, LyricsPlaybackEngine.getSyllableProgress(syl, 5_000L))
        assertEquals(1.0f, LyricsPlaybackEngine.getSyllableProgress(syl, 60_000L))

        var previous = 0.0f
        for (t in 4_000L..5_000L step 100L) {
            val progress = LyricsPlaybackEngine.getSyllableProgress(syl, t)
            assertTrue(progress in 0.0f..1.0f)
            assertTrue(progress >= previous)
            // Linearity: 100 ms steps cover exactly 10% of the span.
            val expected = (t - 4_000L) / 1_000f
            assertTrue(abs(progress - expected) < 1e-4f, "expected $expected at $t ms, got $progress")
            previous = progress
        }

        // Degenerate zero-length syllable: the leading guard wins at its own
        // stamp (nothing has elapsed yet), and it saturates once passed.
        assertEquals(0.0f, LyricsPlaybackEngine.getSyllableProgress(syllable(4_000L, 4_000L), 4_000L))
        assertEquals(1.0f, LyricsPlaybackEngine.getSyllableProgress(syllable(4_000L, 4_000L), 4_001L))
    }

    @Test
    fun visualEnvelopesPeakMidwayAndStayBounded() {
        assertEquals(0.0f, LyricsPlaybackEngine.evaluateVisualGlow(0.0f))
        // sin(π) is not exactly zero in floating point — the envelope only
        // needs to be within float noise of zero at the endpoints.
        assertTrue(abs(LyricsPlaybackEngine.evaluateVisualGlow(1.0f)) < 1e-6f)
        assertEquals(1.0f, LyricsPlaybackEngine.evaluateVisualGlow(0.5f), 1e-6f)
        // Out-of-range inputs clamp into the envelope instead of extrapolating
        // (2.0 clamps to 1.0, i.e. the sin(π) endpoint residue again).
        assertEquals(0.0f, LyricsPlaybackEngine.evaluateVisualGlow(-1.0f))
        assertTrue(abs(LyricsPlaybackEngine.evaluateVisualGlow(2.0f)) < 1e-6f)

        val midpointScale = LyricsPlaybackEngine.evaluateVisualScale(0.5f)
        assertTrue(midpointScale in 1.0f..1.051f)
        assertEquals(1.0f, LyricsPlaybackEngine.evaluateVisualScale(0.0f))
        // The sin(π) residue (≈6e-18 after the 0.05 factor) vanishes in float.
        assertTrue(abs(LyricsPlaybackEngine.evaluateVisualScale(1.0f) - 1.0f) < 1e-6f)
        assertTrue(abs(LyricsPlaybackEngine.evaluateVisualScale(3.0f) - 1.0f) < 1e-6f)
    }
}
