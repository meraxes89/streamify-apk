package com.streamify.lyrics.slyr

/**
 * High-performance SLYR Lyrics Bytecode Compiler.
 *
 * Staged IR pipeline:
 * 1. Parse ([LrcParser]) — lossless raw lines + provenance classification
 * 2. Cadence estimation ([TrackCadenceEstimator]) — median ms/syllable baseline
 * 3. Word synthesis ([SlyrWordTimingSynthesizer]) — only on [TimingProvenance.LINE_SYNCED] lines
 * 4. Bytecode emission — monotonic, boundary-clamped [LyricsData] stamped with [SYNTHESIS_ALGO_VERSION]
 */
object SlyrBytecodeCompiler {

    const val SYNTHESIS_ALGO_VERSION: Int = 1

    fun compile(
        lrcContent: String,
        synthesizeMissingWordTimings: Boolean = true,
        trackDurationMs: Long? = null,
        config: SynthesisConfig = SynthesisConfig(),
    ): LyricsData {
        val parsed = LrcParser.parse(lrcContent)
        if (!parsed.isSynced || parsed.lines.isEmpty()) {
            return LyricsData(
                lines = parsed.lines,
                isSynced = false,
                globalOffsetMs = 0L,
                algoVersion = SYNTHESIS_ALGO_VERSION,
            )
        }

        val sortedLines = parsed.lines.toMutableList()
        val trackMsPerSyllable = if (synthesizeMissingWordTimings) {
            TrackCadenceEstimator.estimateMsPerSyllable(sortedLines, config)
        } else {
            config.defaultMsPerSyllable
        }

        for (i in sortedLines.indices) {
            val cur = sortedLines[i]
            val nextStrictTime = TrackCadenceEstimator.nextStrictlyGreaterTime(sortedLines, i)
            val fallbackEnd = nextStrictTime ?: (
                trackDurationMs?.takeIf { it > cur.timeMs } ?: (cur.timeMs + 4000L)
                )
            val lineDuration = (fallbackEnd - cur.timeMs).coerceAtLeast(500L)

            if (cur.provenance == TimingProvenance.NATIVE_RICHSYNC && cur.syllables.isNotEmpty()) {
                // Never overwrite ground-truth ELRC; only clamp last syllable against next line start.
                val clampLimit = nextStrictTime ?: fallbackEnd
                val lastIdx = cur.syllables.lastIndex
                val boundedSyllables = cur.syllables.mapIndexed { idx, syl ->
                    if (idx == lastIdx && syl.endMs > clampLimit) {
                        syl.copy(endMs = clampLimit.coerceAtLeast(syl.startMs))
                    } else {
                        syl
                    }
                }
                sortedLines[i] = cur.copy(
                    durationMs = lineDuration,
                    endTimeMs = fallbackEnd,
                    syllables = boundedSyllables,
                    provenance = TimingProvenance.NATIVE_RICHSYNC,
                )
            } else if (synthesizeMissingWordTimings && cur.provenance == TimingProvenance.LINE_SYNCED) {
                val synthesized = SlyrWordTimingSynthesizer.synthesizeLine(
                    lineText = cur.text,
                    lineStartMs = cur.timeMs,
                    nextLineStartMs = nextStrictTime,
                    trackMsPerSyllable = trackMsPerSyllable,
                    config = config,
                    trackDurationMs = trackDurationMs,
                )
                val provenance = if (synthesized.isNotEmpty()) {
                    TimingProvenance.SYNTHESIZED_WORD
                } else {
                    TimingProvenance.LINE_SYNCED
                }
                sortedLines[i] = cur.copy(
                    durationMs = lineDuration,
                    endTimeMs = fallbackEnd,
                    syllables = synthesized,
                    provenance = provenance,
                )
            } else {
                sortedLines[i] = cur.copy(
                    durationMs = lineDuration,
                    endTimeMs = fallbackEnd,
                )
            }
        }

        return LyricsData(
            lines = sortedLines,
            isSynced = true,
            globalOffsetMs = parsed.globalOffsetMs,
            algoVersion = SYNTHESIS_ALGO_VERSION,
        )
    }
}
