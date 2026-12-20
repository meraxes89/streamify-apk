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

/**
 * One row of an LRC file, with the `[bg:…]` rows written under it.
 *
 * BetterLyrics and LRC files exported from TTML place the backing vocal on its
 * own `[bg:…]` row immediately beneath its lead line, optionally word-timed.
 */
internal class LrcRow(
    val line: String,
) {
    val backgrounds = ArrayList<String>()
}

/**
 * Groups [lrc] rows by attaching each `[bg:…]` row to the last row before it
 * that [isLead] accepts. A `[bg:…]` row before any lead row is dropped.
 */
internal fun lrcRows(
    lrc: String,
    isLead: (String) -> Boolean,
): List<LrcRow> {
    val rows = ArrayList<LrcRow>()
    var lead: LrcRow? = null
    for (line in lrc.lineSequence()) {
        val body = BACKGROUND_TAG.matchEntire(line)?.groupValues?.get(1)
        if (body != null) {
            lead?.backgrounds?.add(body)
            continue
        }
        val row = LrcRow(line)
        rows += row
        if (isLead(line)) lead = row
    }
    return rows
}

/**
 * Attaches `[bg:…]` row bodies as this line's [LyricLine.background], merging
 * multiple `[bg:…]` rows under one lead into a single backing line.
 */
internal fun LyricLine.withBackgroundRows(bodies: List<String>): LyricLine =
    bodies.fold(this) { line, body ->
        val backing = LrcLibLyrics.backgroundLine(body, line.timeMs) ?: return@fold line
        val merged =
            line.background?.let { earlier ->
                LyricLine(
                    timeMs = minOf(earlier.timeMs, backing.timeMs),
                    text = earlier.text + " " + backing.text,
                    words =
                        if (earlier.isWordSynced && backing.isWordSynced) {
                            earlier.words + backing.words
                        } else {
                            emptyList()
                        },
                )
            } ?: backing
        line.copy(background = merged)
    }

/** Strips the surrounding parentheses a split backing vocal keeps from its source line. */
internal fun LyricLine.withoutBracketPunctuation(): LyricLine {
    val strippedText = displayText
    if (strippedText == text && '(' !in text && ')' !in text) return this
    val newWords =
        words
            .mapIndexed { wordIndex, word ->
                var wordText = word.text
                if (wordIndex == 0) wordText = wordText.removePrefix("(")
                if (wordIndex == words.lastIndex) wordText = wordText.removeSuffix(")")
                if (wordText == word.text) word else word.copy(text = wordText)
            }.filter { it.text.isNotEmpty() }
    return copy(text = strippedText, words = newWords)
}

private val BACKGROUND_TAG = Regex("""^\s*\[bg:(.*)]\s*$""", RegexOption.IGNORE_CASE)