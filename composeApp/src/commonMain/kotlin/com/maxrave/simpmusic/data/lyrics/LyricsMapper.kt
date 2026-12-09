package com.maxrave.simpmusic.data.lyrics

import com.maxrave.domain.data.model.metadata.Line
import com.maxrave.domain.data.model.metadata.Lyrics
import com.maxrave.domain.data.model.metadata.SimpMusicLyrics

/**
 * Maps ladder lines onto the domain [Lyrics] the existing renderers consume.
 *
 * Word-timed lines become `RICH_SYNCED`: each word (and each syllable inside
 * it) is prefixed with its `<mm:ss.xx>` start tag, the format the renderers'
 * sweep already parses. Background vocals become ordinary lines of their own,
 * interleaved by start time. Line-only results stay `LINE_SYNCED` with plain
 * text; untimed results are `UNSYNCED` with every stamp at zero — the state
 * the renderers already special-case.
 */
internal object LyricsMapper {
    fun toDomain(result: LyricsRepository.Result): Lyrics {
        // Lead and answering vocal interleaved by start; a lead stands before
        // its own backing line when both share a stamp.
        val flat =
            result.lines
                .flatMap { line ->
                    if (line.background != null) listOf(line, line.background) else listOf(line)
                }.sortedBy { it.timeMs }

        val syncType =
            when {
                flat.any { it.isWordSynced } -> "RICH_SYNCED"
                flat.any { it.timeMs > 0L } -> "LINE_SYNCED"
                else -> "UNSYNCED"
            }

        val lines =
            flat.mapIndexed { index, line ->
                val nextStart = flat.getOrNull(index + 1)?.timeMs
                val endMs =
                    when {
                        line.hasKnownEnd -> line.endMs
                        nextStart != null -> nextStart
                        else -> line.timeMs + FALLBACK_LINE_MS
                    }.coerceAtLeast(line.timeMs + 1L)
                Line(
                    endTimeMs = endMs.toString(),
                    startTimeMs = line.timeMs.toString(),
                    words = if (syncType == "RICH_SYNCED" && line.isWordSynced) richText(line) else line.text,
                )
            }

        return Lyrics(
            error = false,
            lines = lines,
            syncType = syncType,
            simpMusicLyrics =
                if (result.source == LyricsSource.SIMP_MUSIC && result.externalId != null) {
                    SimpMusicLyrics(id = result.externalId, vote = result.externalVote ?: 0)
                } else {
                    null
                },
        )
    }

    /**
     * The line as rich-sync text: a start tag before each syllable (or word
     * when unsplit), syllables glued, single spaces between words.
     */
    private fun richText(line: LyricLine): String =
        buildString {
            line.words.forEachIndexed { wordIndex, word ->
                if (word.syllables.isNotEmpty()) {
                    word.syllables.forEach { syllable ->
                        append(formatTag(syllable.startMs))
                        append(word.text.substring(syllable.startChar.coerceIn(0, word.text.length), syllable.endChar.coerceIn(0, word.text.length)))
                    }
                } else {
                    append(formatTag(word.startMs))
                    append(word.text)
                }
                if (wordIndex < line.words.lastIndex) append(' ')
            }
        }

    private fun formatTag(timeMs: Long): String {
        val clamped = timeMs.coerceAtLeast(0L)
        val minutes = clamped / 60_000L
        val seconds = (clamped % 60_000L) / 1000L
        val centis = (clamped % 1000L) / 10L
        return "<${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}.${centis.toString().padStart(2, '0')}>"
    }

    private const val FALLBACK_LINE_MS = 4_000L
}