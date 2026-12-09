package com.maxrave.simpmusic.data.lyrics

/**
 * QQ/QRC and NetEase/YRC karaoke lyrics: `[lineStart,lineDuration]` rows whose
 * body stamps each syllable either before it — `(start,duration,0)word` — or
 * after it — `word(start,duration,0)`. Which form a payload uses is told by
 * which parses more text. Syllables glue into words the usual way: by the
 * spaces they were written with (see [wordsFromRuns]).
 */
internal object KaraokeLrc {
    private val LINE = Regex("""^\[(\d{1,8}),(\d{1,8})](.*)$""")
    private val PREFIX_WORD = Regex("""\((\d{1,8}),(\d{1,8})(?:,\d{1,8})?\)([^()]*)""")
    private val SUFFIX_WORD = Regex("""([^()]*)\((\d{1,8}),(\d{1,8})(?:,\d{1,8})?\)""")
    private val WORD_TIME = Regex("""\(\d{1,8},\d{1,8}(?:,\d{1,8})?\)""")
    private val CONTENT = Regex("""LyricContent\s*=\s*"([^"]*)\"""", RegexOption.IGNORE_CASE)

    fun looksLike(raw: String): Boolean =
        lyricContent(raw).lineSequence().any { line ->
            LINE.matchEntire(line.trim())?.groupValues?.get(3)?.let {
                PREFIX_WORD.containsMatchIn(it) || SUFFIX_WORD.containsMatchIn(it)
            } == true
        }

    fun parse(raw: String): List<LyricLine> {
        val rows =
            lyricContent(raw)
                .lineSequence()
                .mapNotNull { source ->
                    val match = LINE.matchEntire(source.trim()) ?: return@mapNotNull null
                    val lineStart = match.groupValues[1].toLong()
                    val lineDuration = match.groupValues[2].toLong()
                    val body = match.groupValues[3]
                    val prefixed =
                        wordsFromRuns(
                            PREFIX_WORD
                                .findAll(body)
                                .map { word ->
                                    timedRun(word.groupValues[3], word.groupValues[1], word.groupValues[2])
                                }.toList(),
                        )
                    val suffixed =
                        wordsFromRuns(
                            SUFFIX_WORD
                                .findAll(body)
                                .map { word ->
                                    timedRun(word.groupValues[1], word.groupValues[2], word.groupValues[3])
                                }.toList(),
                        )
                    val words = if (prefixed.sumOf { it.text.length } >= suffixed.sumOf { it.text.length }) prefixed else suffixed
                    if (words.isEmpty()) return@mapNotNull null
                    LyricLine(
                        timeMs = minOf(lineStart, words.first().startMs),
                        text = EnhancedLrc.decodeEntities(body.replace(WORD_TIME, "")).trim(),
                        words = words,
                        sungUntilMs = (lineStart + lineDuration).takeIf { lineDuration > 0 },
                    )
                }.filter { it.text.isNotEmpty() }
                .sortedBy { it.timeMs }
                .toList()
        return rows.withInstrumentalGaps()
    }

    private fun timedRun(
        text: String,
        start: String,
        duration: String,
    ): TimedRun {
        val startMs = start.toLong()
        return TimedRun(startMs, startMs + duration.toLong(), EnhancedLrc.decodeEntities(text))
    }

    private fun lyricContent(raw: String): String =
        CONTENT
            .find(raw)
            ?.groupValues
            ?.get(1)
            ?.replace("&quot;", "\"")
            ?.replace("&apos;", "'")
            ?.replace("&lt;", "<")
            ?.replace("&gt;", ">")
            ?.replace("&amp;", "&") ?: raw
}