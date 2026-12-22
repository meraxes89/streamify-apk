package com.maxrave.simpmusic.data.lyrics

/**
 * One stamped run of text as a provider wrote it, spacing untouched: a word,
 * or one syllable of one. Whitespace around a run is the only thing saying
 * where one word stops and the next begins.
 */
internal class TimedRun(
    val startMs: Long,
    val endMs: Long,
    val raw: String,
)

/** The most any word may run to: the 100-minute, two-digit-minute world. */
internal const val MAX_WORD_TIME_MS = 100 * 60_000L

/**
 * The one word-timing invariant every word-producing parser (`KrcLyrics`,
 * `LyricsfileLyrics`, `Paxsenix`) runs its runs through before gluing them
 * into words — copied per-parser before, which is how one parser skipped a
 * bound the others kept.
 *
 * All or nothing: every run must start at or after [lineStartMs] and at 0,
 * last strictly longer than it starts, stay under [MAX_WORD_TIME_MS], and
 * never start before the run before it; when the line's own end is known
 * ([lineEndMs]), every run must finish inside it. A violation returns null:
 * the caller drops the words and keeps the line line-synced (its text still
 * sings in place), but a sweep that runs backwards or out of its line is
 * never emitted. Individual runs are not dropped because words must still
 * cover the line's text — half a line of words breaks the sweep too.
 */
internal fun validateWordRuns(
    lineStartMs: Long,
    lineEndMs: Long?,
    runs: List<TimedRun>,
): List<TimedRun>? {
    if (runs.isEmpty()) return null
    var previousStart = Long.MIN_VALUE
    for (run in runs) {
        if (run.startMs < 0L || run.startMs < lineStartMs) return null
        if (run.endMs <= run.startMs) return null
        if (run.endMs > MAX_WORD_TIME_MS) return null
        if (run.startMs < previousStart) return null
        previousStart = run.startMs
        if (lineEndMs != null && run.endMs > lineEndMs) return null
    }
    return runs
}

/**
 * Glues [runs] into words, each keeping its runs as [LyricSyllable]s.
 *
 * Adjacent runs with no whitespace between them belong to one word ("e" +
 * "nough"); a run ending or beginning with whitespace, or a blank run, ends
 * the word in hand. Two exceptions where a missing space says nothing:
 * scripts written without spaces (Han, kana, Thai) keep each run its own
 * word, and a line with no whitespace anywhere doesn't glue at all — unless
 * [spacingIsExplicit], where the caller rebuilt spacing from a flag of its
 * own and asks for it to be believed.
 */
internal fun wordsFromRuns(
    runs: List<TimedRun>,
    spacingIsExplicit: Boolean = false,
): List<LyricWord> {
    val glue = spacingIsExplicit || runs.any { run -> run.raw.any(Char::isWhitespace) }

    val words = ArrayList<LyricWord>()
    val current = StringBuilder()
    val parts = ArrayList<LyricSyllable>()
    var start = 0L
    var end = 0L

    fun flush() {
        if (current.isNotEmpty()) {
            val text = current.toString()
            words += LyricWord(start, maxOf(start, end), text, LyricSyllable.normalized(parts, text.length))
        }
        current.setLength(0)
        parts.clear()
    }

    for (run in runs) {
        val content = run.raw.trim()
        if (content.isEmpty()) {
            flush()
            continue
        }
        val joins =
            glue && current.isNotEmpty() && !run.raw.first().isWhitespace() &&
                !current.last().isUnspacedScript() && !content.first().isUnspacedScript()
        if (!joins) flush()
        if (current.isEmpty()) {
            start = run.startMs
            end = run.startMs
        }
        val from = current.length
        current.append(content)
        val runEnd = maxOf(run.startMs, run.endMs)
        parts += LyricSyllable(run.startMs, runEnd, from, current.length)
        end = maxOf(end, runEnd)
        if (!glue || run.raw.last().isWhitespace()) flush()
    }
    flush()
    return words
}

/** Scripts written without spaces between words. */
private fun Char.isUnspacedScript(): Boolean =
    this in '\u3400'..'\u9FFF' || // Han
        this in '\u3040'..'\u30FF' || // hiragana and katakana
        this in '\u3000'..'\u303F' || // CJK punctuation
        this in '\uFF00'..'\uFFEF' || // full-width forms
        this in '\u0E00'..'\u0E7F' // Thai