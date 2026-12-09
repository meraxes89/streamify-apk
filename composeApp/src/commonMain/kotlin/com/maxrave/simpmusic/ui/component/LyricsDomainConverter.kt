package com.maxrave.simpmusic.ui.component

import com.maxrave.domain.data.model.metadata.Lyrics
import com.maxrave.simpmusic.data.lyrics.LyricLine
import com.maxrave.simpmusic.data.lyrics.LyricWord
import com.maxrave.simpmusic.extension.parseRichSyncWords
import com.maxrave.simpmusic.ui.screen.player.content.stripRichSyncTimestamps

// Read-only migration bridge (#538 P3): the persisted/user/AI domain sheet
// becomes the panel's LyricLine render model. The ladder path bypasses this
// with its raw full-fidelity lines (alignment + nested background survive
// only there); everything converted here has already lost them upstream in
// LyricsMapper.toDomain, and this converter does not pretend otherwise —
// alignment is Start, flattened background vocals stay sibling lines.
//
// Word ends are inferred (next piece start, else the line end, else the
// previous piece's pace, else +500ms) mirroring the retired AnimatedWord
// estimation. LINE_SYNCED sheets keep their SLYR-synthesized word timings
// via LyricsUiMapper, so line-synced sources retain a word sweep.

/** Silence after the last lit word at which an instrumental dots row takes over. */
private const val INTERLUDE_GAP_MS = 3_000L
private const val FALLBACK_WORD_MS = 500L

internal fun Lyrics.toLyricLines(trackDurationMs: Long?): List<LyricLine> {
    val domainLines = lines.orEmpty()
    if (domainLines.isEmpty()) return emptyList()

    val synthesized =
        if (syncType == "LINE_SYNCED") {
            LyricsUiMapper.synthesizeLineSyncedSheet(domainLines, trackDurationMs)
        } else {
            null
        }

    val out = ArrayList<LyricLine>(domainLines.size + 2)
    domainLines.forEachIndexed { index, line ->
        val startMs = line.startTimeMs.toLongOrNull() ?: 0L
        val endGiven = line.endTimeMs.toLongOrNull()
        val parsed =
            when {
                syncType == "RICH_SYNCED" -> {
                    parseRichSyncWords(line.words, line.startTimeMs, line.endTimeMs)
                }
                synthesized != null -> {
                    synthesized.getOrNull(index)
                }
                else -> {
                    null
                }
            }
        val pieces = parsed?.words.orEmpty()
        val words =
            pieces.mapIndexed { pieceIndex, piece ->
                val prevDuration =
                    if (pieceIndex > 0) {
                        piece.startTimeMs - pieces[pieceIndex - 1].startTimeMs
                    } else {
                        null
                    }
                LyricWord(
                    startMs = piece.startTimeMs,
                    endMs =
                        pieces.getOrNull(pieceIndex + 1)?.startTimeMs
                            ?: endGiven
                            ?: (piece.startTimeMs + (prevDuration ?: FALLBACK_WORD_MS)),
                    text = piece.text,
                )
            }
        out +=
            LyricLine(
                timeMs = startMs,
                text = line.words.stripRichSyncTimestamps(),
                words = words,
                sungUntilMs = endGiven?.takeIf { it > startMs },
            )

        // Interlude dots row, RICH_SYNCED only (the one format that records
        // where a line stops): once the last word has been lit for
        // INTERLUDE_GAP_MS and the next line still has not begun, a gap line
        // takes over from there — same rule the retired display builder used.
        if (syncType == "RICH_SYNCED") {
            val nextStartMs = domainLines.getOrNull(index + 1)?.startTimeMs?.toLongOrNull()
            val lastWordStartMs = pieces.lastOrNull()?.startTimeMs
            if (nextStartMs != null && lastWordStartMs != null) {
                val dotsStartMs = lastWordStartMs + INTERLUDE_GAP_MS
                if (nextStartMs > dotsStartMs) {
                    out += LyricLine(timeMs = dotsStartMs, text = "")
                }
            }
        }
    }
    return out
}