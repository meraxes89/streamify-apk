package com.streamify.amazon.catalog

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.abs

data class AtvCandidate(
    val vid: String,
    val titleText: String? = null,
    val artistText: String? = null,
    val durationMs: Long? = null,
    val source: String = "shelf"
)

/**
 * Tokenless YouTube Music ATV timed-lyrics provider
 * (1:1 port of `server/src/slices/lyrics/ytm-timed-lyrics.js`).
 */
open class YouTubeMusicAtvLyricsProvider(
    private val httpClient: HttpClient,
    private val apiKey: String = DEFAULT_API_KEY,
    private val userAgent: String = DEFAULT_UA,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    open suspend fun getTimedLyrics(
        title: String,
        artist: String = "",
        videoId: String? = null,
        durationSeconds: Int? = null
    ): String? {
        val safeTitle = cleanTitle(title)
        if (safeTitle.isEmpty()) return null

        if (!videoId.isNullOrBlank()) {
            return findTimedLyrics(videoId)
        }

        val safeArtist = cleanArtist(artist)
        val query = "$safeTitle $safeArtist".trim()
        val tried = mutableSetOf<String>()

        val first = searchCandidates(query, safeTitle, safeArtist, durationSeconds)
        tryCandidates(first, tried, max = 5)?.let { return it }

        // Pass 2: upstream search is non-deterministic -> retry & merge, try remaining.
        val second = searchCandidates(query, safeTitle, safeArtist, durationSeconds)
        val merged = mergeCandidates(first, second)
        val remaining = merged.filter { it.vid !in tried }
        return tryCandidates(remaining, tried, max = 5)
    }

    private suspend fun post(endpoint: String, payload: JsonObject): JsonObject? {
        val response = httpClient.post("$endpoint?key=$apiKey&prettyPrint=false") {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.UserAgent, userAgent)
            header("x-youtube-client-name", "21")
            header("x-youtube-client-version", "7.21.50")
            setBody(payload.toString())
        }
        if (!response.status.isSuccess()) return null
        return json.parseToJsonElement(response.bodyAsText()) as? JsonObject
    }

    private fun androidMusicContext(): JsonObject = buildJsonObject {
        put("client", buildJsonObject {
            put("clientName", "ANDROID_MUSIC")
            put("clientVersion", "7.21.50")
            put("androidSdkVersion", 34)
            put("hl", "en")
            put("gl", "US")
        })
    }

    private suspend fun searchCandidates(
        query: String,
        safeTitle: String,
        safeArtist: String,
        durationSeconds: Int?
    ): List<AtvCandidate> {
        val search = post(
            "https://music.youtube.com/youtubei/v1/search",
            buildJsonObject {
                put("context", androidMusicContext())
                put("query", query)
                put("params", SEARCH_PARAMS_SONGS_ATV)
            }
        )
        return rankCandidates(collectCandidates(search), safeTitle, safeArtist, durationSeconds)
    }

    private suspend fun tryCandidates(
        candidates: List<AtvCandidate>,
        tried: MutableSet<String>,
        max: Int
    ): String? {
        var n = 0
        for (cand in candidates) {
            if (n >= max) break
            if (cand.vid.isBlank() || !tried.add(cand.vid)) continue
            n++
            findTimedLyrics(cand.vid)?.let { return it }
        }
        return null
    }

    internal suspend fun findTimedLyrics(videoId: String): String? {
        val next = post(
            "https://music.youtube.com/youtubei/v1/next",
            buildJsonObject {
                put("context", androidMusicContext())
                put("videoId", videoId)
                put("isAudioOnly", true)
            }
        ) ?: return null

        val contents = next["contents"] as? JsonObject
        val tabs = ((contents?.get("singleColumnMusicWatchNextResultsRenderer") as? JsonObject)
            ?.get("tabbedRenderer") as? JsonObject)
            ?.get("watchNextTabbedResultsRenderer")?.let { it as? JsonObject }
            ?.get("tabs") as? JsonArray
            ?: ((contents?.get("twoColumnBrowseResultsRenderer") as? JsonObject)?.get("tabs") as? JsonArray)

        var lyricBrowseId: String? = null
        if (tabs != null) {
            for (tabEl in tabs) {
                val tr = (tabEl as? JsonObject)?.get("tabRenderer") as? JsonObject ?: continue
                val endpoint = tr["endpoint"] as? JsonObject
                val browseId = (endpoint?.get("browseEndpoint") as? JsonObject)
                    ?.get("browseId")?.jsonPrimitive?.contentOrNull
                    ?: endpoint?.get("browseId")?.jsonPrimitive?.contentOrNull
                val tabTitle = tr["title"]?.jsonPrimitive?.contentOrNull
                val isLyricTab = (tabTitle?.uppercase()?.contains("LYRIC") == true) ||
                    (browseId?.startsWith("MPLYt_") == true)
                if (isLyricTab && !browseId.isNullOrBlank()) {
                    lyricBrowseId = browseId
                    break
                }
            }
        }
        if (lyricBrowseId == null) return null

        val browse = post(
            "https://music.youtube.com/youtubei/v1/browse",
            buildJsonObject {
                put("context", androidMusicContext())
                put("browseId", lyricBrowseId)
            }
        ) ?: return null

        val timedData = findKey(browse, "timedLyricsData") as? JsonArray ?: return null
        if (timedData.isEmpty()) return null

        val lines = mutableListOf<String>()
        for (itemEl in timedData) {
            val item = itemEl as? JsonObject ?: continue
            val cue = item["cueRange"] as? JsonObject
            val startMs = cue?.get("startTimeMilliseconds")?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
            val rawText = item["lyricLine"]?.jsonPrimitive?.contentOrNull ?: continue
            val cleanedText = rawText.trim().replace(TRAILING_QUOTES_REGEX, "").trim()
            if (cleanedText.isEmpty() || MUSIC_SYMBOL_ONLY_REGEX.matches(cleanedText)) continue
            val mm = (startMs / 60_000L).toString().padStart(2, '0')
            val ss = ((startMs % 60_000L) / 1000L).toString().padStart(2, '0')
            val xx = ((startMs % 1000L) / 10L).toString().padStart(2, '0')
            lines.add("[$mm:$ss.$xx]$cleanedText")
        }

        val lrc = lines.joinToString("\n").trim()
        return lrc.ifEmpty { null }
    }

    internal fun mergeCandidates(a: List<AtvCandidate>, b: List<AtvCandidate>): List<AtvCandidate> {
        val seen = mutableSetOf<String>()
        val out = mutableListOf<AtvCandidate>()
        for (c in a + b) {
            if (seen.add(c.vid)) out.add(c)
        }
        return out
    }

    internal fun collectCandidates(search: JsonObject?): List<AtvCandidate> {
        val out = mutableListOf<AtvCandidate>()
        val seen = mutableSetOf<String>()
        fun add(
            vid: String?,
            titleText: String? = null,
            artistText: String? = null,
            durationMs: Long? = null,
            source: String = "shelf"
        ) {
            if (vid == null || !VIDEO_ID_REGEX.matches(vid) || !seen.add(vid)) return
            out.add(AtvCandidate(vid, titleText, artistText, durationMs, source))
        }

        val top = findKey(search, "musicCardShelfRenderer") as? JsonObject
        val topVid = ((top?.get("onTap") as? JsonObject)?.get("watchEndpoint") as? JsonObject)
            ?.get("videoId")?.jsonPrimitive?.contentOrNull
        add(topVid, source = "topCard")

        val shelf = findKey(search, "musicShelfRenderer") as? JsonObject
        val shelfContents = shelf?.get("contents") as? JsonArray
        if (shelfContents != null) {
            for (itemEl in shelfContents) {
                val item = itemEl as? JsonObject ?: continue
                val renderer = (item["musicResponsiveListItemRenderer"] as? JsonObject)
                    ?: (item["musicTwoColumnItemRenderer"] as? JsonObject)
                    ?: continue
                val playlistItemData = renderer["playlistItemData"] as? JsonObject
                val vid = playlistItemData?.get("videoId")?.jsonPrimitive?.contentOrNull
                    ?: ((renderer["navigationEndpoint"] as? JsonObject)?.get("watchEndpoint") as? JsonObject)
                        ?.get("videoId")?.jsonPrimitive?.contentOrNull
                    ?: ((renderer["doubleTapEndpoint"] as? JsonObject)?.get("watchEndpoint") as? JsonObject)
                        ?.get("videoId")?.jsonPrimitive?.contentOrNull
                val titleText = runsText(renderer["title"])
                val sub = runsText(renderer["subtitle"])
                val artistFromData = (playlistItemData?.get("artists") as? JsonArray)
                    ?.mapNotNull { (it as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull }
                    ?.filter { it.isNotBlank() }
                    ?.joinToString(", ")
                val artistText = if (!artistFromData.isNullOrBlank()) artistFromData else sub
                val durationMs = parseDurationMs(sub)
                    ?: playlistItemData?.get("durationMs")?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                add(vid, titleText = titleText, artistText = artistText, durationMs = durationMs, source = "shelf")
            }
        }

        val rawText = search?.toString() ?: "{}"
        for (m in VIDEO_ID_JSON_REGEX.findAll(rawText)) {
            add(m.groupValues[1], source = "sweep")
        }

        return out
    }

    internal fun rankCandidates(
        candidates: List<AtvCandidate>,
        safeTitle: String,
        safeArtist: String,
        durationSeconds: Int?
    ): List<AtvCandidate> {
        val titleN = norm(safeTitle)
        val artistN = norm(safeArtist)
        val targetMs = durationSeconds?.let { it * 1000L }

        return candidates.mapIndexed { idx, c ->
            var score = 0.0
            val t = norm(c.titleText.orEmpty())
            val a = norm(c.artistText.orEmpty())
            if (titleN.isNotEmpty() && t.isNotEmpty() && (t.contains(titleN) || titleN.contains(t))) score += 3.0
            if (artistN.isNotEmpty() && a.isNotEmpty() && a.contains(artistN)) score += 2.0
            if (targetMs != null && c.durationMs != null && abs(c.durationMs - targetMs) <= 5000L) score += 2.0
            if (c.source == "topCard") score += 1.0
            if (c.source == "shelf") score += 1.0
            score -= idx * 0.001
            c to score
        }.sortedByDescending { it.second }.map { it.first }
    }

    companion object {
        const val DEFAULT_API_KEY = "AIzaSyC1xlRQImGslL28Q8HqTqD_o-w-r2Q_Z4"
        const val DEFAULT_UA = "com.google.android.apps.youtube.music/7.21.50 (Linux; U; Android 14)"
        const val SEARCH_PARAMS_SONGS_ATV = "EgWKAQIIAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D"

        private val DELIMITERS = listOf(" – ", " — ", " - ", " // ", " | ")
        private val NOISE_REGEX = Regex(
            """\((?:official|audio|video|remastered|remaster|radio edit|edit|deluxe|version|feat\.|feat|ft\.|with|bonus|live|acoustic|anniversary|lyrics|lyric video|hd|4k|mv|topic|vevo).*?\)|\[.*?\]""",
            RegexOption.IGNORE_CASE
        )
        private val ARTIST_CLEAN_REGEX = Regex("""(\s*-\s*Topic|\s*VEVO|\s*Official)""", RegexOption.IGNORE_CASE)
        private val FEAT_REGEX = Regex("""(feat\.|ft\.).*""", RegexOption.IGNORE_CASE)
        private val TRAILING_QUOTES_REGEX = Regex(""""+$""")
        private val MUSIC_SYMBOL_ONLY_REGEX = Regex("""^[\s♪♫♬]+$""")
        private val VIDEO_ID_REGEX = Regex("""^[a-zA-Z0-9_-]{11}$""")
        private val VIDEO_ID_JSON_REGEX = Regex(""""videoId"\s*:\s*"([a-zA-Z0-9_-]{11})"""")
        private val NON_ALNUM_REGEX = Regex("""[^a-z0-9\s]""")
        private val MULTISPACE_REGEX = Regex("""\s+""")
        private val MM_SS_REGEX = Regex("""(\d+):(\d{2})""")

        fun cleanTitle(rawTitle: String?): String {
            if (rawTitle.isNullOrBlank()) return ""
            var title: String = rawTitle
            for (delim in DELIMITERS) {
                if (title.contains(delim)) {
                    val parts = title.split(delim)
                    if (parts.size == 2) title = parts[0].trim()
                }
            }
            return title.replace(NOISE_REGEX, "").trim()
        }

        fun cleanArtist(rawArtist: String?): String {
            if (rawArtist.isNullOrBlank()) return ""
            val artist = rawArtist
                .replace(ARTIST_CLEAN_REGEX, "")
                .replace(FEAT_REGEX, "")
                .substringBefore(',')
                .trim()
            return artist.ifEmpty { rawArtist.trim() }
        }

        private fun findKey(node: JsonElement?, key: String): JsonElement? {
            return when (node) {
                null -> null
                is JsonArray -> {
                    for (item in node) {
                        val hit = findKey(item, key)
                        if (hit != null) return hit
                    }
                    null
                }
                is JsonObject -> {
                    if (node.containsKey(key)) return node[key]
                    for (v in node.values) {
                        val hit = findKey(v, key)
                        if (hit != null) return hit
                    }
                    null
                }
                else -> null
            }
        }

        private fun runsText(node: JsonElement?): String {
            return when (node) {
                null -> ""
                is kotlinx.serialization.json.JsonPrimitive -> node.contentOrNull.orEmpty()
                is JsonObject -> {
                    val runs = node["runs"] as? JsonArray
                    if (runs != null) {
                        runs.joinToString("") { el ->
                            (el as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty()
                        }
                    } else {
                        node["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    }
                }
                else -> ""
            }
        }

        private fun norm(s: String): String =
            s.lowercase().replace(NON_ALNUM_REGEX, " ").replace(MULTISPACE_REGEX, " ").trim()

        private fun parseDurationMs(sub: String?): Long? {
            val m = MM_SS_REGEX.find(sub.orEmpty()) ?: return null
            val min = m.groupValues[1].toLongOrNull() ?: return null
            val sec = m.groupValues[2].toLongOrNull() ?: return null
            return (min * 60L + sec) * 1000L
        }
    }
}
