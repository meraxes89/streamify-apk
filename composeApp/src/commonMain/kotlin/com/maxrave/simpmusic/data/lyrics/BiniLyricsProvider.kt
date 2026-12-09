package com.maxrave.simpmusic.data.lyrics

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Apple Music TTML from players' third host — the only ladder source that
 * answers to a recording (ISRC) rather than a name, which is also where the
 * ISRC for the other sources comes from: a search here reports the ISRC of
 * whatever it matched. Searches return a URL, so the document is a second
 * fetch (through the caller's shared [get], usually an lrc.red file).
 */
internal object BiniLyricsProvider {
    private const val BASE = "https://lyrics-api.binimum.org/"

    /** Lyrics, and the ISRC of the recording they were matched to. */
    data class Match(
        val isrc: String?,
        val lines: List<LyricLine>,
    )

    /**
     * Which recording this is, without fetching its words. A miss is a 404
     * here rather than an empty result set.
     */
    suspend fun identify(
        query: LyricsQuery,
        http: LyricsHttp,
    ): Hit? {
        val params =
            if (!query.isrc.isNullOrBlank()) {
                // The recording is named; a title alongside could only disagree.
                listOf("isrc" to query.isrc)
            } else {
                val seconds = query.durationMs / 1000
                buildList {
                    add("track" to query.title)
                    add("artist" to query.artist)
                    if (!query.album.isNullOrBlank()) add("album" to query.album)
                    if (seconds > 0) add("duration" to seconds.toString())
                }
            }
        val body = http.get(LyricsHttp.url(BASE, *params.toTypedArray())) ?: return null
        val response = runCatching { LyricsHttp.json.decodeFromString<Response>(body) }.getOrNull()
        val results = response?.results.orEmpty()
        return if (!query.isrc.isNullOrBlank()) {
            results.firstOrNull()
        } else {
            best(results, query.title, query.artist, query.durationMs)
        }
    }

    /**
     * The search by name can put a different recording first, so a hit is
     * taken only if it passes the same checks lrc.red's own search uses.
     */
    fun best(
        results: List<Hit>,
        title: String,
        artist: String,
        durationMs: Long,
    ): Hit? {
        val asHits =
            results.map {
                LrcRedLyrics.Hit(
                    isrc = it.isrc,
                    title = it.trackName,
                    artist = it.artistName,
                    duration = it.duration?.toDouble(),
                )
            }
        val match = LrcRedLyrics.best(asHits, title, artist, durationMs) ?: return null
        return results.firstOrNull { it.isrc == match.isrc }
    }

    /** The document a search already found, fetched through [get] and parsed. */
    suspend fun lyricsFor(
        hit: Hit,
        get: suspend (String) -> String?,
    ): Match? {
        val document = hit.lyricsUrl?.takeIf { it.isNotBlank() } ?: return null
        val ttml = get(document) ?: return null
        val lines = TtmlLyrics.parse(ttml).takeIf { it.isNotEmpty() } ?: return null
        return Match(hit.isrc?.takeIf { it.isNotBlank() }, lines)
    }

    suspend fun lyrics(
        query: LyricsQuery,
        http: LyricsHttp,
        get: suspend (String) -> String?,
        knownHit: Hit? = null,
    ): Match? {
        val hit = knownHit ?: identify(query, http) ?: return null
        return lyricsFor(hit, get)
    }

    @Serializable
    data class Response(
        val total: Int? = null,
        /** How it matched. Logged by callers, not acted on here. */
        val source: String? = null,
        val results: List<Hit>? = null,
    )

    @Serializable
    data class Hit(
        @SerialName("track_name") val trackName: String? = null,
        @SerialName("artist_name") val artistName: String? = null,
        @SerialName("album_name") val albumName: String? = null,
        val duration: Int? = null,
        val isrc: String? = null,
        /** `word` or `line`; the document itself is the authority. */
        @SerialName("timing_type") val timingType: String? = null,
        val lyricsUrl: String? = null,
    )
}