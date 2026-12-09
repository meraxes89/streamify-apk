package com.maxrave.simpmusic.data.lyrics

/**
 * Enhanced ("A2") LRC: a normal `[mm:ss.xx]` line stamp with a `<mm:ss.xx>`
 * stamp in front of each word. Only starts are written down, so each word
 * runs until the next one begins, and the last word to the next line — or a
 * short tail when there is no next line, so its sweep still runs.
 */
internal object EnhancedLrc {
    private val LINE = Regex("""^\[(\d{1,3}):(\d{2})[.:](\d{2,3})](.*)$""")
    private val WORD = Regex("""<(\d{1,3}):(\d{2})[.:](\d{2,3})>([^<]*)""")

    /** Empty when [lrc] carries no word stamps — the caller falls back to plain LRC. */
    fun parse(lrc: String): List<LyricLine> {
        val rows =
            lrc
                .lineSequence()
                .mapNotNull { line -> LINE.matchEntire(line.trim()) }
                .map { match ->
                    Row(
                        timeMs = stamp(match.groupValues[1], match.groupValues[2], match.groupValues[3]),
                        words = WORD.findAll(match.groupValues[4]).toList(),
                        plain = match.groupValues[4].trim(),
                    )
                }.sortedBy { it.timeMs }
                .toList()
        if (rows.none { it.words.isNotEmpty() }) return emptyList()

        return rows
            .mapIndexedNotNull { index, row ->
                if (row.words.isEmpty()) {
                    val text = decodeEntities(row.plain)
                    return@mapIndexedNotNull if (text.isEmpty()) null else LyricLine(row.timeMs, text)
                }
                val lineEnd = rows.getOrNull(index + 1)?.timeMs ?: (stamp(row.words.last()) + TAIL_MS)
                // Kept as written, spacing and all: a run with no space after it
                // is a syllable of a word that carries on into the next one.
                val runs =
                    row.words.mapIndexed { wordIndex, match ->
                        val wordStart = stamp(match)
                        val wordEnd = row.words.getOrNull(wordIndex + 1)?.let { stamp(it) } ?: lineEnd
                        TimedRun(wordStart, wordEnd, decodeEntities(match.groupValues[4]))
                    }
                val words = wordsFromRuns(runs)
                if (words.isEmpty()) return@mapIndexedNotNull null
                LyricLine(
                    timeMs = minOf(row.timeMs, words.first().startMs),
                    text = words.joinToString(" ") { it.text },
                    words = words,
                )
            }.withInstrumentalGaps()
    }

    private class Row(
        val timeMs: Long,
        val words: List<MatchResult>,
        val plain: String,
    )

    private fun stamp(match: MatchResult): Long = stamp(match.groupValues[1], match.groupValues[2], match.groupValues[3])

    private fun stamp(
        minutes: String,
        seconds: String,
        fraction: String,
    ): Long {
        // Two digits mean centiseconds, three mean milliseconds.
        val fractionMs = if (fraction.length == 3) fraction.toLong() else fraction.toLong() * 10
        return minutes.toLong() * 60_000 + seconds.toLong() * 1_000 + fractionMs
    }

    /**
     * Decodes the HTML entities some providers serve their lyrics escaped as
     * (an apostrophe arriving as `&#x27;` would otherwise be sung literally).
     * `&amp;` is decoded last so `&amp;#x27;` doesn't decode twice.
     */
    fun decodeEntities(text: String): String {
        if ('&' !in text) return text
        return text
            .replace(HEX_ENTITY) { codePoint(it, 16) }
            .replace(DEC_ENTITY) { codePoint(it, 10) }
            .replace("&apos;", "'")
            .replace("&quot;", "\"")
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
    }

    private fun codePoint(
        match: MatchResult,
        radix: Int,
    ): String {
        val value = match.groupValues[1].toIntOrNull(radix) ?: return match.value
        return encodeCodePoint(value) ?: match.value
    }

    /** The UTF-16 form of a code point, or null when it names no character. */
    internal fun encodeCodePoint(value: Int): String? =
        when {
            value in 0..0xFFFF -> {
                value.toChar().toString()
            }
            value in 0x10000..0x10FFFF -> {
                val offset = value - 0x10000
                charArrayOf((0xD800 + (offset shr 10)).toChar(), (0xDC00 + (offset and 0x3FF)).toChar()).concatToString()
            }
            else -> {
                null
            }
        }

    private val HEX_ENTITY = Regex("&#x([0-9a-fA-F]+);")
    private val DEC_ENTITY = Regex("&#(\\d+);")

    private const val TAIL_MS = 800L
}