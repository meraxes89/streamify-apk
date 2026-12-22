package com.maxrave.simpmusic.data.lyrics

import com.charleskorn.kaml.AnchorsAndAliases
import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

/**
 * LRCLIB "Lyricsfile" 1.0: YAML carrying per-word timings alongside the
 * line-stamped LRC most records ship. Adapted from the same-project parser
 * in `core/service/lyricsService` (`LyricsfileParser`), retargeted at the
 * ladder's [LyricLine] model — the ladder does not depend on
 * `:lyricsService` (that would drag its romanization libraries into the
 * app for one YAML document).
 */
internal object LyricsfileLyrics {
    private const val MAX_LYRICSFILE_CHARACTERS = 1_000_000

    private val lyricsfileYaml =
        Yaml(
            configuration =
                YamlConfiguration(
                    strictMode = false,
                    anchorsAndAliases = AnchorsAndAliases.Forbidden,
                    codePointLimit = MAX_LYRICSFILE_CHARACTERS,
                    maxNestingDepth = 12,
                ),
        )

    /** Word-timed lines if the document carries them, else line-timed, else null. */
    fun parse(source: String): List<LyricLine>? {
        if (source.length > MAX_LYRICSFILE_CHARACTERS || source.isBlank()) return null
        val document =
            try {
                lyricsfileYaml.decodeFromString(LyricsfileDocument.serializer(), source)
            } catch (_: SerializationException) {
                // Do not surface YAML exception messages: they can include the source lyrics.
                return null
            }
        if (document.version != "1.0" || document.metadata.instrumental) return null

        val lines =
            document.lines
                .orEmpty()
                .mapNotNull { it.toLyricLine() }
                .sortedBy { it.timeMs }
        return lines.takeIf { it.isNotEmpty() }
    }

    private fun LyricsfileLine.toLyricLine(): LyricLine? {
        if (startMs < 0L) return null
        // Words must cover the line's text — the one thing this parser checks
        // itself; every timing bound lives in the shared validator.
        val timedWords =
            words?.takeIf { candidates ->
                text.isNotBlank() &&
                    candidates.isNotEmpty() &&
                    candidates.joinToString("") { it.text } == text
            }
        if (timedWords == null) {
            return LyricLine(
                timeMs = startMs,
                text = text,
                sungUntilMs = endMs?.takeIf { it >= startMs },
            )
        }
        val runs =
            timedWords.mapIndexed { index, word ->
                val end =
                    word.endMs
                        ?: timedWords.getOrNull(index + 1)?.startMs
                        ?: endMs
                        ?: (word.startMs + FALLBACK_WORD_TAIL_MS)
                TimedRun(word.startMs, end.coerceAtLeast(word.startMs), word.text)
            }
        // The shared word-timing invariant — monotonic starts, positive
        // lengths, within the line's own [start, end] slot. Failing it the
        // line still sings, line-synced, with the line's own end.
        val validated = validateWordRuns(startMs, endMs, runs)
        if (validated == null) {
            return LyricLine(
                timeMs = startMs,
                text = text,
                sungUntilMs = endMs?.takeIf { it >= startMs },
            )
        }
        return LyricLine(
            timeMs = startMs,
            text = text,
            words = wordsFromRuns(validated),
        )
    }

    private const val FALLBACK_WORD_TAIL_MS = 500L

    @Serializable
    private data class LyricsfileDocument(
        val version: String,
        val metadata: LyricsfileMetadata,
        val lines: List<LyricsfileLine>? = null,
        val plain: String? = null,
    )

    @Serializable
    private data class LyricsfileMetadata(
        val title: String,
        val artist: String,
        val instrumental: Boolean = false,
    )

    @Serializable
    private data class LyricsfileLine(
        val text: String,
        @SerialName("start_ms") val startMs: Long,
        @SerialName("end_ms") val endMs: Long? = null,
        val words: List<LyricsfileWord>? = null,
    )

    @Serializable
    private data class LyricsfileWord(
        val text: String,
        @SerialName("start_ms") val startMs: Long,
        @SerialName("end_ms") val endMs: Long? = null,
    )
}