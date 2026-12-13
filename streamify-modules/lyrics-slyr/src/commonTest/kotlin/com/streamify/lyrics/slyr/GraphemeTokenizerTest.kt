package com.streamify.lyrics.slyr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Script-aware tokenizer contracts (#625, S14): lossless UTF-16 reconstruction
 * (`tokens.joinToString("") == input`), contiguous char offsets across spaced
 * and non-spaced scripts, small-kana folding, regional-indicator flags, ZWJ
 * emoji clusters, and syllable counting floors.
 */
class GraphemeTokenizerTest {
    private fun assertLosslessAndContiguous(text: String) {
        val tokens = GraphemeTokenizer.tokenize(text)
        if (text.isEmpty()) {
            assertTrue(tokens.isEmpty(), "empty input must tokenize to nothing")
            return
        }
        assertTrue(tokens.isNotEmpty(), "expected tokens for $text")

        assertEquals(text, tokens.joinToString("") { it.text }, "lossless reconstruction failed for $text")

        var cursor = 0
        for (token in tokens) {
            assertEquals(cursor, token.charStart, "offset drift at '$token' in $text")
            assertEquals(token.text, text.substring(token.charStart, token.charEnd))
            cursor = token.charEnd
        }
        assertEquals(text.length, cursor, "final offset mismatch for $text")
    }

    @Test
    fun losslessReconstructionAcrossSpacedAndNonSpacedScripts() {
        assertLosslessAndContiguous("Hello world, this is Streamify!")
        assertLosslessAndContiguous("東京の夜にきゅんと響く")
        assertLosslessAndContiguous("안녕하세요 오늘 밤 함께")
        assertLosslessAndContiguous("مرحبا بالعالم في الليل")
        assertLosslessAndContiguous("Привет мир, пока")
        assertLosslessAndContiguous("   leading and trailing   ")
        assertLosslessAndContiguous("")
    }

    @Test
    fun smallKanaFoldsIntoThePrecedingMora() {
        val tokens = GraphemeTokenizer.tokenize("きゅんと")
        // きゅ is one mora token; きゅん folds っ-less small ゅ into き, then ん, と.
        assertEquals("きゅ", tokens[0].text)
        assertEquals(listOf("きゅ", "ん", "と"), tokens.map { it.text })
        assertLosslessAndContiguous("きゅんとします")
    }

    @Test
    fun zwjEmojiAndFlagsStaySingleTokens() {
        // Family ZWJ sequence: one cluster (11 UTF-16 chars) + its trailing space.
        val zwj = GraphemeTokenizer.tokenize("hi 👨‍👩‍👧‍👦 bye")
        val emojiToken = zwj[1]
        assertEquals("👨‍👩‍👧‍👦 ", emojiToken.text)
        assertEquals(12, emojiToken.charEnd - emojiToken.charStart)
        assertLosslessAndContiguous("hi 👨‍👩‍👧‍👦 bye")

        // Regional indicator pair → one flag grapheme (4 UTF-16 chars).
        val flags = GraphemeTokenizer.tokenize("flags 🇮🇳 and 🇯🇵 rule")
        val flagToken = flags[1]
        assertEquals("🇮🇳 ", flagToken.text)
        assertEquals(5, flagToken.charEnd - flagToken.charStart)
        assertLosslessAndContiguous("flags 🇮🇳 and 🇯🇵 rule")
    }

    @Test
    fun latinVowelClustersEstimateSyllablesAndPunctuationAddsWeight() {
        assertEquals(1, GraphemeTokenizer.countSyllables("night"))
        assertEquals(2, GraphemeTokenizer.countSyllables("naïve"))
        assertEquals(3, GraphemeTokenizer.countSyllables("beautiful"))
        assertEquals(0, GraphemeTokenizer.countSyllables("   "))
        assertEquals(1, GraphemeTokenizer.countSyllables("!!!")) // non-letter runs still count one word
        // Multi-token line: syllables are summed over words.
        assertEquals(2, GraphemeTokenizer.countSyllables("Star Boy"))

        val plain = GraphemeTokenizer.tokenize("night").single()
        val paused = GraphemeTokenizer.tokenize("night,").single()
        val stopped = GraphemeTokenizer.tokenize("night.").single()
        assertTrue(paused.weight > plain.weight, "comma must add weight")
        assertTrue(stopped.weight > paused.weight, "period must add more weight than comma")
    }

    @Test
    fun nonSpacedScriptTokensAreWeightOnePerGrapheme() {
        val tokyo = GraphemeTokenizer.tokenize("東京")
        assertEquals(2, tokyo.size)
        assertTrue(tokyo.all { it.weight >= 1.0 })
        assertEquals(2, GraphemeTokenizer.countSyllables("東京"))
    }
}
