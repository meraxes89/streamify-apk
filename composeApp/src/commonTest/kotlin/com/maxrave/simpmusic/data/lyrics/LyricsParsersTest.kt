package com.maxrave.simpmusic.data.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Pins the wire-format parsers: Apple TTML, enhanced LRC, and QQ karaoke LRC. */
class LyricsParsersTest {
    private val ttml =
        """<?xml version="1.0" encoding="UTF-8"?>
<tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#parameter">
 <head><metadata>
  <ttm:agent xml:id="v1" type="person"/>
  <ttm:agent xml:id="v2" type="person"/>
 </metadata></head>
 <body><div>
  <p begin="10.0" end="14.0" ttm:agent="v1"><span begin="10.0" end="10.4">I</span> <span begin="10.5" end="11.0">been</span> <span begin="11.1" end="11.5">call</span><span begin="11.5" end="12.0">ing</span><span begin="12.1" end="13.0" ttm:role="x-bg">(ooh)</span></p>
  <p begin="20.0" end="22.0" ttm:agent="v2">Second line plain</p>
 </div></body>
</tt>
"""

    @Test
    fun ttmlSyllablesGlueIntoWordsAndBackingSplitsOff() {
        val lines = TtmlLyrics.parse(ttml)
        val first = lines.first { it.text == "I been calling" }

        assertEquals(10_000L, first.timeMs)
        assertEquals(listOf("I", "been", "calling"), first.words.map { it.text })
        val calling = first.words.last()
        assertEquals(11_100L, calling.startMs)
        assertEquals(12_000L, calling.endMs)
        assertEquals(2, calling.syllables.size)
        assertEquals(0, calling.syllables[0].startChar)
        assertEquals(4, calling.syllables[1].startChar)

        val backing = first.background
        assertNotNull(backing)
        assertEquals("(ooh)", backing.text)
        assertEquals(12_100L, backing.timeMs)
    }

    @Test
    fun ttmlLineSyncedParagraphAndAlignment() {
        val lines = TtmlLyrics.parse(ttml)
        val second = lines.first { it.text == "Second line plain" }
        assertEquals(20_000L, second.timeMs)
        assertEquals(22_000L, second.sungUntilMs)
        assertTrue(second.words.isEmpty())

        val first = lines.first { it.text == "I been calling" }
        assertEquals(LyricAlignment.Start, first.alignment)
        assertEquals(LyricAlignment.End, second.alignment)
    }

    @Test
    fun ttmlInstrumentalGapIsMarkedWhereTheVocalStops() {
        val lines = TtmlLyrics.parse(ttml)
        // First line ends (inc. backdrop at 13.0s) 7s before the next at 20.0s.
        assertTrue(lines.any { it.isGap && it.timeMs == 13_000L }, "lines were $lines")
        assertTrue(lines.first().isGap.not() || lines.first().timeMs == 0L)
    }

    @Test
    fun enhancedLrcParsesWordStamps() {
        val lines =
            EnhancedLrc.parse(
                """
                [00:10.00]<00:10.00>I <00:10.50>been <00:11.00>calling
                [00:20.00]Plain afterwards
                """.trimIndent(),
            )
        // Intro gap (first sung line starts at 10s) plus the two written lines.
        assertEquals(3, lines.size)
        assertTrue(lines[0].isGap)
        val first = lines[1]
        assertEquals(10_000L, first.timeMs)
        assertEquals(listOf("I", "been", "calling"), first.words.map { it.text })
        assertEquals(10_500L, first.words[1].startMs)
        assertEquals("Plain afterwards", lines[2].text)
        assertTrue(lines[2].words.isEmpty())
    }

    @Test
    fun enhancedLrcWithoutWordStampsIsEmptySoCallerFallsBack() {
        assertTrue(EnhancedLrc.parse("[00:10.00]Just a line\n[00:20.00]Another").isEmpty())
    }

    @Test
    fun karaokeQrcPrefixStampsParse() {
        val lines =
            KaraokeLrc.parse(
                "[10000,3000](10000,400,0)I (10500,500,0)been (11100,400,0)call(11500,500,0)ing",
            )
        // Intro gap (first sung line starts at 10s) plus the sung line.
        assertEquals(2, lines.size)
        val first = lines.first { it.text.isNotEmpty() }
        assertEquals(10_000L, first.timeMs)
        assertEquals(listOf("I", "been", "calling"), first.words.map { it.text })
        assertEquals(
            2,
            first.words
                .last()
                .syllables.size,
        )
        assertEquals(13_000L, first.sungUntilMs)
    }

    @Test
    fun enhancedLrcDecodesHtmlEntitiesOnce() {
        assertEquals("it's <fine> & dandy", EnhancedLrc.decodeEntities("it&#x27;s &lt;fine&gt; &amp; dandy"))
        // Double-escaped stays single-decoded: &amp;#x27; is a literal &#x27; text.
        assertEquals("&#x27;", EnhancedLrc.decodeEntities("&amp;#x27;"))
    }

    @Test
    fun lrcParsesBgRowsAndIgnoresOrphanLeadingBg() {
        val lines =
            LrcLibLyrics.parseLrc(
                """
                [bg:<00:01.00>(orphan)]
                [00:10.00]<00:10.00>Praise <00:10.50>him
                [bg:<00:11.00>(let <00:11.40>all)]
                [bg:<00:12.00>(sing)]
                """.trimIndent(),
            )
        val lead = lines.first { it.text == "Praise him" }
        val backing = lead.background
        assertNotNull(backing)
        assertEquals(11_000L, backing.timeMs)
        assertEquals("(let all) (sing)", backing.text)
        assertEquals(listOf("(let", "all)", "(sing)"), backing.words.map { it.text })
    }

    @Test
    fun displayLineStripsOuterBracketsAndLeavesOriginalIntact() {
        val raw =
            LyricLine(
                timeMs = 1_000L,
                text = "(ooh yeah)",
                words =
                    listOf(
                        LyricWord(1_000L, 1_300L, "(ooh"),
                        LyricWord(1_300L, 1_700L, "yeah)"),
                    ),
            )
        assertEquals("ooh yeah", raw.displayText)
        assertEquals("(ooh yeah)", raw.text)
        val clean = raw.displayLine
        assertEquals("ooh yeah", clean.text)
        assertEquals(listOf("ooh", "yeah"), clean.words.map { it.text })

        val plain = LyricLine(timeMs = 2_000L, text = "no brackets")
        assertTrue(plain.displayLine === plain)
    }

    @Test
    fun withBackgroundVocalsKeepsStructuredBgRowOverTrailingBracket() {
        val lines =
            LrcLibLyrics
                .parseLrc(
                    """
                    [00:10.00]Lead line (ignored)
                    [bg:<00:11.00>(real backing)]
                    """.trimIndent(),
                ).withBackgroundVocals()
        val lead = lines.first { it.text.startsWith("Lead line") }
        assertEquals("Lead line (ignored)", lead.text)
        assertEquals("(real backing)", lead.background?.text)
    }
}