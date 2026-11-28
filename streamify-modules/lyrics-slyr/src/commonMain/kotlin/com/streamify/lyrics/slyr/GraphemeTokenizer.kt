package com.streamify.lyrics.slyr

/**
 * Pure-Kotlin KMP grapheme cluster & script-aware lyric tokenizer.
 *
 * Guarantees lossless reconstruction (`tokens.joinToString("") { it.text } == lineText`)
 * and exact UTF-16 `charStart..charEnd` offsets across Latin, Cyrillic, Arabic (RTL),
 * CJK/Kana/Hangul, and ZWJ emoji sequences.
 */
internal object GraphemeTokenizer {

    data class Token(
        val text: String,
        val charStart: Int,
        val charEnd: Int,
        val weight: Double,
    )

    fun tokenize(lineText: String): List<Token> {
        if (lineText.isEmpty()) return emptyList()

        val graphemes = splitGraphemes(lineText)
        val tokens = mutableListOf<Token>()
        var i = 0

        while (i < graphemes.size) {
            val g = graphemes[i]
            val firstCp = codePointAt(g.text, 0)

            if (isNonSpacedScript(firstCp)) {
                var endIdx = i + 1
                var combinedText = g.text
                var endOffset = g.end
                // Fold small kana (ゃゅょっ / ャュョッ) into the preceding mora token.
                while (endIdx < graphemes.size && isSmallKana(codePointAt(graphemes[endIdx].text, 0))) {
                    combinedText += graphemes[endIdx].text
                    endOffset = graphemes[endIdx].end
                    endIdx++
                }
                // Attach any trailing spaces to preserve lossless reconstruction.
                while (endIdx < graphemes.size && isWhitespaceGrapheme(graphemes[endIdx].text)) {
                    combinedText += graphemes[endIdx].text
                    endOffset = graphemes[endIdx].end
                    endIdx++
                }
                tokens += Token(
                    text = combinedText,
                    charStart = g.start,
                    charEnd = endOffset,
                    weight = 1.0 + trailingPunctuationWeight(combinedText.trimEnd()),
                )
                i = endIdx
            } else {
                // Spaced scripts (Latin, Cyrillic, Arabic, etc.): consume non-whitespace run + trailing whitespace.
                val startOffset = g.start
                val sb = StringBuilder()
                var endOffset = g.end

                // Leading whitespace (if line starts with space) attaches to the first word token.
                while (i < graphemes.size && isWhitespaceGrapheme(graphemes[i].text)) {
                    sb.append(graphemes[i].text)
                    endOffset = graphemes[i].end
                    i++
                }
                while (i < graphemes.size && !isWhitespaceGrapheme(graphemes[i].text) &&
                    !isNonSpacedScript(codePointAt(graphemes[i].text, 0))
                ) {
                    sb.append(graphemes[i].text)
                    endOffset = graphemes[i].end
                    i++
                }
                while (i < graphemes.size && isWhitespaceGrapheme(graphemes[i].text)) {
                    sb.append(graphemes[i].text)
                    endOffset = graphemes[i].end
                    i++
                }

                val tokenText = sb.toString()
                if (tokenText.isNotEmpty()) {
                    tokens += Token(
                        text = tokenText,
                        charStart = startOffset,
                        charEnd = endOffset,
                        weight = estimateWordWeight(tokenText),
                    )
                }
            }
        }
        return tokens
    }

    fun countSyllables(lineText: String): Int {
        if (lineText.isBlank()) return 0
        val tokens = tokenize(lineText)
        if (tokens.isEmpty()) return 0
        return tokens.sumOf { token ->
            val trimmed = token.text.trim()
            if (trimmed.isEmpty()) 0 else estimateVowelClusters(trimmed).coerceAtLeast(1)
        }.coerceAtLeast(1)
    }

    internal data class GraphemeSlice(val text: String, val start: Int, val end: Int)

