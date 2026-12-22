package com.maxrave.simpmusic.data.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LyricsfileLyricsTest {
    private val wordSynced =
        """
        version: "1.0"
        metadata:
          title: Song X
          artist: Artist Y
        lines:
          - text: Hello world
            start_ms: 1000
            end_ms: 2000
            words:
              - text: Hello
                start_ms: 1000
                end_ms: 1400
              - text: " world"
                start_ms: 1500
                end_ms: 1900
        """.trimIndent()

    @Test
    fun parsesWordLevelTimings() {
        val lines = assertNotNull(LyricsfileLyrics.parse(wordSynced))
        val line = lines.single()
        assertEquals(1_000L, line.timeMs)
        assertEquals(listOf("Hello", "world"), line.words.map { it.text })
        assertEquals(1_000L, line.words.first().startMs)
        assertEquals(1_400L, line.words.first().endMs)
    }

    @Test
    fun lineOnlyDocumentsStayLineSynced() {
        val lines =
            assertNotNull(
                LyricsfileLyrics.parse(
                    """
                    version: "1.0"
                    metadata:
                      title: Song X
                      artist: Artist Y
                    lines:
                      - text: Just a line
                        start_ms: 500
                        end_ms: 1800
                    """.trimIndent(),
                ),
            )
        val line = lines.single()
        assertEquals(500L, line.timeMs)
        assertEquals(1_800L, line.sungUntilMs)
        assertTrue(line.words.isEmpty())
    }

    @Test
    fun instrumentalMetadataIsNoLyrics() {
        assertNull(
            LyricsfileLyrics.parse(
                """
                version: "1.0"
                metadata:
                  title: Song X
                  artist: Artist Y
                  instrumental: true
                lines:
                  - text: Hello
                    start_ms: 1000
                """.trimIndent(),
            ),
        )
    }

    @Test
    fun invalidOversizedOrBlankDocumentsAreNull() {
        assertNull(LyricsfileLyrics.parse(""))
        assertNull(LyricsfileLyrics.parse("not: [valid"))
        assertNull(LyricsfileLyrics.parse("a".repeat(1_000_001)))
    }

    @Test
    fun wordsThatDoNotCoverTheLineTextAreDropped() {
        val lines =
            assertNotNull(
                LyricsfileLyrics.parse(
                    """
                    version: "1.0"
                    metadata:
                      title: Song X
                      artist: Artist Y
                    lines:
                      - text: Hello world
                        start_ms: 1000
                        words:
                          - text: Hello
                            start_ms: 1000
                    """.trimIndent(),
                ),
            )
        assertTrue(lines.single().words.isEmpty())
    }
}