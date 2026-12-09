package com.maxrave.simpmusic.ui.component

import com.maxrave.domain.data.model.metadata.Line
import com.maxrave.domain.data.model.metadata.Lyrics
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Domain -> LyricLine bridge coverage (#538 P3). Pins text reconstruction,
 * word-end inference, the rich interlude rule and line-synced synthesis
 * survival — the panel renders exactly what this produces.
 */
class LyricsDomainConverterTest {
    private fun domainLine(
        start: Long,
        end: Long,
        words: String,
    ) = Line(endTimeMs = end.toString(), startTimeMs = start.toString(), words = words)

    @Test
    fun richSyncBecomesWordTimedLinesWithPlainText() {
        val lyrics =
            Lyrics(
                error = false,
                syncType = "RICH_SYNCED",
                lines =
                    listOf(
                        domainLine(
                            16_620L,
                            18_000L,
                            "<00:16.62> Và <00:16.64> em <00:17.00> nói",
                        ),
                        domainLine(20_000L, 21_000L, "<00:20.00> đi"),
                    ),
            )
        val lines = lyrics.toLyricLines(trackDurationMs = 200_000L)
        assertEquals(2, lines.size)
        val first = lines[0]
        assertEquals("Và em nói", first.text)
        assertEquals(16_620L, first.timeMs)
        assertEquals(listOf(16_620L, 16_640L, 17_000L), first.words.map { it.startMs })
        // Last piece ends at the line end, not the +500 fallback.
        assertEquals(18_000L, first.words.last().endMs)
        assertTrue(first.isWordSynced)
    }

    @Test
    fun richInterludeGapInsertedOnlyAfterThreeLitSeconds() {
        // Last word 16.62s lit; dots at 19.62s only if next line starts after.
        val withGap =
            Lyrics(
                error = false,
                syncType = "RICH_SYNCED",
                lines =
                    listOf(
                        domainLine(16_000L, 17_000L, "<00:16.62> word"),
                        domainLine(25_000L, 26_000L, "<00:25.00> next"),
                    ),
            )
        val converted = withGap.toLyricLines(trackDurationMs = 200_000L)
        assertEquals(3, converted.size)
        assertTrue(converted[1].isGap)
        assertEquals(19_620L, converted[1].timeMs)

        val noGap =
            Lyrics(
                error = false,
                syncType = "RICH_SYNCED",
                lines =
                    listOf(
                        domainLine(16_000L, 17_000L, "<00:16.62> word"),
                        domainLine(19_000L, 20_000L, "<00:19.00> next"),
                    ),
            )
        assertEquals(2, noGap.toLyricLines(trackDurationMs = 200_000L).size)
    }

    @Test
    fun lineSyncedKeepsSynthesizedWordTimings() {
        val lyrics =
            Lyrics(
                error = false,
                syncType = "LINE_SYNCED",
                lines =
                    listOf(
                        domainLine(0L, 4_000L, "golden hour one"),
                        domainLine(4_000L, 8_000L, "golden hour two"),
                    ),
            )
        val lines = lyrics.toLyricLines(trackDurationMs = 200_000L)
        // Synthesis survives the bridge: words exist, monotonic, inside the line span.
        assertTrue(lines[0].isWordSynced, "line-synced sheet should synthesize words: $lines")
        val starts = lines[0].words.map { it.startMs }
        assertEquals(starts.sorted(), starts)
        assertTrue(lines[0].words.all { it.startMs in 0L until 4_000L })
        assertEquals("golden hour one", lines[0].text)
    }

    @Test
    fun unsyncedStaysPlainWithNoWords() {
        val lyrics =
            Lyrics(
                error = false,
                syncType = "UNSYNCED",
                lines = listOf(domainLine(0L, 0L, "plain line one"), domainLine(0L, 0L, "plain line two")),
            )
        val lines = lyrics.toLyricLines(trackDurationMs = null)
        assertEquals(2, lines.size)
        assertTrue(lines.all { it.words.isEmpty() })
        assertEquals("plain line one", lines[0].text)
        assertEquals(null, lines[0].sungUntilMs)
    }

    @Test
    fun emptyAndNullSheetsConvertToEmpty() {
        assertTrue(
            Lyrics(error = false, lines = null, syncType = null).toLyricLines(1_000L).isEmpty(),
        )
        assertTrue(
            Lyrics(error = false, lines = emptyList(), syncType = "RICH_SYNCED")
                .toLyricLines(1_000L)
                .isEmpty(),
        )
    }
}