    internal fun splitGraphemes(text: String): List<GraphemeSlice> {
        val out = mutableListOf<GraphemeSlice>()
        var i = 0
        val n = text.length
        while (i < n) {
            val start = i
            var cp = codePointAt(text, i)
            i += charCount(cp)

            var prevWasRegional = isRegionalIndicator(cp)
            while (i < n) {
                val nextCp = codePointAt(text, i)
                val nextLen = charCount(nextCp)

                // ZWJ joins the following grapheme into the current cluster.
                if (cp == 0x200D) {
                    i += nextLen
                    cp = nextCp
                    prevWasRegional = false
                    continue
                }
                if (nextCp == 0x200D) {
                    i += nextLen
                    cp = nextCp
                    prevWasRegional = false
                    continue
                }
                // Combining marks, variation selectors, skin-tone modifiers.
                if (isExtendingCodePoint(nextCp)) {
                    i += nextLen
                    cp = nextCp
                    continue
                }
                // Regional indicator pairs (flags).
                if (prevWasRegional && isRegionalIndicator(nextCp)) {
                    i += nextLen
                    prevWasRegional = false
                    cp = nextCp
                    continue
                }
                break
            }
            out += GraphemeSlice(text.substring(start, i), start, i)
        }
        return out
    }

    private fun estimateWordWeight(tokenText: String): Double {
        val trimmed = tokenText.trim()
        if (trimmed.isEmpty()) return 1.0
        val syllables = estimateVowelClusters(trimmed).coerceAtLeast(1)
        return syllables.toDouble() + trailingPunctuationWeight(trimmed)
    }

    private fun estimateVowelClusters(word: String): Int {
        var clusters = 0
        var inVowel = false
        for (ch in word) {
            val isV = ch in "aeiouyAEIOUYáéíóúýàèìòùäëïöüâêîôûãõ" || isNonSpacedScript(ch.code)
            if (isV && !inVowel) {
                clusters++
                inVowel = true
            } else if (!isV) {
                inVowel = false
            }
        }
        return clusters
    }

    private fun trailingPunctuationWeight(trimmed: String): Double {
        val last = trimmed.lastOrNull() ?: return 0.0
        return when (last) {
            ',', ';', ':', '、', '，' -> 0.35
            '.', '!', '?', '—', '–', '。', '！', '？' -> 0.60
            else -> 0.0
        }
    }

    private fun isWhitespaceGrapheme(g: String): Boolean = g.all { it.isWhitespace() }

    private fun isNonSpacedScript(cp: Int): Boolean =
        cp in 0x3040..0x309F || // Hiragana
            cp in 0x30A0..0x30FF || // Katakana
            cp in 0x3400..0x4DBF || // CJK Ext A
            cp in 0x4E00..0x9FFF || // CJK Unified
            cp in 0xAC00..0xD7AF || // Hangul Syllables
            cp in 0x0E00..0x0E7F || // Thai
            cp in 0x20000..0x2A6DF // CJK Ext B

    private fun isSmallKana(cp: Int): Boolean =
        cp == 0x3041 || cp == 0x3043 || cp == 0x3045 || cp == 0x3047 || cp == 0x3049 ||
            cp == 0x3063 || cp == 0x3083 || cp == 0x3085 || cp == 0x3087 || cp == 0x308E ||
            cp == 0x30A1 || cp == 0x30A3 || cp == 0x30A5 || cp == 0x30A7 || cp == 0x30A9 ||
            cp == 0x30C3 || cp == 0x30E3 || cp == 0x30E5 || cp == 0x30E7 || cp == 0x30EE ||
            cp == 0x30FC

    private fun isRegionalIndicator(cp: Int): Boolean = cp in 0x1F1E6..0x1F1FF

    private fun isExtendingCodePoint(cp: Int): Boolean =
        cp in 0x0300..0x036F || // Combining Diacritical Marks
            cp in 0x0483..0x0489 ||
            cp in 0x0591..0x05BD ||
            cp in 0x0610..0x061A || cp in 0x064B..0x065F || cp == 0x0670 || // Arabic marks
            cp in 0x0900..0x0903 || cp in 0x093A..0x094F || cp in 0x0962..0x0963 || // Devanagari matras
            cp in 0xFE00..0xFE0F || // Variation Selectors
            cp in 0xE0100..0xE01EF || // Variation Selectors Supplement
            cp in 0x1F3FB..0x1F3FF // Emoji skin tone modifiers

    private fun codePointAt(text: String, index: Int): Int {
        val c1 = text[index]
        if (c1.isHighSurrogate() && index + 1 < text.length) {
            val c2 = text[index + 1]
            if (c2.isLowSurrogate()) {
                return 0x10000 + ((c1.code - 0xD800) shl 10) + (c2.code - 0xDC00)
            }
        }
        return c1.code
    }

    private fun charCount(cp: Int): Int = if (cp >= 0x10000) 2 else 1
}
