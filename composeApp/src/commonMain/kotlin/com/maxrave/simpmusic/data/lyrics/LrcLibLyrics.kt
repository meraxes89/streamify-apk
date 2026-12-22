package com.maxrave.simpmusic.data.lyrics

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs

/**
 * LRCLIB — a free, key-less community lyrics database.
 *
 * Two calls: an exact `get` keyed on artist + title + duration, and a fuzzy
 * `search` when that misses (or when the exact record has no word timings
 * and a search sibling might). Most records are line-stamped `[mm:ss.xx]`
 * LRC; records with `hasWordSync` carry per-word timings in the YAML
 * `lyricsfile` field, parsed by [LyricsfileLyrics].
 *
 * Selection, in order: a word-timed exact record; a word-timed search
 * record that passes [LyricsMatchGate]; the exact record itself (the
 * exact call is its own gate — the server matched on title + artist +
 * duration); the gate-passing line-synced search record closest in
 * length, duration-bearing hits ranked ahead of ones without a duration.
 * An ungated search record is never returned: the wrong edit's words sung
 * in time are worse than an honest miss.
 */
internal object LrcLibLyrics {
    private const val BASE = "https://lrclib.net/api"

    suspend fun lyrics(
        query: LyricsQuery,
        http: LyricsHttp,
    ): ProviderHit? {
        val cleanTitle = query.title.clean()
        val cleanArtist = query.artist.clean()
        val seconds = (query.durationMs / 1000).toInt()

        val exactHit =
            try {
                exactRecord(cleanTitle, cleanArtist, seconds, http)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            }?.let { hitFromRecord(it, trustedExact = true) }
        if (exactHit?.lines?.any { it.isWordSynced } == true) return exactHit

        val searchHits =
            try {
                searchRecords(cleanTitle, cleanArtist, http)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            }.orEmpty()
                .mapNotNull { hitFromRecord(it, trustedExact = false) }

        val gated =
            searchHits.filter { hit ->
                hit.candidate != null &&
                    LyricsMatchGate.accept(query, hit.candidate)
            }
        gated
            .filter { LyricsMatchGate.tierOf(it.lines) == SyncTier.WORD }
            .closestByDuration(seconds)
            ?.let { return it }

        if (exactHit != null) return exactHit

        return gated
            .filter { LyricsMatchGate.tierOf(it.lines) == SyncTier.LINE }
            .closestByDuration(seconds)
    }

    /**
     * Duration-bearing hits first, then the closest length: a hit that
     * carries no duration never beats one that was matched on it.
     */
    private fun List<ProviderHit>.closestByDuration(seconds: Int): ProviderHit? =
        minWithOrNull(
            compareBy(
                { it.candidate?.durationMs == null },
                { durationDistance(it, seconds) },
            ),
        )

    private fun durationDistance(
        hit: ProviderHit,
        seconds: Int,
    ): Double {
        val duration = hit.candidate?.durationMs ?: return Double.MAX_VALUE
        return abs(duration / 1000.0 - seconds)
    }

