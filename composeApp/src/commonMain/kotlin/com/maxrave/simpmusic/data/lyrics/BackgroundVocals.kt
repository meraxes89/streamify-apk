package com.maxrave.simpmusic.data.lyrics

/**
 * Splits a trailing bracketed answering vocal out of each line and hangs it
 * underneath as [LyricLine.background].
 *
 * Only Apple's TTML marks backing spans structurally (read by the TTML
 * parser, which leaves those lines alone here). Every other provider writes
 * the backing vocal into the line as a trailing bracket — "I'm here (I'm
 * here)" — sung over the following lines, so as part of the lead it is cut
 * off mid-phrase. Split out, it keeps its own timings below the lead. The
 * parentheses stay on the text: they are what the provider published, and a
 * smaller line under the lead already says "this is the answer".
 */
internal fun List<LyricLine>.withBackgroundVocals(): List<LyricLine> = map { it.splitTrailingBracket() }

private fun LyricLine.splitTrailingBracket(): LyricLine {
    if (background != null || isGap) return this

    val open = bracketStart(text) ?: return this
    val lead = text.substring(0, open).trimEnd()
    val backing = text.substring(open).trim()
    if (lead.isEmpty() || backing.none { it.isLetterOrDigit() }) return this

    if (words.isEmpty()) {
        // Line-synced: no timing to divide, so both halves share the stamp
        // (and the stated end, which is the line's end either way).
        return copy(
            text = lead,
            background = LyricLine(timeMs, backing, sungUntilMs = sungUntilMs),
        )
    }

    // Word texts join with single spaces in every word-synced parser here, so
    // the bracket's offset is a word boundary — unless it opens mid-word
    // ("wait(ing)"), in which case there is nothing to hand the backing line.
    val split = words.indexOfFirstStartingAt(open) ?: return this
    if (split <= 0) return this

    val backingWords = words.drop(split)
    return copy(
        text = lead,
        words = words.take(split),
        background =
            LyricLine(
                timeMs = backingWords.first().startMs,
                text = backing,
                words = backingWords,
            ),
    )
}

private fun List<LyricWord>.indexOfFirstStartingAt(offset: Int): Int? {
    var at = 0
    forEachIndexed { index, word ->
        if (at == offset) return index
        if (at > offset) return null
        at += word.text.length + 1
    }
    return null
}

/**
 * Where the bracket closing the line opens, walking back with depth so a
 * nested pair doesn't split at the inner one. A wholly bracketed line is its
 * own backing line already and is left alone.
 */
private fun bracketStart(text: String): Int? {
    if (!text.endsWith(')')) return null
    var depth = 0
    for (index in text.indices.reversed()) {
        when (text[index]) {
            ')' -> {
                depth++
            }
            '(' -> {
                depth--
                if (depth == 0) return index.takeIf { it > 0 }
            }
        }
    }
    return null
}