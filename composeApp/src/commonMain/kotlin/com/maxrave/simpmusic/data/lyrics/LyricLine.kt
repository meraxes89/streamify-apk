package com.maxrave.simpmusic.data.lyrics

/**
 * One word of a line, sung over `[startMs, endMs]`.
 *
 * Word-timed sources split long words into syllables, but the word stays the
 * unit a line is laid out in — so a word carries its syllables' own timings
 * with it for the sweep to follow ("e" clipped, "nough" held) while its span
 * is first-syllable-start to last-syllable-end.
 */
data class LyricWord(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val syllables: List<LyricSyllable> = emptyList(),
) {
    /** How many of [text]'s characters have been sung at [positionMs], as a fraction count. */
    fun charsSungAt(positionMs: Long): Float {
        if (positionMs <= startMs) return 0f
        if (positionMs >= endMs) return text.length.toFloat()
        if (syllables.isEmpty()) {
            val span = (endMs - startMs).coerceAtLeast(1L)
            return (positionMs - startMs).toFloat() / span * text.length
        }
        for (syllable in syllables) {
            if (positionMs < syllable.startMs) return syllable.startChar.toFloat()
            if (positionMs < syllable.endMs) {
                val span = (syllable.endMs - syllable.startMs).coerceAtLeast(1L)
                val through = (positionMs - syllable.startMs).toFloat() / span
                return syllable.startChar + through * (syllable.endChar - syllable.startChar)
            }
        }
        return text.length.toFloat()
    }
}

/**
 * One separately timed piece of a [LyricWord]: characters `[startChar, endChar)`
 * of the word's text, sung from [startMs] to [endMs].
 */
data class LyricSyllable(
    val startMs: Long,
    val endMs: Long,
    val startChar: Int,
    val endChar: Int,
) {
    companion object {
        /**
         * Tidies syllables as a parser collected them into what [LyricWord.charsSungAt]
         * expects: in order, covering the whole [length]-character word with no
         * gaps or overlaps. Fewer than two usable pieces collapses to empty —
         * one syllable is just the word.
         */
        fun normalized(
            parts: List<LyricSyllable>,
            length: Int,
        ): List<LyricSyllable> {
            val usable =
                parts
                    .filter { it.endChar > it.startChar && it.startChar < length }
                    .sortedBy { it.startChar }
            if (usable.size < 2) return emptyList()
            return usable.mapIndexed { index, part ->
                LyricSyllable(
                    startMs = part.startMs,
                    endMs = maxOf(part.startMs, part.endMs),
                    startChar = if (index == 0) 0 else part.startChar,
                    endChar = usable.getOrNull(index + 1)?.startChar ?: length,
                )
            }
        }
    }
}

/** Which side a line is sung from in a duet layout; [Start] is the single-voice default. */
enum class LyricAlignment { Start, End }

/**
 * One synced line. A blank [text] marks an instrumental stretch.
 *
 * [words] is populated only by word-timed providers. [background] is the
 * answering vocal sung over this line — never nested (its own is always null).
 */
data class LyricLine(
    val timeMs: Long,
    val text: String,
    val words: List<LyricWord> = emptyList(),
    val sungUntilMs: Long? = null,
    val background: LyricLine? = null,
    val alignment: LyricAlignment = LyricAlignment.Start,
) {
    val isGap: Boolean get() = text.isEmpty()

    val isWordSynced: Boolean get() = words.isNotEmpty()

    /**
     * Whether anything told us when this line's singing stops: word timings,
     * or a provider-stated end. The distance to the next line's stamp is not
     * evidence — it is this line's own slot, however long it is sung over.
     */
    val hasKnownEnd: Boolean get() = words.isNotEmpty() || sungUntilMs != null

    /** When the last word finishes, counting the answering vocal; [timeMs] when nothing did. */
    val endMs: Long
        get() {
            val lead = words.lastOrNull()?.endMs ?: sungUntilMs ?: timeMs
            return maxOf(lead, background?.endMs ?: lead)
        }

    /** Where each of [words] sits in [text], walked from the previous word's end. */
    val wordSpans: List<IntRange> by lazy(LazyThreadSafetyMode.NONE) {
        var offset = 0
        words.map { word ->
            val start = text.indexOf(word.text, offset).takeIf { it >= 0 } ?: offset
            val end = start + word.text.length
            offset = end
            start until end
        }
    }

    /**
     * How far through the line the singing has got at [positionMs], as a
     * fractional character index into [text]. Within a word it follows that
     * word's own span; whitespace between words fills over the pause before
     * the next word rather than jumping ahead of it.
     */
    fun revealedChars(positionMs: Long): Float {
        if (words.isEmpty()) return if (positionMs >= timeMs) text.length.toFloat() else 0f
        var offset = 0
        words.forEachIndexed { index, word ->
            val start = text.indexOf(word.text, offset).takeIf { it >= 0 } ?: offset
            val end = start + word.text.length
            if (positionMs < word.startMs) return start.toFloat()
            if (positionMs < word.endMs) return start + word.charsSungAt(positionMs)
            val next = words.getOrNull(index + 1)
            if (next != null && positionMs < next.startMs) {
                val gapStart = text.indexOf(next.text, end).takeIf { it >= 0 } ?: end
                val pause = (next.startMs - word.endMs).coerceAtLeast(1L)
                val through = (positionMs - word.endMs).toFloat() / pause
                return end + through * (gapStart - end)
            }
            offset = end
        }
        return text.length.toFloat()
    }
}