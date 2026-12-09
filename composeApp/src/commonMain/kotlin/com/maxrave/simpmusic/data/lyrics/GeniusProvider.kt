package com.maxrave.simpmusic.data.lyrics

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Genius, used strictly as the ladder's last resort: untimed plain text over
 * an immense catalogue. The ladder starts it lazily and only reaches it when
 * every synced source missed, so this scraper is the bandwidth/rate-limit
 * cost of last resort, paid only then.
 *
 * The page is read with tag-stripping rather than a DOM parser: the lyric
 * containers are flat text with `<br>` line breaks and inline annotation
 * links, which is all the extraction needs.
 *
 * The User-Agent deliberately does not claim to be a browser: Genius sits
 * behind a bot challenge that a browser-claiming UA without matching TLS
 * fingerprint fails, while a plain one is answered normally.
 */
internal object GeniusProvider {
    private const val USER_AGENT = "Streamify"

    suspend fun lyrics(
        query: LyricsQuery,
        http: LyricsHttp,
    ): List<LyricLine>? = runCatching { scrape(query, http) }.getOrNull()

    private suspend fun scrape(
        query: LyricsQuery,
        http: LyricsHttp,
    ): List<LyricLine>? {
        val cleanTitle = cleanQuery(query.title)
        val cleanArtist = cleanQuery(query.artist)
        val (extractedTitle, extractedArtist) = splitArtistTitle(cleanTitle, cleanArtist)
        val withoutBrackets =
            extractedTitle
                .replace(BRACKETED_CONTENT, " ")
                .replace(NON_ALPHANUMERIC, " ")
                .replace(Regex("\\s+"), " ")
                .trim()

        val attempts =
            buildList {
                if (extractedArtist.isNotBlank() && extractedTitle.isNotBlank()) {
                    add(Attempt("$extractedArtist $extractedTitle".trim(), extractedTitle, extractedArtist))
                }
                if (extractedArtist.isNotBlank() && withoutBrackets.isNotBlank() && withoutBrackets != extractedTitle) {
                    add(Attempt("$extractedArtist $withoutBrackets".trim(), withoutBrackets, extractedArtist))
                }
                if (cleanTitle != extractedTitle) {
                    add(Attempt("$cleanArtist $cleanTitle".trim(), cleanTitle, cleanArtist))
                    add(Attempt(cleanTitle, extractedTitle, extractedArtist))
                }
                if (withoutBrackets.isNotBlank()) {
                    add(Attempt(withoutBrackets, withoutBrackets, extractedArtist))
                } else if (extractedTitle.isNotBlank()) {
                    add(Attempt(extractedTitle, extractedTitle, extractedArtist))
                }
            }.distinctBy { it.query }

        val songUrl =
            attempts.firstNotNullOfOrNull { attempt ->
                searchSongUrl(attempt.query, attempt.title, attempt.artist, http)
            } ?: return null
        val html = http.get(songUrl, mapOf("User-Agent" to USER_AGENT)) ?: return null
        return parseHtml(html)
    }

    /** Splits an "Artist - Title" style combined name into its halves. */
    private fun splitArtistTitle(
        title: String,
        artist: String,
    ): Pair<String, String> {
        val parts = if (title.contains(TITLE_SEPARATOR)) title.split(TITLE_SEPARATOR, limit = 2) else null
        if (parts == null || parts.any { it.isBlank() }) return title to artist
        val first = parts[0].trim()
        val second = parts[1].trim()
        return when {
            first.equals(artist, ignoreCase = true) -> second to artist
            second.equals(artist, ignoreCase = true) -> first to artist
            else -> title to artist
        }
    }

