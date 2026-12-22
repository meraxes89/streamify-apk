package com.maxrave.simpmusic.data.lyrics

import kotlinx.serialization.Serializable
import kotlin.io.encoding.Base64
import kotlin.math.abs
import kotlin.math.min

/**
 * Lyrics from KuGou's public mobile/lyrics endpoints — a Chinese catalogue
 * that also carries much of the English/Hindi catalogue the others miss.
 * Three unauthenticated calls chained: search the song for its audio
 * fingerprint (`hash`), search lyric candidates against that hash, download
 * the winner. A keyword-only search is the fallback.
 *
 * Candidates that advertise `krctype > 0` have word-level KRC available and
 * are preferred; the KRC is downloaded, decrypted and inflated under a hard
 * ceiling ([KrcLyrics]). Anything else, and any KRC failure, falls back to
 * the line-synced LRC. Every answer is returned as a [LyricsCandidate]
 * carrying the search hit's own `song` / `singer` / `duration` (ms,
 * catalogue-exact), so the repository runs it past [LyricsMatchGate] like
 * every other metadata-backed provider — an endpoint that omits them simply
 * produces a candidate the gate rejects, never a silent pass-through.
 */
internal object KuGouProvider {
    private const val DURATION_TOLERANCE_SECONDS = 8

    suspend fun lyrics(
        query: LyricsQuery,
        http: LyricsHttp,
    ): ProviderHit? {
        val keyword = keyword(query)
        val seconds = (query.durationMs / 1000).toInt()

        val candidate =
            searchSongs(keyword, seconds, http)?.firstNotNullOfOrNull { hash ->
                searchLyrics(hash = hash, http = http)?.preferred()
            } ?: searchLyrics(keyword = keyword, seconds = seconds, http = http)?.preferred()
                ?: return null

        var lines: List<LyricLine>? = null
        if ((candidate.krctype ?: 0) > 0) {
            lines =
                download(candidate.id, candidate.accesskey, "krc", http)
                    ?.let(KrcLyrics::decode)
                    ?.let(KrcLyrics::parse)
                    ?.takeIf { it.isNotEmpty() }
        }
        if (lines == null) {
            val lrc = download(candidate.id, candidate.accesskey, "lrc", http) ?: return null
            lines = LrcLibLyrics.parseLrc(lrc).takeIf { it.isNotEmpty() } ?: return null
        }

        return ProviderHit(
            lines = lines,
            candidate =
                LyricsCandidate(
                    providerId = "KuGou",
                    title = candidate.song,
                    artist = candidate.singer,
                    durationMs = candidate.durationMs,
                    strictDuration = true,
                    syncTier = LyricsMatchGate.tierOf(lines),
                    lines = lines,
                ),
        )
    }

    /** Word-timed KRC first, otherwise the first candidate. */
    private fun List<Candidate>.preferred(): Candidate? = firstOrNull { (it.krctype ?: 0) > 0 } ?: firstOrNull()

    /**
     * Song hashes worth trying, restricted to cuts within
     * [DURATION_TOLERANCE_SECONDS] of what is playing (otherwise the first
     * hit for a common title is a cover or remix), closest length first.
     */
    private suspend fun searchSongs(
        keyword: Keyword,
        seconds: Int,
        http: LyricsHttp,
    ): List<String>? {
        val body =
            http.get(
                LyricsHttp.url(
                    "https://mobileservice.kugou.com/api/v3/search/song",
                    "version" to "9108",
                    "plat" to "0",
                    "pagesize" to "8",
                    "showtype" to "0",
                    "keyword" to keyword.query,
                ),
            ) ?: return null
        val response = runCatching { LyricsHttp.json.decodeFromString<SearchSongResponse>(body) }.getOrNull()
        return response
            ?.data
            ?.info
            .orEmpty()
            .filter { seconds <= 0 || abs(it.duration - seconds) <= DURATION_TOLERANCE_SECONDS }
            .sortedBy { abs(it.duration - seconds) }
            .map { it.hash }
    }

    private suspend fun searchLyrics(
        http: LyricsHttp,
        hash: String? = null,
        keyword: Keyword? = null,
        seconds: Int = -1,
    ): List<Candidate>? {
        val params =
            buildList {
                add("ver" to "1")
                add("man" to "yes")
                add("client" to "pc")
                when {
                    hash != null -> {
                        add("hash" to hash)
                    }
                    keyword != null -> {
                        add("keyword" to keyword.query)
                        if (seconds > 0) add("duration" to (seconds * 1000).toString())
                    }
                    else -> {
                        return null
                    }
                }
            }
        val body = http.get(LyricsHttp.url("https://lyrics.kugou.com/search", *params.toTypedArray())) ?: return null
        val response = runCatching { LyricsHttp.json.decodeFromString<SearchLyricsResponse>(body) }.getOrNull()
        return response?.candidates
    }

