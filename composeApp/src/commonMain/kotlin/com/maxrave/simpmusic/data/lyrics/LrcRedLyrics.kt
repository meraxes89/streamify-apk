package com.maxrave.simpmusic.data.lyrics

import kotlinx.serialization.Serializable
import kotlin.math.abs

/**
 * lrc.red — Apple Music TTML, per-syllable, filed by ISRC. Every document
 * lives at `https://lrc.red/s/{ISRC}.ttml`, so a track whose recording is
 * known costs one request and cannot come back as the wrong edit. Without an
 * ISRC, lrc.red's own free-text search is asked and its hits are matched here
 * rather than trusted in rank order (see [best]).
 */
internal object LrcRedLyrics {
    private const val BASE = "https://lrc.red/"

    /** How far a hit's length may be from the playing track's. */
    private const val DURATION_TOLERANCE_SECONDS = 3.0

    /** `CC-XXX-YY-NNNNN` without the dashes — and nothing else goes into a path. */
    private val ISRC = Regex("""[A-Z]{2}[A-Z0-9]{3}\d{7}""")

    fun documentUrl(isrc: String): String? =
        isrc
            .trim()
            .uppercase()
            .takeIf { ISRC.matches(it) }
            ?.let { "${BASE}s/$it.ttml" }

    private suspend fun document(
        url: String,
        get: suspend (String) -> String?,
    ): List<LyricLine>? = get(url)?.let(TtmlLyrics::parse)?.takeIf { it.isNotEmpty() }

    private suspend fun search(
        title: String,
        artist: String,
        durationMs: Long,
        http: LyricsHttp,
    ): Hit? {
        val body =
            http.get(
                LyricsHttp.url(
                    "${BASE}search.json",
                    "q" to "$title $artist".trim(),
                ),
            ) ?: return null
        val hits =
            runCatching { LyricsHttp.json.decodeFromString<Response>(body) }.getOrNull()?.hits
                ?: return null
        return best(hits, title, artist, durationMs)
    }

    /**
     * The hit that is this recording, or null if none is sure to be. Every
     * test is a requirement, not a score: same core title, same version words
     * (live/remix/acoustic…), a shared credited artist, and length within
     * tolerance when both are known. Closest length wins; null is recoverable,
     * the wrong words sung in time are not.
     */
    fun best(
        hits: List<Hit>,
        title: String,
        artist: String,
        durationMs: Long,
    ): Hit? {
        val wantedTitle = coreOf(title)
        val wantedVersion = versionOf(title)
        val wantedArtists = artistsOf(artist)
        val seconds = durationMs / 1000.0

        fun distance(hit: Hit): Double = if (durationMs > 0 && hit.duration != null) abs(hit.duration - seconds) else 0.0

        return hits
            .filter { hit ->
                val name = hit.title ?: return@filter false
                hit.isrc?.let(::documentUrl) != null &&
                    coreOf(name) == wantedTitle &&
                    versionOf(name) == wantedVersion &&
                    (wantedArtists.isEmpty() || artistsOf(hit.artist.orEmpty()).any { it in wantedArtists }) &&
                    distance(hit) <= DURATION_TOLERANCE_SECONDS
            }.minByOrNull(::distance)
    }

    /** "Song (Live) - 2011 Remaster" → "song". */
    private fun coreOf(title: String): String =
        normalized(title.replace(BRACKETED, " ").substringBefore(" - "))
            .ifEmpty { normalized(title) }

    /** The version words in the parts [coreOf] throws away. */
    private fun versionOf(title: String): Set<String> {
        val extras = BRACKETED.findAll(title).joinToString(" ") { it.value } + " " + title.substringAfter(" - ", "")
        return normalized(extras).split(' ').filter { it in VERSION_WORDS }.toSet()
    }

    private fun artistsOf(artist: String): Set<String> =
        artist
            .split(ARTIST_SEPARATORS)
            .map(::normalized)
            .filter { it.isNotEmpty() }
            .toSet()

    /**
     * Lowercase, accents off, only letters and digits. Accents come off via a
     * small Latin map instead of a normalizer (none exists in common Kotlin):
     * good enough for the catalogues these searches run against.
     */
    private fun normalized(value: String): String =
        value
            .lowercase()
            .map { char ->
                when (char) {
                    in 'à'..'å', in 'À'..'Å' -> "a"
                    'æ', 'Æ' -> "ae"
                    'ç', 'Ç' -> "c"
                    in 'è'..'ë', in 'È'..'Ë' -> "e"
                    in 'ì'..'ï', in 'Ì'..'Ï' -> "i"
                    'ñ', 'Ñ' -> "n"
                    in 'ò'..'ö', in 'Ò'..'Ö' -> "o"
                    'ø', 'Ø' -> "o"
                    in 'ù'..'ü', in 'Ù'..'Ü' -> "u"
                    'ý', 'ÿ', 'Ý' -> "y"
                    'ß' -> "ss"
                    else -> char.toString()
                }
            }.joinToString("")
            .map { if (it.isLetterOrDigit()) it else ' ' }
            .joinToString("")
            .replace(WHITESPACE, " ")
            .trim()

    private val BRACKETED = Regex("""[(\[][^)\]]*[)\]]""")
    private val WHITESPACE = Regex("""\s+""")
    private val ARTIST_SEPARATORS =
        Regex(
            """\s*(?:,|&|;|/|\s+and\s+|\s+x\s+|\s+with\s+|\s+feat\.?\s+|\s+ft\.?\s+)\s*""",
            RegexOption.IGNORE_CASE,
        )

    /** Bracket words that make it a different recording, not a different label. */
    private val VERSION_WORDS =
        setOf(
            "live",
            "remix",
            "remixed",
            "mix",
            "acoustic",
            "unplugged",
            "instrumental",
            "karaoke",
            "cappella",
            "acapella",
            "demo",
            "edit",
            "version",
            "cover",
            "sped",
            "slowed",
            "reverb",
            "nightcore",
            "lofi",
            "orchestral",
            "extended",
        )

    /** Search entry point used by the repository's LRC_RED fetcher. */
    suspend fun lyrics(
        query: LyricsQuery,
        isrc: String?,
        get: suspend (String) -> String?,
        http: LyricsHttp,
    ): List<LyricLine>? {
        val known = isrc?.let(::documentUrl)
        if (known != null) document(known, get)?.let { return it }
        val hit = search(query.title, query.artist, query.durationMs, http) ?: return null
        val found = hit.isrc?.let(::documentUrl)?.takeIf { it != known } ?: return null
        return document(found, get)
    }

    @Serializable
    data class Response(
        val hits: List<Hit>? = null,
        /** Paging cursor; the first page is all a match is looked for in. */
        val next: String? = null,
    )

    @Serializable
    data class Hit(
        val isrc: String? = null,
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val year: Int? = null,
        /** Seconds, fractional. */
        val duration: Double? = null,
    )
}