    private suspend fun searchSongUrl(
        query: String,
        targetTitle: String,
        targetArtist: String,
        http: LyricsHttp,
    ): String? {
        val body =
            http.get(
                LyricsHttp.url("https://genius.com/api/search/multi", "q" to query),
                mapOf("User-Agent" to USER_AGENT),
            ) ?: return null
        return runCatching {
            val root = LyricsHttp.json.parseToJsonElement(body).jsonObject
            val sections = root["response"]?.jsonObject?.get("sections")?.jsonArray ?: return null
            val songSection =
                sections
                    .firstOrNull {
                        (it as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull == "song"
                    }?.jsonObject ?: return null
            val candidates =
                songSection["hits"]?.jsonArray.orEmpty().mapNotNull {
                    (it as? JsonObject)?.get("result")?.jsonObject
                }
            bestMatch(candidates, targetTitle, targetArtist)
                ?.get("url")
                ?.jsonPrimitive
                ?.contentOrNull
        }.getOrNull()
    }

    private fun bestMatch(
        candidates: List<JsonObject>,
        targetTitle: String,
        targetArtist: String,
    ): JsonObject? {
        if (candidates.isEmpty()) return null
        val wantedTitle = targetTitle.lowercase()
        val wantedArtist = targetArtist.lowercase()

        return candidates
            .mapNotNull { item ->
                val title =
                    item["title"]
                        ?.jsonPrimitive
                        ?.contentOrNull
                        ?.lowercase()
                        .orEmpty()
                val artist =
                    item["artist_names"]
                        ?.jsonPrimitive
                        ?.contentOrNull
                        ?.lowercase()
                        .orEmpty()
                val titleMatches =
                    wantedTitle.isNotBlank() && (title == wantedTitle || title.contains(wantedTitle) || wantedTitle.contains(title))
                val artistMatches =
                    wantedArtist.isNotBlank() && (artist == wantedArtist || artist.contains(wantedArtist) || wantedArtist.contains(artist))
                if (!titleMatches && !artistMatches) return@mapNotNull null

                var score = 0
                if (title == wantedTitle) {
                    score += 50
                } else if (titleMatches) {
                    score += 25
                }
                if (artistMatches) score += if (artist == wantedArtist) 40 else 20

                val path = item["path"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (path.contains("translation", ignoreCase = true) && !wantedTitle.contains("translation")) score -= 30
                if (path.contains("türkçe", ignoreCase = true) || path.contains("polskie-tlumaczenie", ignoreCase = true)) score -= 40
                if (path.contains("tracklist", ignoreCase = true) || path.contains("album-art", ignoreCase = true)) score -= 50
                if (score <= 0) return@mapNotNull null
                item to score
            }.maxByOrNull { it.second }
            ?.first
    }

    /** Extracts the lyric containers' text, keeping stanza breaks and section headers. */
    fun parseHtml(html: String): List<LyricLine>? {
        val containers =
            CONTAINER
                .findAll(html)
                .map { it.groupValues[1] }
                .toList()
                .ifEmpty { LEGACY_CONTAINER.findAll(html).map { it.groupValues[1] }.toList() }
        if (containers.isEmpty()) return null

        val text =
            containers.joinToString("\n") { container ->
                container
                    .replace(SCRIPT_OR_STYLE, " ")
                    .replace(BUTTON, " ")
                    .replace(Regex("""(?i)<br\s*/?>"""), "\n")
                    .replace(Regex("""(?i)<p[^>]*>"""), "\n")
                    .replace(TAG, "")
                    .let(EnhancedLrc::decodeEntities)
            }
        if (text.isBlank()) return null
        return textToLyricLines(stripArtifacts(text)).takeIf { it.isNotEmpty() }
    }

    fun stripArtifacts(raw: String): String =
        raw
            .replace('\u00A0', ' ')
            .replace('\u200B', ' ')
            .replace('\uFEFF', ' ')
            .replace(YOU_MIGHT_ALSO_LIKE, "")
            .trim()
            .replace(TRAILING_EMBED, "")
            .trim()

    fun textToLyricLines(text: String): List<LyricLine> {
        val result = mutableListOf<LyricLine>()
        var lastWasGap = false
        for (rawLine in text.lines()) {
            val line = rawLine.trim().replace(TRAILING_EMBED, "").trim()
            if (line.isEmpty()) {
                if (!lastWasGap && result.isNotEmpty()) {
                    result.add(LyricLine(timeMs = 0L, text = ""))
                    lastWasGap = true
                }
            } else {
                result.add(LyricLine(timeMs = 0L, text = line))
                lastWasGap = false
            }
        }
        while (result.isNotEmpty() && result.first().isGap) result.removeAt(0)
        while (result.isNotEmpty() && result.last().isGap) result.removeAt(result.lastIndex)
        return result
    }

    private fun cleanQuery(text: String): String {
        var cleaned = text
        cleaned = cleaned.replace(DECORATIVE_CHARS, " ")
        cleaned = cleaned.replace(NOISE, " ")
        cleaned = cleaned.replace(PRODUCER_TAGS, " ")
        cleaned = cleaned.substringBefore(" | ")
        cleaned = cleaned.replace(Regex("\\s+"), " ").trim()
        return cleaned.ifBlank { text.trim() }
    }

    private data class Attempt(
        val query: String,
        val title: String,
        val artist: String,
    )

    private val TITLE_SEPARATOR = Regex("""\s*[-–—:]\s*""")
    private val DECORATIVE_CHARS = Regex("""[♪♫★☆【】《》「」~_]""")
    private val PRODUCER_TAGS = Regex("""(?i)\b(?:prod(?:uced)?\.?(?:\s+by)?)\s+.*$""")
    private val NOISE =
        Regex(
            """\s*[(\[]\s*(?:from|feat\.?|ft\.?|featuring|with|prod\.?|produced by|official|lyrical|""" +
                """video|audio|remix|music video|visualizer|mv|hd|4k|hq|full song)[^)\]]*[)\]]|""" +
                """\s*\b(?:official\s+(?:music\s+)?(?:video|audio)|lyrical(?:\s+video)?|""" +
                """full\s+song|4k\s+video|hd\s+video|music\s+video)\b""",
            RegexOption.IGNORE_CASE,
        )
    private val BRACKETED_CONTENT = Regex("""\s*[\(\[].*?[\)\]]""")
    private val NON_ALPHANUMERIC = Regex("[^\\p{L}\\p{N}\\s]")
    private val YOU_MIGHT_ALSO_LIKE = Regex("""\d*You might also like""", RegexOption.IGNORE_CASE)
    private val TRAILING_EMBED = Regex("""\d*Embed\s*$""", RegexOption.IGNORE_CASE)
    private val CONTAINER =
        Regex(
            """<div[^>]*data-lyrics-container=(?:\"true\"|'true'|true)[^>]*>(.*?)</div>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
    private val LEGACY_CONTAINER =
        Regex(
            """<div[^>]*class=\"[^\"]*\blyrics\b[^\"]*\"[^>]*>(.*?)</div>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
    private val SCRIPT_OR_STYLE = Regex("""(?is)<(script|style)\b.*?</\1>""")
    private val BUTTON = Regex("""(?is)<button\b.*?</button>""")
    private val TAG = Regex("""<[^>]+>""")
}