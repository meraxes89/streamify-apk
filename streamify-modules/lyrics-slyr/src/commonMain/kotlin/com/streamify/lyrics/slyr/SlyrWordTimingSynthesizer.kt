package com.streamify.lyrics.slyr

import kotlin.math.roundToLong

/**
 * Pure, stateless word-timing synthesizer for [TimingProvenance.LINE_SYNCED] lines.
 *
 * Uses prefix-sum quantization, dynamic token floors, singing-window capping,
 * and script-aware grapheme tokenization so synthesized word timings remain
 * monotonic, bounded, and losslessly reconstructible.
 */
object SlyrWordTimingSynthesizer : WordTimingSynthesizer {

    override fun synthesizeLine(
        lineText: String,
        lineStartMs: Long,
        nextLineStartMs: Long?,
        trackMsPerSyllable: Long,
        config: SynthesisConfig,
        trackDurationMs: Long?,
    ): List<Syllable> {
        if (TrackCadenceEstimator.isInstrumentalOrNonVocal(lineText)) {
            return emptyList()
        }

        val tokens = GraphemeTokenizer.tokenize(lineText)
        if (tokens.isEmpty()) return emptyList()

        val syllableCount = GraphemeTokenizer.countSyllables(lineText).coerceAtLeast(1)
        val estimatedVocalMs = (
            syllableCount * trackMsPerSyllable +
                tokens.size * config.wordBoundaryMs
            ).coerceIn(config.minVocalWindowMs, config.maxVocalWindowMs)

        val maxAllowedSpan = when {
            nextLineStartMs != null && nextLineStartMs > lineStartMs -> {
                val rawGap = nextLineStartMs - lineStartMs
                if (rawGap > config.tailBreathThresholdMs) {
                    (rawGap - config.tailBreathMs).coerceAtLeast(1L)
                } else {
                    rawGap
                }
            }
            trackDurationMs != null && trackDurationMs > lineStartMs -> {
                (trackDurationMs - lineStartMs).coerceAtLeast(1L)
            }
            else -> estimatedVocalMs
        }

        val activeSpanMs = minOf(maxAllowedSpan, estimatedVocalMs).coerceAtLeast(1L)
        val totalWeight = tokens.sumOf { it.weight }.coerceAtLeast(1.0)

        // Prefix-sum quantization avoids cumulative rounding drift.
        val rawStarts = LongArray(tokens.size + 1)
        rawStarts[0] = lineStartMs
        var cumWeight = 0.0
        for (i in tokens.indices) {
            cumWeight += tokens[i].weight
            val offset = ((activeSpanMs.toDouble() * cumWeight) / totalWeight).roundToLong()
            rawStarts[i + 1] = lineStartMs + offset.coerceIn(0L, activeSpanMs)
        }
        rawStarts[tokens.size] = lineStartMs + activeSpanMs

        // Dynamic floor guarantees dense lines never overflow activeSpanMs.
        val effectiveFloor = minOf(config.minTokenFloorMs, activeSpanMs / tokens.size.toLong()).coerceAtLeast(0L)
        if (effectiveFloor > 0L) {
            for (i in 1..tokens.size) {
                val minAllowed = rawStarts[i - 1] + effectiveFloor
                if (rawStarts[i] < minAllowed) {
                    rawStarts[i] = minAllowed
                }
            }
            val endLimit = lineStartMs + activeSpanMs
            if (rawStarts[tokens.size] > endLimit) {
                rawStarts[tokens.size] = endLimit
                for (i in (tokens.size - 1) downTo 1) {
                    val maxAllowed = rawStarts[i + 1] - effectiveFloor
                    if (rawStarts[i] > maxAllowed) {
                        rawStarts[i] = maxAllowed.coerceAtLeast(lineStartMs)
                    }
                }
            }
        } else {
            // Ensure non-decreasing boundaries even on ultra-short (<1ms/token) spans.
            for (i in 1..tokens.size) {
                if (rawStarts[i] < rawStarts[i - 1]) {
                    rawStarts[i] = rawStarts[i - 1]
                }
            }
        }

        return tokens.mapIndexed { idx, token ->
            val start = rawStarts[idx]
            val end = rawStarts[idx + 1].coerceAtLeast(start)
            Syllable(
                text = token.text,
                startMs = start,
                endMs = end,
                charStart = token.charStart,
                charEnd = token.charEnd,
            )
        }
    }
}