    /** One LRCLIB record to lines: lyricsfile word timings first, then synced LRC. */
    private fun hitFromRecord(
        record: JsonObject,
        trustedExact: Boolean,
    ): ProviderHit? {
        val lyricsfile =
            record["lyricsfile"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val wordLines =
            lyricsfile
                ?.let(LyricsfileLyrics::parse)
                ?.takeIf { lines -> lines.any { it.isWordSynced } }
        val lines =
            wordLines
                ?: record["syncedLyrics"]
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                    ?.let(::parseLrc)
                    ?.takeIf { it.isNotEmpty() }
                ?: return null
        val candidate =
            if (trustedExact) {
                null
            } else {
                LyricsCandidate(
                    providerId = "LRCLIB",
                    title = record["trackName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    artist = record["artistName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    durationMs =
                        record["duration"]
                            ?.jsonPrimitive
                            ?.doubleOrNull
                            ?.let { (it * 1000).toLong() },
                    isrc = record["isrc"]?.jsonPrimitive?.contentOrNull,
                    // Community-mirror seconds, not TTML/KRC precision.
                    strictDuration = false,
                    syncTier = LyricsMatchGate.tierOf(lines),
                    lines = lines,
                )
            }
        return ProviderHit(lines, candidate = candidate)
    }

    private suspend fun exactRecord(
        title: String,
        artist: String,
        seconds: Int,
        http: LyricsHttp,
    ): JsonObject? {
        val body =
            http.get(
                LyricsHttp.url(
                    "$BASE/get",
                    "track_name" to title,
                    "artist_name" to artist,
                    "duration" to seconds.toString(),
                ),
            ) ?: return null
        return LyricsHttp.json.parseToJsonElement(body) as? JsonObject
    }

    private suspend fun searchRecords(
        title: String,
        artist: String,
        http: LyricsHttp,
    ): List<JsonObject>? {
        val body =
            http.get(
                LyricsHttp.url(
                    "$BASE/search",
                    "track_name" to title,
                    "artist_name" to artist,
                ),
            ) ?: return null
        val hits = LyricsHttp.json.parseToJsonElement(body) as? JsonArray ?: return null
        return hits.mapNotNull { it as? JsonObject }
    }

    /**
     * `[mm:ss.xx] words`. Metadata tags carry no timestamp and fall out on
     * their own. A stamp with no words marks an instrumental break, kept only
     * where the silence is long enough to show — a trailing stamp always
     * survives, as it closes the final line.
     */
    fun parseLrc(lrc: String): List<LyricLine> {
        val all =
            lrcRows(lrc) { STAMP.find(it) != null }
                .asSequence()
                .flatMap { row ->
                    val line = row.line
                    // `[00:12.00][00:45.00]Chorus` is one line sung at each stamp:
                    // the compressed form many LRC files use for a repeated chorus.
                    val stamps =
                        generateSequence(STAMP.find(line)) { previous ->
                            STAMP.find(line, previous.range.last + 1)?.takeIf {
                                line.substring(previous.range.last + 1, it.range.first).isBlank()
                            }
                        }.toList()
                    if (stamps.isEmpty()) return@flatMap emptySequence()
                    val body = line.substring(stamps.last().range.last + 1)
                    val (text, alignment) = stripAlignmentMarker(body)
                    stamps.asSequence().map { match ->
                        val (minutes, seconds, fraction) = match.destructured
                        val fractionMs =
                            when (fraction.length) {
                                2 -> fraction.toLong() * 10
                                3 -> fraction.toLong()
                                else -> 0L
                            }
                        LyricLine(
                            timeMs = minutes.toLong() * 60_000 + seconds.toLong() * 1_000 + fractionMs,
                            // Stripped rather than rebuilt: the spacing and
                            // punctuation between words belong to the line as
                            // published, and re-joining would quietly rewrite it.
                            text = text.replace(WORD_STAMP, "").trim(),
                            words = parseWordRuns(text),
                            alignment = alignment,
                        ).withBackgroundRows(row.backgrounds)
                    }
                }.sortedBy { it.timeMs }
                .toList()

        val kept =
            all.filterIndexed { index, line ->
                if (!line.isGap) return@filterIndexed true
                val next = all.getOrNull(index + 1) ?: return@filterIndexed true
                next.timeMs - line.timeMs >= MIN_GAP_MS
            }

        // Nothing stands for the intro, so give a long run-up its own break.
        val first = kept.firstOrNull() ?: return kept
        return if (!first.isGap && first.timeMs >= MIN_GAP_MS) {
            listOf(LyricLine(0L, "")) + kept
        } else {
            kept
        }
    }

    /**
     * The `<R>` marker some enhanced writers prefix a right-aligned line's
     * body with (`<mm:ss.xx>` word stamps never look like that).
     */
    private fun stripAlignmentMarker(body: String): Pair<String, LyricAlignment> =
        if (body.startsWith(ALIGNMENT_MARKER)) {
            body.substringAfter(ALIGNMENT_MARKER) to LyricAlignment.End
        } else {
            body to LyricAlignment.Start
        }

    private const val ALIGNMENT_MARKER = "<R>"

    /** YouTube Music titles are noisy — "(From ...)", "| Official Video" — and LRCLIB matches the plain name. */
    private fun String.clean(): String =
        this
            .replace(NOISE, " ")
            .substringBefore(" | ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifBlank { this }

    /**
     * The `<mm:ss.xx>` runs of an enhanced line, as words. Empty for a plain
     * line, which keeps a line-synced source honestly line-synced. A run with
     * no text is a closing terminator, not a word.
     */
    private fun parseWordRuns(body: String): List<LyricWord> {
        val marks = WORD_STAMP.findAll(body).toList()
        if (marks.isEmpty()) return emptyList()
        val runs =
            marks.mapIndexed { index, mark ->
                val until = marks.getOrNull(index + 1)?.range?.first ?: body.length
                msOf(mark) to body.substring(mark.range.last + 1, until)
            }
        return wordsFromRuns(
            runs.mapIndexed { index, (startMs, text) ->
                TimedRun(startMs, runs.getOrNull(index + 1)?.first ?: startMs, text)
            },
        )
    }

    internal fun backgroundLine(
        body: String,
        leadMs: Long,
    ): LyricLine? {
        val text = EnhancedLrc.decodeEntities(body.replace(WORD_STAMP, "")).trim()
        if (text.isEmpty()) return null
        val words = parseWordRuns(body)
        return LyricLine(
            timeMs = words.firstOrNull()?.startMs ?: leadMs,
            text = text,
            words = words,
        )
    }

    private fun msOf(mark: MatchResult): Long {
        val (minutes, seconds, fraction) = mark.destructured
        val fractionMs =
            when (fraction.length) {
                2 -> fraction.toLong() * 10
                3 -> fraction.toLong()
                else -> 0L
            }
        return minutes.toLong() * 60_000 + seconds.toLong() * 1_000 + fractionMs
    }

    private val STAMP = Regex("""\[(\d{1,2}):(\d{2})[.:](\d{2,3})]""")
    private val WORD_STAMP = Regex("""<(\d{1,3}):(\d{2})[.:](\d{2,3})>""")
    private val NOISE =
        Regex(
            """\((?:from|feat\.?|official|lyrical|video|audio|remix)[^)]*\)|\[[^]]*]|""" +
                """\b(?:official (?:video|audio|music video)|lyrical|full song|4k video)\b""",
            RegexOption.IGNORE_CASE,
        )
}