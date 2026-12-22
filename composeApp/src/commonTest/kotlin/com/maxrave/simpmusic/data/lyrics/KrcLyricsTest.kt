package com.maxrave.simpmusic.data.lyrics

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KrcLyricsTest {
    @Test
    fun parsesWordTimedKrcRows() {
        val lines =
            KrcLyrics.parse(
                """
                [ti:Song X]
                [offset:0]
                [1000,500]<0,300,0>Hello <300,200,0>world
                [3000,400]<0,400,0>Second line
                """.trimIndent(),
            )
        assertEquals(2, lines.size)
        val first = lines.first()
        assertEquals(1_000L, first.timeMs)
        assertEquals("Hello world", first.text)
        assertEquals(listOf("Hello", "world"), first.words.map { it.text })
        assertEquals(1_000L, first.words[0].startMs)
        assertEquals(1_300L, first.words[0].endMs)
        assertEquals(1_300L, first.words[1].startMs)
        assertEquals(1_500L, first.words[1].endMs)
    }

    @Test
    fun creditRowsAndRowsWithoutWordsAreSkipped() {
        val lines =
            KrcLyrics.parse(
                """
                [0,0]作词: Someone
                [0,0]作曲: Someone Else
                [500,200]No word tags here
                [1000,300]<0,300,0>Real line
                """.trimIndent(),
            )
        assertEquals(1, lines.size)
        assertEquals("Real line", lines.single().text)
    }

    @Test
    fun durationsAreClampedToTheNextWordAndAFloor() {
        val line = KrcLyrics.parse("[0,1000]<0,900,0>A <900,400,0>B").single()
        // The first word cannot run past where the second starts.
        assertEquals(0L, line.words[0].startMs)
        assertEquals(900L, line.words[0].endMs)
        // A zero duration still gets the minimum floor.
        val floored = KrcLyrics.parse("[0,1000]<0,0,0>A").single()
        assertTrue(floored.words.single().endMs > floored.words.single().startMs)
    }

    @Test
    fun outOfOrderWordOffsetsKeepTheTextButDropTheBrokenSweep() {
        val line = KrcLyrics.parse("[1000,2000]<300,200,0>B <0,300,0>A").single()
        // Offsets step backwards: the words are dropped, the text still sings.
        assertEquals("B A", line.text)
        assertTrue(line.words.isEmpty())
    }

    @Test
    fun lyricLinesContainingColonsSurviveTheCreditFilter() {
        val lines =
            KrcLyrics.parse(
                """
                [1000,1500]<0,500,0>It's 5:00 now
                [3000,1500]<0,300,0>作词: Someone
                """.trimIndent(),
            )
        // A colon mid-lyric is not a credit; a label and a colon is.
        assertEquals(1, lines.size)
        assertEquals("It's 5:00 now", lines.single().text)
    }

    @Test
    fun decodeRejectsBlankNonKrcAndMalformedPayloads() {
        assertNull(KrcLyrics.decode(""))
        // Valid Base64, but not the `krc1` magic.
        assertNull(KrcLyrics.decode(Base64.encode("abcd".encodeToByteArray())))
        // krc1 magic with garbage that cannot inflate.
        assertNull(KrcLyrics.decode(Base64.encode("krc1garbage".encodeToByteArray())))
        assertNull(KrcLyrics.decode("!!!not-base64!!!"))
    }
}