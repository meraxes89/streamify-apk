package com.maxrave.simpmusic.data.lyrics

import kotlinx.serialization.Serializable
import kotlin.math.abs

/**
 * Paxsenix serves Apple Music TTML and syllable data by Apple track id. The
 * track is found with Apple's keyless iTunes Search API, and the lyrics
 * response's fields are handled in the same priority order as
 * vivizzz007/vivi-music's provider (GPL-3.0; see THIRD_PARTY_NOTICES.md):
 * TTML first, then the enhanced-LRC fields, then syllable content. Unlike
 * upstream, no Apple web token is scraped.
 */
internal object PaxsenixLyricsProvider {
    private const val ITUNES = "https://itunes.apple.com/search"
    private const val LYRICS = "https://lyrics.paxsenix.org/apple-music/lyrics"

    suspend fun lyrics(
        query: LyricsQuery,
        http: LyricsHttp,
    ): ProviderHit? {
        val track = bestTrack(query, http) ?: return null
        val body = http.get(LyricsHttp.url(LYRICS, "id" to track.trackId.toString())) ?: return null
        val response = runCatching { LyricsHttp.json.decodeFromString<LyricsResponse>(body) }.getOrNull() ?: return null

        val lines =
            response.ttmlContent
                ?.takeIf { it.isNotBlank() }
                ?.let(TtmlLyrics::parse)
                ?.takeIf { it.isNotEmpty() }
                ?: response.elrcMultiPerson
                    ?.takeIf { it.isNotBlank() }
                    ?.let(ProviderLyrics::parse)
                    ?.takeIf { it.isNotEmpty() }
                ?: response.elrc
                    ?.takeIf { it.isNotBlank() }
                    ?.let(ProviderLyrics::parse)
                    ?.takeIf { it.isNotEmpty() }
                ?: syllableLines(response)
        if (lines.isEmpty()) return null
        return ProviderHit(
            lines = lines,
            candidate =
                LyricsCandidate(
                    providerId = "Paxsenix",
                    title = track.trackName.orEmpty(),
                    artist = track.artistName.orEmpty(),
                    durationMs = track.trackTimeMillis,
                    // Apple's own millisecond durations behind TTML/syllable
                    // timings: exact enough for the strict window.
                    strictDuration = true,
                    syncTier = LyricsMatchGate.tierOf(lines),
                    lines = lines,
                ),
        )
    }

    /** Apple's own millisecond durations, closest cut first. */
    private suspend fun bestTrack(
        query: LyricsQuery,
        http: LyricsHttp,
    ): ItunesTrack? {
        val body =
            http.get(
                LyricsHttp.url(
                    ITUNES,
                    "term" to "${query.title} ${query.artist}".trim(),
                    "entity" to "song",
                    "limit" to "10",
                ),
            ) ?: return null
        val results = runCatching { LyricsHttp.json.decodeFromString<ItunesSearch>(body) }.getOrNull()?.results.orEmpty()
        return results
            .filter { track ->
                LyricsMatchGate.accept(
                    query,
                    LyricsCandidate(
                        providerId = "Paxsenix",
                        title = track.trackName.orEmpty(),
                        artist = track.artistName.orEmpty(),
                        durationMs = track.trackTimeMillis,
                        strictDuration = true,
                        syncTier = SyncTier.NONE,
                        lines = emptyList(),
                    ),
                )
            }.minByOrNull { track ->
                track.trackTimeMillis?.let { abs(it - query.durationMs) } ?: Long.MAX_VALUE
            }
    }

    /** `type == "Syllable"` content: per-word timestamps in milliseconds. */
    private fun syllableLines(response: LyricsResponse): List<LyricLine> {
        val lines = ArrayList<LyricLine>()
        for (line in response.content) {
            val runs =
                line.text.map { word ->
                    TimedRun(word.timestamp, maxOf(word.timestamp, word.endtime), word.text)
                }
            val text = line.text.joinToString("") { it.text }.trim()
            if (text.isEmpty()) continue
            // The shared word-timing invariant (no line end here — the
            // response carries none): words that start before their line,
            // run backwards, or have no length leave the line line-synced
            // rather than emitting a broken sweep.
            val words =
                validateWordRuns(line.timestamp, null, runs)
                    ?.let { runsValidated -> wordsFromRuns(runsValidated) }
                    .orEmpty()
            lines +=
                if (words.isNotEmpty()) {
                    LyricLine(
                        timeMs = line.timestamp,
                        text = text,
                        words = words,
                    )
                } else {
                    LyricLine(
                        timeMs = line.timestamp,
                        text = text,
                    )
                }
        }
        return lines.sortedBy { it.timeMs }
    }

    @Serializable
    private data class ItunesSearch(
        val results: List<ItunesTrack> = emptyList(),
    )

    @Serializable
    private data class ItunesTrack(
        val trackId: Long = 0,
        val trackName: String? = null,
        val artistName: String? = null,
        val collectionName: String? = null,
        val trackTimeMillis: Long? = null,
    )

    @Serializable
    private data class LyricsResponse(
        val type: String? = null,
        val ttmlContent: String? = null,
        val elrc: String? = null,
        val elrcMultiPerson: String? = null,
        val content: List<ContentLine> = emptyList(),
    )

    @Serializable
    private data class ContentLine(
        val timestamp: Long = 0,
        val text: List<ContentWord> = emptyList(),
    )

    @Serializable
    private data class ContentWord(
        val text: String = "",
        val timestamp: Long = 0,
        val endtime: Long = 0,
    )
}