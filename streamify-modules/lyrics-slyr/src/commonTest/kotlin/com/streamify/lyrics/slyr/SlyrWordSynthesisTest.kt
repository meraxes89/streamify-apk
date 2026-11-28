package com.streamify.lyrics.slyr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SlyrWordSynthesisTest {

    @Test
    fun losslessReconstructionAcrossScriptsAndZwjEmojis() {
        val samples = listOf(
            "Hello world, this is Streamify!",
            "東京の夜にきゅんと響く",
            "Annyeonghaseyo 오늘 밤 Together 🎶",
            "مرحبا بالعالم في الليل",
            "Family 👨‍👩‍👧‍👦 vibes and café naïve",
        )

        for (text in samples) {
            val syllables = SlyrWordTimingSynthesizer.synthesizeLine(
                lineText = text,
                lineStartMs = 10_000L,
                nextLineStartMs = 14_000L,
                trackMsPerSyllable = 220L,
            )
            assertTrue(syllables.isNotEmpty(), "Expected synthesized syllables for: $text")
            assertEquals(text, syllables.joinToString("") { it.text })

            // Verify contiguous UTF-16 charStart..charEnd offsets
            var cursor = 0
            for (syl in syllables) {
                assertEquals(cursor, syl.charStart)
                assertEquals(syl.text, text.substring(syl.charStart, syl.charEnd))
                cursor = syl.charEnd
            }
            assertEquals(text.length, cursor)
        }
    }

    @Test
    fun strictMonotonicityAndBounds() {
        val lrc = """
            [00:10.00]I've been tryna call
            [00:13.00]I've been on my own for long enough
            [00:17.00]Maybe you can show me how to love, maybe
        """.trimIndent()

        val compiled = SlyrBytecodeCompiler.compile(lrc, synthesizeMissingWordTimings = true)
        assertTrue(compiled.isSynced)
        assertEquals(SlyrBytecodeCompiler.SYNTHESIS_ALGO_VERSION, compiled.algoVersion)

        for (i in compiled.lines.indices) {
            val line = compiled.lines[i]
            assertEquals(TimingProvenance.SYNTHESIZED_WORD, line.provenance)
            assertTrue(line.isSynthesizedTiming)
            assertTrue(line.syllables.isNotEmpty())

            val nextStart = if (i + 1 < compiled.lines.size) compiled.lines[i + 1].timeMs else Long.MAX_VALUE
            assertTrue(line.syllables.first().startMs >= line.timeMs)
            assertTrue(line.syllables.last().endMs <= nextStart)

            for (j in line.syllables.indices) {
                val cur = line.syllables[j]
                assertTrue(cur.startMs < cur.endMs, "Expected positive span for '${cur.text}'")
                if (j + 1 < line.syllables.size) {
                    assertEquals(cur.endMs, line.syllables[j + 1].startMs)
                }
            }
        }
    }

    @Test
    fun nativeRichsyncPassThroughAndExportGate() {
        val lrc = """
            [00:10.00]<00:10.00>Real <00:10.45>native <00:10.90>timing
            [00:15.00]Synthesized line without inline tags
        """.trimIndent()

        val compiled = SlyrBytecodeCompiler.compile(lrc, synthesizeMissingWordTimings = true)
        assertEquals(2, compiled.lines.size)

        val nativeLine = compiled.lines[0]
        assertEquals(TimingProvenance.NATIVE_RICHSYNC, nativeLine.provenance)
        assertFalse(nativeLine.isSynthesizedTiming)
        assertEquals(10_000L, nativeLine.syllables[0].startMs)
        assertEquals(10_450L, nativeLine.syllables[1].startMs)
        assertEquals(10_900L, nativeLine.syllables[2].startMs)

        val synthLine = compiled.lines[1]
        assertEquals(TimingProvenance.SYNTHESIZED_WORD, synthLine.provenance)
        assertTrue(synthLine.isSynthesizedTiming)
        assertTrue(synthLine.syllables.isNotEmpty())

        // Export gate: NATIVE_RICHSYNC emits <mm:ss.xx> tags, SYNTHESIZED_WORD emits plain [mm:ss.xx] line
        val exported = LrcParser.exportLrc(compiled)
        val exportedLines = exported.split("\n")
        assertTrue(exportedLines[0].contains("<00:10.00>"))
        assertFalse(exportedLines[1].contains("<"))
        assertEquals("[00:15.00]Synthesized line without inline tags", exportedLines[1])
    }

    @Test
    fun interludeCapAndFastCadenceEstimation() {
        val config = SynthesisConfig()
        val fastLines = List(8) { idx ->
            val t = (idx + 1) * 1_500L
            LyricsLine(
                timeMs = t,
                text = "Fast rhythmic cadence testing every single syllable",
                provenance = TimingProvenance.LINE_SYNCED,
            )
        }
        val fastCadence = TrackCadenceEstimator.estimateMsPerSyllable(fastLines, config)
        assertTrue(fastCadence < config.defaultMsPerSyllable)
        assertTrue(fastCadence >= config.minMsPerSyllable)

        // 4-word line followed by a 25-second instrumental solo must cap within maxVocalWindowMs
        val lrc = """
            [00:10.00]Hold on right now
            [00:35.00]After the solo ends
        """.trimIndent()
        val compiled = SlyrBytecodeCompiler.compile(lrc)
        val firstLine = compiled.lines[0]
        val span = firstLine.syllables.last().endMs - firstLine.syllables.first().startMs
        assertTrue(span <= config.maxVocalWindowMs)
        assertTrue(firstLine.syllables.last().endMs <= 35_000L - config.tailBreathMs)
    }

    @Test
    fun boundarySafetyForFinalDuplicateDenseAndInstrumentalLines() {
        val lrc = """
            [00:05.00]♪
            [00:08.00][Guitar Solo]
            [00:12.00]Same timestamp line one
            [00:12.00]Bilingual translation line two
            [00:16.00]A
            [00:17.00]One two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen
        """.trimIndent()

        val compiled = SlyrBytecodeCompiler.compile(lrc, trackDurationMs = 25_000L)
        assertEquals(6, compiled.lines.size)

        // Instrumental cues stay LINE_SYNCED with empty syllables
        assertEquals(TimingProvenance.LINE_SYNCED, compiled.lines[0].provenance)
        assertTrue(compiled.lines[0].syllables.isEmpty())
        assertEquals(TimingProvenance.LINE_SYNCED, compiled.lines[1].provenance)
        assertTrue(compiled.lines[1].syllables.isEmpty())

        // Duplicate timestamps share the next strictly greater timestamp (16_000L)
        assertTrue(compiled.lines[2].syllables.isNotEmpty())
        assertTrue(compiled.lines[3].syllables.isNotEmpty())
        assertTrue(compiled.lines[2].syllables.last().endMs <= 16_000L)
        assertTrue(compiled.lines[3].syllables.last().endMs <= 16_000L)

        // Single-character line
        assertEquals("A", compiled.lines[4].syllables.single().text)

        // Dense 15-word line within 8s final window stays bounded by trackDurationMs
        val finalLine = compiled.lines[5]
        assertTrue(finalLine.syllables.last().endMs <= 25_000L)
        for (syl in finalLine.syllables) {
            assertTrue(syl.endMs >= syl.startMs)
        }
    }
}