    private suspend fun download(
        id: String,
        accessKey: String,
        fmt: String,
        http: LyricsHttp,
    ): String? {
        val body =
            http.get(
                LyricsHttp.url(
                    "https://lyrics.kugou.com/download",
                    "fmt" to fmt,
                    "charset" to "utf8",
                    "client" to "pc",
                    "ver" to "1",
                    "id" to id,
                    "accesskey" to accessKey,
                ),
            ) ?: return null
        val response =
            runCatching { LyricsHttp.json.decodeFromString<DownloadResponse>(body) }.getOrNull()
                ?: return null
        if (response.content.isBlank()) return null
        val decoded =
            runCatching { Base64.decode(response.content).decodeToString() }.getOrNull() ?: return null
        return decoded.stripCredits().takeUnless { it.isInstrumentalNoticeText() }
    }

    private fun keyword(query: LyricsQuery) =
        Keyword(
            buildString {
                append(query.title.stripParenthetical())
                append(" - ")
                append(query.artist.stripParenthetical())
                if (!query.album.isNullOrBlank()) {
                    append(' ')
                    append(query.album)
                }
            },
        )

    private fun String.stripParenthetical(): String = replace(Regex("""[(（].*?[)）]"""), "").trim().ifBlank { this }

    /**
     * KuGou lyric files open and close with uncredited "label: value" lines
     * carrying real timestamps. Cut from either end, within the first/last 30
     * stamped lines only, so a legit colon deep in the song is left alone.
     * A credit is a line that *starts* with a label and a colon
     * ([CREDIT_LABEL]) — not any line containing a colon.
     */
    fun String.stripCredits(): String {
        val lines = lineSequence().filter { STAMPED.matches(it) }.toList()
        if (lines.isEmpty()) return ""
        val headLimit = min(30, lines.lastIndex)
        val headCut =
            (headLimit downTo 0)
                .firstOrNull { isCreditLine(lines[it]) }
                ?.let { it + 1 } ?: 0
        val body = lines.drop(headCut)
        val tailLimit = min(30, body.lastIndex)
        val tailCut =
            (0..tailLimit)
                .firstOrNull { isCreditLine(body[body.lastIndex - it]) }
                ?.let { it + 1 } ?: 0
        return body.dropLast(tailCut).joinToString("\n")
    }

    private fun isCreditLine(stampedLine: String): Boolean =
        CREDIT_LABEL.containsMatchIn(stampedLine.replace(STAMP, "").trim())

    /** A file made of nothing but KuGou's "pure music, please enjoy" notice is no lyrics at all. */
    fun String.isInstrumentalNoticeText(): Boolean {
        val lines = lineSequence().map { it.replace(STAMP, "").trim() }.filter { it.isNotEmpty() }.toList()
        return lines.isNotEmpty() && lines.all { INSTRUMENTAL.containsMatchIn(it) }
    }

    /**
     * The same notice once parsed, from whichever source relays KuGou's or
     * QQ's catalogue — asked of every ladder answer so none of them sings it.
     */
    fun isInstrumentalNotice(lines: List<LyricLine>): Boolean {
        val sung = lines.map { it.text.trim() }.filter { it.isNotEmpty() }
        return sung.isNotEmpty() && sung.all { INSTRUMENTAL.containsMatchIn(it) }
    }

    private val STAMP = Regex("""\[\d{2}:\d{2}\.\d{2,3}]""")
    private val INSTRUMENTAL = Regex("""纯音乐.*欣赏""")
    private val STAMPED = Regex("""\[\d{2}:\d{2}\.\d{2,3}].*""")

    private data class Keyword(
        val query: String,
    )

    @Serializable
    private data class SearchSongResponse(
        val data: Data? = null,
    ) {
        @Serializable
        data class Data(
            val info: List<Info> = emptyList(),
        )

        @Serializable
        data class Info(
            val hash: String,
            val duration: Int = -1,
        )
    }

    @Serializable
    private data class SearchLyricsResponse(
        val candidates: List<Candidate> = emptyList(),
    )

    @Serializable
    private data class Candidate(
        val id: String,
        val accesskey: String,
        val krctype: Int? = 0,
        /** The catalogue's own recording facts for this lyric, duration in ms. */
        val song: String = "",
        val singer: String = "",
        val duration: Long? = null,
    )

    /** The recording facts the gate needs; a missing duration stays missing. */
    private val Candidate.durationMs: Long?
        get() = duration?.takeIf { it > 0L }

    @Serializable
    private data class DownloadResponse(
        val content: String = "",
    )
}