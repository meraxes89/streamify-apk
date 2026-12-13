package com.streamify.lyrics.slyr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Cadence-estimation contracts (#625, S14): non-vocal line filtering, the
 * strictly-greater successor rule across duplicate stamps, gap-window bounds,
 * median selection with clamping, and the small-sample default.
 */
class TrackCadenceEstimatorTest {
    private fun line(
        timeMs: Long,
        text: String,
    ): LyricsLine = LyricsLine(timeMs = timeMs, text = text, provenance = TimingProvenance.LINE_SYNCED)

    @Test
    fun nonVocalCuesAreFiltered() {
        assertTrue(TrackCadenceEstimator.isInstrumentalOrNonVocal("♪"))
        assertTrue(TrackCadenceEstimator.isInstrumentalOrNonVocal("[Guitar Solo]"))
        assertTrue(TrackCadenceEstimator.isInstrumentalOrNonVocal("(Interlude)"))
        assertTrue(TrackCadenceEstimator.isInstrumentalOrNonVocal("Instrumental"))
        assertTrue(TrackCadenceEstimator.isInstrumentalOrNonVocal("  "))
        assertTrue(!TrackCadenceEstimator.isInstrumentalOrNonVocal("Sing me a song"))
    }

    @Test
    fun nextStrictlyGreaterTimeSkipsDuplicateAndEqualStamps() {
        val lines =
            listOf(
                line(1_000L, "a"),
                line(1_000L, "a translation"),
                line(1_000L, "a second duplicate"),
                line(4_000L, "b"),
                line(4_000L, "b translation"),
                line(9_000L, "c"),
            )
        assertEquals(4_000L, TrackCadenceEstimator.nextStrictlyGreaterTime(lines, 0))
        assertEquals(4_000L, TrackCadenceEstimator.nextStrictlyGreaterTime(lines, 2))
        assertEquals(9_000L, TrackCadenceEstimator.nextStrictlyGreaterTime(lines, 3))
        assertNull(TrackCadenceEstimator.nextStrictlyGreaterTime(lines, 5))
        val onlyDuplicates = listOf(line(2_000L, "a"), line(2_000L, "a"))
        assertNull(TrackCadenceEstimator.nextStrictlyGreaterTime(onlyDuplicates, 0))
    }

    @Test
    fun medianCadenceIsClampedAndSmallSamplesFallBackToDefault() {
        val config = SynthesisConfig(defaultMsPerSyllable = 240L, minMsPerSyllable = 110L, maxMsPerSyllable = 420L)

        // Under 6 usable samples → default, regardless of the gaps.
        val few = (1..4).map { idx -> line(idx * 1_400L, "Two words") }
        assertEquals(240L, TrackCadenceEstimator.estimateMsPerSyllable(few, config))

        // 8 tight 1.3s gaps on a one-syllable line → 1300ms/syllable median,
        // clamped up from 1300 to maxMsPerSyllable.
        val slow = (1..8).map { idx -> line(idx * 1_300L, "night") }
        assertEquals(config.maxMsPerSyllable, TrackCadenceEstimator.estimateMsPerSyllable(slow, config))

        // Gaps outside [1200, 7000] never contribute samples: instrumental-length
        // gaps alone still fall back to the default.
        val sparse = (1..8).map { idx -> line(idx * 60_000L, "Far apart lines") }
        assertEquals(240L, TrackCadenceEstimator.estimateMsPerSyllable(sparse, config))

        // An 8-word line over 2s gaps → a cadence inside the clamp, reported
        // verbatim (below the default, above the floor).
        val mid = (1..8).map { idx -> line(idx * 2_000L, "one two three four five six seven eight") }
        val cadence = TrackCadenceEstimator.estimateMsPerSyllable(mid, config)
        assertTrue(cadence in config.minMsPerSyllable..config.maxMsPerSyllable)
        assertTrue(cadence < config.defaultMsPerSyllable)
    }

    @Test
    fun instrumentalLinesNeverDonateSamples() {
        val mixed =
            listOf(
                line(1_000L, "[Piano Solo]"),
                line(60_000L, "Real vocal line starts after the solo"),
                line(63_000L, "Second vocal line here"),
            )
        // Only the 60s→63s pair is usable (3s gap), still under MIN_SAMPLE_LINES → default.
        assertEquals(240L, TrackCadenceEstimator.estimateMsPerSyllable(mixed, SynthesisConfig()))
    }
}
