package com.maxrave.simpmusic.ui.component

import com.maxrave.domain.data.model.metadata.Line
import com.maxrave.simpmusic.extension.ParsedRichSyncLine
import com.maxrave.simpmusic.extension.WordTiming
import com.streamify.lyrics.slyr.LyricsLine
import com.streamify.lyrics.slyr.SlyrWordTimingSynthesizer
import com.streamify.lyrics.slyr.SynthesisConfig
import com.streamify.lyrics.slyr.TimingProvenance
import com.streamify.lyrics.slyr.TrackCadenceEstimator

/**
 * Maps SLYR-synthesized word timings for `LINE_SYNCED` sheets into [ParsedRichSyncLine]
 * UI state while leaving `RICH_SYNCED` sheets untouched.
 */
internal object LyricsUiMapper {

    fun synthesizeLineSyncedSheet(
        lines: List<Line>,
        trackDurationMs: Long? = null,
        config: SynthesisConfig = SynthesisConfig(),
    ): List<ParsedRichSyncLine?> {
        if (lines.isEmpty()) return emptyList()

        val slyrLines = lines.map { line ->
            LyricsLine(
                timeMs = line.startTimeMs.toLongOrNull() ?: 0L,
                endTimeMs = line.endTimeMs.toLongOrNull(),
                text = line.words,
                provenance = TimingProvenance.LINE_SYNCED,
            )
        }
        val trackMsPerSyllable = TrackCadenceEstimator.estimateMsPerSyllable(slyrLines, config)

        return slyrLines.mapIndexed { index, slyrLine ->
            val nextStrictTime = TrackCadenceEstimator.nextStrictlyGreaterTime(slyrLines, index)
            val syllables = SlyrWordTimingSynthesizer.synthesizeLine(
                lineText = slyrLine.text,
                lineStartMs = slyrLine.timeMs,
                nextLineStartMs = nextStrictTime,
                trackMsPerSyllable = trackMsPerSyllable,
                config = config,
                trackDurationMs = trackDurationMs,
            )
            if (syllables.isEmpty()) {
                null
            } else {
                val wordTimings = syllables.mapNotNull { syl ->
                    val trimmed = syl.text.trim()
                    if (trimmed.isEmpty()) null else WordTiming(text = trimmed, startTimeMs = syl.startMs)
                }
                if (wordTimings.isEmpty()) {
                    null
                } else {
                    ParsedRichSyncLine(
                        words = wordTimings,
                        lineStartTimeMs = slyrLine.timeMs,
                        lineEndTimeMs = syllables.last().endMs.coerceAtLeast(slyrLine.timeMs + 1L),
                    )
                }
            }
        }
    }
}
