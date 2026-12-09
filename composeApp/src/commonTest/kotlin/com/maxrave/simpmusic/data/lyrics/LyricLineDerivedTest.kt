package com.maxrave.simpmusic.data.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Derived-helper coverage for the #538 P3 renderer port: sweep spans, lift
 * curves and growing-word qualification/sampling. The draw phase consumes
 * exactly these numbers; pinning them here pins the visible motion.
 */
class LyricLineDerivedTest {
    private fun word(
        text: String,
        startMs: Long,
        endMs: Long,
        syllables: List<LyricSyllable> = emptyList(),
    ) = LyricWord(startMs = startMs, endMs = endMs, text = text, syllables = syllables)

    @Test
    fun sweepSpansSplitBySyllablesWherePresent() {
        val enough =
            word(
                text = "enough",
                startMs = 0L,
                endMs = 1_000L,
                syllables =
                    listOf(
                        LyricSyllable(0L, 400L, 0, 2),
                        LyricSyllable(400L, 1_000L, 2, 6),
                    ),
            )
        val plain = word(text = "now", startMs = 1_200L, endMs = 1_600L)
        val line = LyricLine(timeMs = 0L, text = "enough now", words = listOf(enough, plain))
        assertEquals(
            listOf(0 until 2, 2 until 6, 7 until 10),
            line.sweepSpans,
        )
    }

    @Test
    fun wordLiftRisesAndSettles() {
        // Held word (1900ms): lift reaches liftHeight ceiling mid-word, back to 0 after end+700.
        val line =
            LyricLine(
                timeMs = 0L,
                text = "golden",
                words = listOf(word("golden", 100L, 2_000L)),
            )
        assertEquals(0f, line.wordLift(0, 100L), 0.001f)
        assertTrue(line.wordLift(0, 1_000L) > 0.9f, "mid-word lift should be near full: ${line.wordLift(0, 1_000L)}")
        assertEquals(0f, line.wordLift(0, 2_700L), 0.001f)
        assertEquals(0f, line.wordLift(9, 1_000L), 0.001f)
    }

    @Test
    fun wordLiftQuickWordGetsFloorOnly() {
        // 150ms word: liftHeight floor 0.25 — peaks well below the held ceiling.
        val line =
            LyricLine(
                timeMs = 0L,
                text = "a b",
                words = listOf(word("a", 0L, 150L), word("b", 200L, 350L)),
            )
        assertTrue(line.wordLift(0, 150L) <= 0.26f, "quick lift ${line.wordLift(0, 150L)}")
    }

    @Test
    fun growingQualificationByLengthAndHold() {
        fun qualifies(
            text: String,
            heldMs: Long,
        ): Boolean {
            val line =
                LyricLine(
                    timeMs = 0L,
                    text = text,
                    words = listOf(word(text, 0L, heldMs)),
                )
            return line.growingWords.isNotEmpty()
        }
        // Solo letter needs 1100ms; 2-3 chars scale from 1360; 4 chars 1050; 5+ needs 900 and 200/char.
        assertTrue(!qualifies("i", 1_000L))
        assertTrue(qualifies("i", 1_100L))
        assertTrue(!qualifies("go", 1_300L))
        assertTrue(qualifies("go", 1_360L))
        assertTrue(!qualifies("gone", 1_000L))
        assertTrue(qualifies("gone", 1_050L))
        assertTrue(!qualifies("golden", 1_100L)) // 6 chars: needs >= 1200 by per-char rule
        assertTrue(qualifies("golden", 1_200L))
        assertTrue(!qualifies("eighties", 2_000L)) // 8 chars: never grows
    }

    @Test
    fun growingSkipsHyphenBlockAndJoinedScripts() {
        fun qualifies(text: String): Boolean {
            val line =
                LyricLine(
                    timeMs = 0L,
                    text = text,
                    words = listOf(word(text, 0L, 3_000L)),
                )
            return line.growingWords.isNotEmpty()
        }
        assertTrue(!qualifies("well-known".take(7)))
        assertTrue(!qualifies("日本語")) // block script
        assertTrue(!qualifies("שלום")) // joined (RTL) script
        assertTrue(qualifies("golden"))
    }

    @Test
    fun growingSampleTravelsAndRestsLifted() {
        val line =
            LyricLine(
                timeMs = 0L,
                text = "golden",
                words = listOf(word("golden", 0L, 2_000L)),
            )
        val growing = line.growingAt(0)!!
        val growth = CharGrowth()
        // Before the word: no swell, no bloom.
        growing.sampleInto(0, 0L, growth)
        assertEquals(1f, growth.scale, 0.001f)
        assertEquals(0f, growth.bloom, 0.001f)
        // Last letter starts moving later than the first (stagger): at 500ms
        // letter 0 is already swelling while letter 5 has barely begun.
        growing.sampleInto(0, 500L, growth)
        val firstBloom = growth.bloom
        growing.sampleInto(5, 500L, growth)
        assertTrue(firstBloom > growth.bloom, "first letter should lead: $firstBloom vs ${growth.bloom}")
        // At rest: scale back to 1, bloom 0, but the letter sits at the rest lift.
        growing.sampleInto(0, growing.restsAtMs + 1L, growth)
        assertEquals(1f, growth.scale, 0.001f)
        assertEquals(0f, growth.bloom, 0.001f)
        assertEquals(1f, growth.rise, 0.001f)
        // isGrowing window brackets start..restsAt.
        assertTrue(line.isGrowing(0L))
        assertTrue(!line.isGrowing(growing.restsAtMs + 1L))
        assertTrue(line.isLifted(growing.restsAtMs))
    }

    @Test
    fun animatesWindowCoversGrowthTail() {
        val line =
            LyricLine(
                timeMs = 0L,
                text = "golden",
                words = listOf(word("golden", 0L, 2_000L)),
            )
        val growing = line.growingAt(0)!!
        // restsAt = start + held * ((chars-1)*0.09 + 1.5) = 2000 * (0.45+1.5) = 3900.
        assertEquals(3_900L, growing.restsAtMs)
        assertEquals(3_900L, line.animatesUntilMs)
        assertEquals(0L, line.animatesFromMs)
    }
}