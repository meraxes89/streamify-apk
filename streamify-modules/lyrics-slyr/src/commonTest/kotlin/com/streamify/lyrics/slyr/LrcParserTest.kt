package com.streamify.lyrics.slyr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Fixture-driven contracts for the lossless LRC/ELRC front door of the SLYR
 * pipeline (#625, S14): metadata-tag skipping, `[offset:]` shifting (including
 * negative offsets), multi-timestamp lines, centisecond vs millisecond
 * fraction widths, word-tagged ELRC provenance, and the provenance-gated
 * exporter.
 */
class LrcParserTest {
    @Test
    fun metadataLinesAreSkippedAndBlankInputIsUnsynced() {
        val blank = LrcParser.parse("")
        assertFalse(blank.isSynced)
        assertTrue(blank.lines.isEmpty())

        val unsynced =
            LrcParser.parse(
                """
                [ti:Title]
                [ar:Artist]
                [al:Album]
                [by:Someone]
                Just a plain unsynced line
                And another one
                """.trimIndent(),
            )
        assertFalse(unsynced.isSynced)
        assertEquals(2, unsynced.lines.size)
        assertEquals(TimingProvenance.NONE, unsynced.lines[0].provenance)
        assertEquals("Just a plain unsynced line", unsynced.lines[0].text)
        assertEquals(0L, unsynced.lines[1].timeMs)
    }

    @Test
    fun positiveAndNegativeOffsetsShiftEveryStampIncludingWordTags() {
        val positive =
            LrcParser.parse("[offset: 250]\n[00:10.00]First\n[00:20.00]<00:20.50>a <00:21.00>b")
        assertTrue(positive.isSynced)
        assertEquals(250L, positive.globalOffsetMs)
        assertEquals(10_250L, positive.lines[0].timeMs)
        val elrc = positive.lines[1]
        assertEquals(20_250L, elrc.timeMs)
        assertEquals(20_750L, elrc.syllables[0].startMs)
        assertEquals(21_250L, elrc.syllables[1].startMs)

        val negative = LrcParser.parse("[offset:-500]\n[00:10.00]Only")
        assertEquals(-500L, negative.globalOffsetMs)
        assertEquals(9_500L, negative.lines[0].timeMs)
    }

    @Test
    fun multiTimestampLinesExpandAndLinesSortByTime() {
        val doc =
            LrcParser.parse(
                """
                [00:40.00]Chorus
                [00:10.00][00:25.00]Repeated hook
                """.trimIndent(),
            )
        assertEquals(3, doc.lines.size)
        assertEquals(listOf(10_000L, 25_000L, 40_000L), doc.lines.map { it.timeMs })
        assertTrue(doc.lines.all { it.text == "Repeated hook" || it.text == "Chorus" })
        assertTrue(doc.lines.zipWithNext().all { (a, b) -> a.timeMs <= b.timeMs })
    }

    @Test
    fun centisecondsAndMillisecondsFractionsBothResolve() {
        val doc = LrcParser.parse("[00:01.50]Half\n[00:02.123]Milli")
        assertEquals(1_500L, doc.lines[0].timeMs)
        assertEquals(2_123L, doc.lines[1].timeMs)
    }

    @Test
    fun elrcWordTagsProduceRichsyncSyllablesWithContiguousCharOffsets() {
        val doc = LrcParser.parse("[00:05.00]<00:05.00>Hello <00:05.40>world <00:05.80>again")
        val line = doc.lines.single()
        assertEquals(TimingProvenance.NATIVE_RICHSYNC, line.provenance)
        assertEquals("Hello world again", line.text)

        var cursor = 0
        for (syl in line.syllables) {
            assertEquals(cursor, syl.charStart)
            assertEquals(syl.text, line.text.substring(syl.charStart, syl.charEnd))
            assertTrue(syl.endMs > syl.startMs)
            cursor = syl.charEnd
        }
        assertEquals(line.text.length, cursor)

        // Last word gets the fixed 600ms tail when no successor follows it.
        assertEquals(5_800L, line.syllables.last().startMs)
        assertEquals(6_400L, line.syllables.last().endMs)
    }

    @Test
    fun wordlessBodyKeepsRawTextAsTyped() {
        val doc = LrcParser.parse("[00:12.00]   spaced   out   ")
        val line = doc.lines.single()
        assertEquals(TimingProvenance.LINE_SYNCED, line.provenance)
        assertEquals("spaced   out", line.text)
        assertTrue(line.syllables.isEmpty())
    }

    @Test
    fun exportRoundTripsSyncedAndUnsyncedDocuments() {
        val lrc =
            """
            [00:10.00]First plain line
            [00:15.00]<00:15.00>Rich <00:15.50>sync <00:16.00>line
            """.trimIndent()
        val compiled = SlyrBytecodeCompiler.compile(lrc, synthesizeMissingWordTimings = false)
        val exported = LrcParser.exportLrc(compiled)
        val reparsed = LrcParser.parse(exported)

        assertEquals(2, reparsed.lines.size)
        assertEquals(10_000L, reparsed.lines[0].timeMs)
        assertEquals("First plain line", reparsed.lines[0].text)
        assertEquals(TimingProvenance.LINE_SYNCED, reparsed.lines[0].provenance)

        val rich = reparsed.lines[1]
        assertEquals(TimingProvenance.NATIVE_RICHSYNC, rich.provenance)
        assertEquals(3, rich.syllables.size)
        assertEquals(15_500L, rich.syllables[1].startMs)

        // Unsynced documents export as bare text, one line per entry.
        val plain = LyricsData(lines = listOf(LyricsLine(0L, "one", provenance = TimingProvenance.NONE)), isSynced = false)
        assertEquals("one", LrcParser.exportLrc(plain))
    }
}
