package com.streamify.lyrics.slyr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Compiler-level contracts for the SLYR staged IR pipeline (#625, S14):
 * unsynced passthrough, synthesis-off line handling, offset propagation,
 * duplicate-timestamp windows, NATIVE_RICHSYNC end clamping, and the
 * `trackDurationMs` tail fallback.
 */
class SlyrBytecodeCompilerTest {
    @Test
    fun unsyncedInputCompilesPassthroughUnsynced() {
        val compiled = SlyrBytecodeCompiler.compile("no timestamps at all")
        assertFalse(compiled.isSynced)
        assertEquals(SlyrBytecodeCompiler.SYNTHESIS_ALGO_VERSION, compiled.algoVersion)
        assertEquals(1, compiled.lines.size)
        assertEquals("no timestamps at all", compiled.lines[0].text)
        assertEquals(TimingProvenance.NONE, compiled.lines[0].provenance)
        assertTrue(compiled.lines[0].syllables.isEmpty())
        assertNull(compiled.lines[0].endTimeMs)
    }

    @Test
    fun synthesisDisabledKeepsLineSyncedProvenanceAndDurations() {
        val lrc =
            """
            [00:10.00]One two three
            [00:14.00]Four five six
            """.trimIndent()
        val compiled = SlyrBytecodeCompiler.compile(lrc, synthesizeMissingWordTimings = false)

        assertTrue(compiled.isSynced)
        for (line in compiled.lines) {
            assertEquals(TimingProvenance.LINE_SYNCED, line.provenance)
            assertTrue(line.syllables.isEmpty())
            // Duration is the gap to the next strictly greater stamp, min 500ms.
            assertEquals(4_000L, line.durationMs)
        }
        assertEquals(14_000L, compiled.lines[0].endTimeMs)
    }

    @Test
    fun offsetsFlowThroughGlobalOffsetAndSynthesizedSpans() {
        val lrc = "[offset: 1000]\n[00:10.00]Hello there friend"
        val compiled = SlyrBytecodeCompiler.compile(lrc)
        assertEquals(1_000L, compiled.globalOffsetMs)
        val line = compiled.lines.single()
        assertEquals(11_000L, line.timeMs)
        assertEquals(TimingProvenance.SYNTHESIZED_WORD, line.provenance)
        assertTrue(line.syllables.first().startMs >= 11_000L)
    }

    @Test
    fun duplicateTimestampsShareTheNextStrictlyGreaterWindow() {
        val lrc =
            """
            [00:10.00]Original language line
            [00:10.00]Translated duplicate line
            [00:18.00]After the pair
            """.trimIndent()
        val compiled = SlyrBytecodeCompiler.compile(lrc)

        assertEquals(3, compiled.lines.size)
        val first = compiled.lines[0]
        val second = compiled.lines[1]
        assertEquals(10_000L, first.timeMs)
        assertEquals(10_000L, second.timeMs)
        assertEquals(18_000L, first.endTimeMs)
        assertEquals(18_000L, second.endTimeMs)
        // Both duplicates synthesize strictly inside the shared 10s–18s window.
        assertTrue(first.syllables.last().endMs <= 18_000L, "duplicate #1 overruns its window")
        assertTrue(second.syllables.last().endMs <= 18_000L, "duplicate #2 overruns its window")
        // TrackCadenceEstimator.nextStrictlyGreaterTime must skip equal stamps.
        assertEquals(18_000L, TrackCadenceEstimator.nextStrictlyGreaterTime(compiled.lines, 0))
        assertEquals(18_000L, TrackCadenceEstimator.nextStrictlyGreaterTime(compiled.lines, 1))
    }

    @Test
    fun nativeRichsyncLastSyllableClampsAgainstNextLineStart() {
        val lrc =
            """
            [00:10.00]<00:10.00>a <00:11.00>b <00:12.00>longword
            [00:12.50]Next line starts here
            """.trimIndent()
        val compiled = SlyrBytecodeCompiler.compile(lrc, synthesizeMissingWordTimings = true)
        val rich = compiled.lines[0]
        assertEquals(TimingProvenance.NATIVE_RICHSYNC, rich.provenance)

        // Last syllable's natural end would be 12_600 (start + 600ms tail),
        // past the next line at 12_500 — clamped to the clamp limit.
        assertEquals(12_500L, rich.syllables.last().endMs)
        // Ground-truth timing is never re-synthesized: starts survive verbatim.
        assertEquals(listOf(10_000L, 11_000L, 12_000L), rich.syllables.map { it.startMs })
    }

    @Test
    fun finalLineEndsAtTrackDurationOrMinimumFallback() {
        val withDuration = SlyrBytecodeCompiler.compile("[00:20.00]Last words", trackDurationMs = 30_000L)
        assertEquals(30_000L, withDuration.lines.single().endTimeMs)
        assertEquals(10_000L, withDuration.lines.single().durationMs)

        // A track duration before the line start falls back to the +4s stub.
        val badDuration = SlyrBytecodeCompiler.compile("[00:20.00]Last words", trackDurationMs = 15_000L)
        assertEquals(24_000L, badDuration.lines.single().endTimeMs)
        assertEquals(4_000L, badDuration.lines.single().durationMs)

        // No duration at all: same +4s stub, and a tight window still clamps to the 500ms floor.
        val floor = SlyrBytecodeCompiler.compile("[00:20.00]A\n[00:20.20]B")
        // The first line's end is the next strictly greater stamp (20.2s)…
        assertEquals(20_200L, floor.lines[0].endTimeMs)
        // …but its duration never drops below the 500ms floor.
        assertEquals(500L, floor.lines[0].durationMs)
    }
}
