package com.streamify.lyrics.slyr

/**
 * Pass-1 zero-ML cadence estimator over line-synced LRC lines.
 *
 * Derives a track-specific `msPerSyllable` baseline from non-instrumental lines
 * whose inter-line gaps fall in `[1200ms, 7000ms]` (median of at least 6 samples),
 * clamped to `[config.minMsPerSyllable, config.maxMsPerSyllable]`.
 */
object TrackCadenceEstimator {

    private const val MIN_GAP_MS = 1200L
    private const val MAX_GAP_MS = 7000L
    private const val MIN_SAMPLE_LINES = 6

    private val bracketedCueRegex = Regex("""^[\[(].*[\])]$""")
    private val instrumentalWordsRegex = Regex(
        """^(instrumental|music|guitar\s+solo|piano\s+solo|sax\s+solo|drum\s+solo|interlude|intro|outro)$""",
        RegexOption.IGNORE_CASE,
    )

    fun isInstrumentalOrNonVocal(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.none { it.isLetterOrDigit() }) return true
        if (bracketedCueRegex.matches(trimmed)) return true
        if (instrumentalWordsRegex.matches(trimmed)) return true
        return false
    }

    /**
     * Resolves the next strictly greater timestamp in [lines] starting after [index],
     * skipping duplicate timestamps (e.g. bilingual translation / backing-vocal lines).
     */
    fun nextStrictlyGreaterTime(lines: List<LyricsLine>, index: Int): Long? {
        val currentMs = lines[index].timeMs
        for (j in (index + 1) until lines.size) {
            if (lines[j].timeMs > currentMs) {
                return lines[j].timeMs
            }
        }
        return null
    }

    fun estimateMsPerSyllable(
        lines: List<LyricsLine>,
        config: SynthesisConfig = SynthesisConfig(),
    ): Long {
        val samples = mutableListOf<Long>()
        for (i in lines.indices) {
            val line = lines[i]
            if (isInstrumentalOrNonVocal(line.text)) continue
            val nextMs = nextStrictlyGreaterTime(lines, i) ?: continue
            val gap = nextMs - line.timeMs
            if (gap !in MIN_GAP_MS..MAX_GAP_MS) continue

            val syllableCount = GraphemeTokenizer.countSyllables(line.text)
            if (syllableCount <= 0) continue
            samples += (gap / syllableCount)
        }

        if (samples.size < MIN_SAMPLE_LINES) {
            return config.defaultMsPerSyllable
        }

        samples.sort()
        val median = if (samples.size % 2 == 1) {
            samples[samples.size / 2]
        } else {
            (samples[samples.size / 2 - 1] + samples[samples.size / 2]) / 2L
        }
        return median.coerceIn(config.minMsPerSyllable, config.maxMsPerSyllable)
    }
}
