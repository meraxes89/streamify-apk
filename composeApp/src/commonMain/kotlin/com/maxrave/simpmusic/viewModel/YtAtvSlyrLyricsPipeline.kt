package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.model.metadata.Line
import com.maxrave.domain.data.model.metadata.Lyrics
import com.streamify.amazon.catalog.AmazonCatalogApi
import com.streamify.lyrics.slyr.LyricsLine
import com.streamify.lyrics.slyr.SlyrBytecodeCompiler

/**
 * Off-UI lyrics pipeline: fetches line-synced timed LRC from `ytm-atv`, compiles and
 * monotonically normalizes it via [SlyrBytecodeCompiler], and synthesizes word-level
 * `<mm:ss.xx>` timings before returning a single processed [Lyrics] object for the UI.
 */
internal class YtAtvSlyrLyricsPipeline(
    private val amazonCatalog: AmazonCatalogApi,
) {
    suspend fun fetchAndCompile(
        videoId: String,
        title: String,
        artist: String,
        durationSeconds: Int?,
    ): Lyrics? {
        if (title.isBlank()) return null

        val rawLrc =
            runCatching {
                amazonCatalog.getLyrics(
                    track = title,
                    artist = artist,
                    durationSeconds = durationSeconds,
                    videoId = videoId.takeIf { it.isNotBlank() },
                ).syncedLyrics
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null

        return compileToRichSyncedLyrics(rawLrc)
    }

    internal fun compileToRichSyncedLyrics(rawLrc: String): Lyrics? {
        val compiled = SlyrBytecodeCompiler.compile(rawLrc)
        if (!compiled.isSynced || compiled.lines.isEmpty()) return null

        val domainLines =
            compiled.lines.map { line ->
                val startMs = line.timeMs.coerceAtLeast(0L)
                val endMs = (startMs + line.durationMs.coerceAtLeast(MIN_LINE_DURATION_MS))
                val richWords = synthesizeWordTaggedLine(line, startMs, endMs)
                Line(
                    startTimeMs = startMs.toString(),
                    endTimeMs = endMs.toString(),
                    words = richWords,
                )
            }

        return Lyrics(
            error = false,
            lines = domainLines,
            syncType = "RICH_SYNCED",
        )
    }

    private fun synthesizeWordTaggedLine(
        line: LyricsLine,
        lineStartMs: Long,
        lineEndMs: Long,
    ): String {
        val text = line.text.trim()
        if (text.isEmpty()) return ""

        // If SLYR already parsed native syllable tags, format them directly.
        if (line.syllables.isNotEmpty()) {
            return buildString {
                for (syl in line.syllables) {
                    append(formatWordTag(syl.startMs.coerceIn(lineStartMs, lineEndMs)))
                    append(syl.text)
                }
            }
        }

        val words = text.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
        if (words.isEmpty()) return "${formatWordTag(lineStartMs)}$text"

        val totalSpanMs = (lineEndMs - lineStartMs).coerceAtLeast(MIN_LINE_DURATION_MS)
        val totalWeight = words.sumOf { it.length.coerceAtLeast(1) }.coerceAtLeast(1)

        var cursorMs = lineStartMs
        return buildString {
            words.forEachIndexed { index, word ->
                val token = if (index < words.lastIndex) "$word " else word
                append(formatWordTag(cursorMs.coerceAtMost(lineEndMs)))
                append(token)

                val sliceMs = (totalSpanMs * word.length.coerceAtLeast(1)) / totalWeight
                cursorMs = (cursorMs + sliceMs.coerceAtLeast(1L)).coerceAtMost(lineEndMs)
            }
        }
    }

    private fun formatWordTag(timeMs: Long): String {
        val clamped = timeMs.coerceAtLeast(0L)
        val min = clamped / 60_000L
        val sec = (clamped % 60_000L) / 1000L
        val xx = (clamped % 1000L) / 10L
        return "<${min.toString().padStart(2, '0')}:${sec.toString().padStart(2, '0')}.${xx.toString().padStart(2, '0')}>"
    }

    companion object {
        const val PROVIDER_KEY = "ytm_atv"
        const val PROVIDER_DISPLAY_NAME = "YouTube Music (SLYR)"
        private const val MIN_LINE_DURATION_MS = 500L
        private val WHITESPACE_REGEX = Regex("""\s+""")
    }
}
