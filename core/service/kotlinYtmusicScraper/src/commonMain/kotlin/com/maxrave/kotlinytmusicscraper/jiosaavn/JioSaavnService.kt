package com.maxrave.kotlinytmusicscraper.jiosaavn

import com.maxrave.ktorext.getEngine
import com.maxrave.logger.Logger
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A JioSaavn stream that cleared the matcher and the bitrate floor. */
data class SaavnResolved(
    val url: String,
    val kbps: Int?,
    /** The catalogue row the stream came from — the durable identity a caller may store. */
    val id: String = "",
)

/**
 * A transient JioSaavn failure — network error, HTTP 429/5xx, or an
 * unparseable response — as opposed to a clean catalogue miss (ADR-029
 * review): thrown by [JioSaavnService.resolve]/[JioSaavnService.getStreamById]
 * instead of returning null, so callers stamp transient (minutes) rather
 * than a persistent catalogue miss (hours) and never delete a proven
 * resolution over a network blip. Null remains the clean-miss signal only.
 */
class SaavnTransientException(
    message: String?,
    cause: Throwable? = null,
) : Exception(message, cause)

/** A decoded CDN URL and the bitrate it will really deliver. */
internal data class SaavnStream(
    val url: String,
    val kbps: Int?,
)

internal data class RawArtistMapItem(
    val id: String = "",
    val name: String = "",
)

internal data class RawArtistMap(
    val primaryArtists: List<RawArtistMapItem> = emptyList(),
)

internal data class RawMoreInfo(
    val albumId: String = "",
    val album: String = "",
    val encryptedMediaUrl: String = "",
    val duration: String = "",
    /** Whether a 320kbps rendition exists, as `"true"`/`"false"`. */
    val has320: String = "",
    val artistMap: RawArtistMap = RawArtistMap(),
) {
    val supports320: Boolean get() = has320.equals("true", ignoreCase = true)
}

internal data class RawSongItem(
    val id: String = "",
    val title: String = "",
    val image: String = "",
    val explicitContent: String = "",
    val moreInfo: RawMoreInfo = RawMoreInfo(),
) {
    val isExplicit: Boolean
        get() = explicitContent == "1" || explicitContent.equals("true", ignoreCase = true)
}

/**
 * Select the highest JioSaavn CDN rendition without losing URL parameters.
 * The `_320` rewrite happens only when [supports320] — asking the CDN for a
 * rendition the catalogue says does not exist serves nothing, and labelling
 * the offered 96 kbps file as 320 is how a player ends up displaying twice
 * the bitrate it fetched. An unrecognised URL keeps its offered bitrate
 * (null here) rather than claiming 320.
 */
internal fun selectBestSaavnStream(
    decryptedUrl: String,
    supports320: Boolean,
): SaavnStream? {
    if (decryptedUrl.isBlank()) return null
    val rendition =
        Regex(
            "_(48|96|160|320)\\.(mp4|aac|mp3)(?=[?#]|$)",
            RegexOption.IGNORE_CASE,
        ).find(decryptedUrl) ?: return SaavnStream(decryptedUrl, null)
    val offered = rendition.groupValues[1].toInt()
    if (!supports320) return SaavnStream(decryptedUrl, offered)
    val extension = rendition.groupValues[2]
    return SaavnStream(
        decryptedUrl.replaceRange(rendition.range, "_320.$extension"),
        320,
    )
}

/** Put uncensored catalogue rows ahead of their clean duplicates (stable). */
internal fun prioritizeExplicit(songs: List<RawSongItem>): List<RawSongItem> = songs.sortedByDescending { it.isExplicit }

internal fun RawSongItem.toCandidate(): JioSaavnMatcher.Candidate {
    val primaryArtists = moreInfo.artistMap.primaryArtists.joinToString(", ") { it.name }
    return JioSaavnMatcher.Candidate(
        id = id,
        title = title,
        artist = primaryArtists,
        album = moreInfo.album.ifBlank { null },
        durationSec = moreInfo.duration.toIntOrNull(),
        isExplicit = isExplicit,
    )
}

/**
 * JioSaavn catalogue client, ported from BitChord's `JioSaavnService` with
 * the Android-only pieces replaced: the shared Ktor engine from
 * `getEngine()` instead of an OkHttp client, manual JSON-tree decoding
 * instead of serialization models, and [DesCipher] instead of
 * `javax.crypto`. Base URL is plain text rather than base64-obfuscated.
 */
internal object JioSaavnService {
    internal const val TAG = "JioSaavn"
    private const val BASE_URL = "https://www.jiosaavn.com/api.php"

    /** Below this a JioSaavn stream only downgrades the YouTube stream it would replace. */
    const val MIN_USABLE_KBPS = 96

    /** Ranked rows opened per query before the query is conceded (BitChord `STREAM_ATTEMPTS`). */
    const val STREAM_ATTEMPTS = 3

    private val json =
        Json {
            isLenient = true
            ignoreUnknownKeys = true
        }

    private val client by lazy {
        HttpClient(getEngine()) {
            expectSuccess = false
            install(HttpTimeout) {
                requestTimeoutMillis = 6_000
                connectTimeoutMillis = 4_000
                socketTimeoutMillis = 6_000
            }
            defaultRequest {
                url(BASE_URL)
                header(HttpHeaders.Accept, "application/json")
                header(
                    HttpHeaders.UserAgent,
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36",
                )
                header("X-Forwarded-For", "49.36.0.1")
                header("X-Real-IP", "49.36.0.1")
                header(HttpHeaders.AcceptLanguage, "en-IN,en;q=0.9")
                header(HttpHeaders.Cookie, "explicit_content=1")
            }
        }
    }

    suspend fun searchSongs(query: String): List<RawSongItem> {
        val response =
            try {
                client.get {
                    parameter("__call", "search.getResults")
                    parameter("_format", "json")
                    parameter("_marker", "0")
                    parameter("api_version", "4")
                    parameter("ctx", "android")
                    parameter("q", query)
                    parameter("p", "1")
                    parameter("n", "10")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "JioSaavn search error: ${e.message}")
                throw SaavnTransientException("search network error: ${e.message}", e)
            }
        if (response.status != HttpStatusCode.OK) {
            Logger.w(TAG, "JioSaavn search failed: HTTP ${response.status.value}")
            throw SaavnTransientException("search HTTP ${response.status.value}")
        }
        try {
            return parseSearchResponse(response.bodyAsText())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "JioSaavn search parse error: ${e.message}")
            throw SaavnTransientException("search parse error: ${e.message}", e)
        }
    }

    suspend fun fetchSong(songId: String): RawSongItem? {
        val response =
            try {
                client.get {
                    parameter("__call", "song.getDetails")
                    parameter("_format", "json")
                    parameter("_marker", "0")
                    parameter("api_version", "4")
                    parameter("ctx", "android")
                    parameter("pids", songId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "JioSaavn getDetails error: ${e.message}")
                throw SaavnTransientException("getDetails network error: ${e.message}", e)
            }
        if (response.status != HttpStatusCode.OK) {
            Logger.w(TAG, "JioSaavn getDetails failed: HTTP ${response.status.value}")
            throw SaavnTransientException("getDetails HTTP ${response.status.value}")
        }
        try {
            return parseSongDetails(response.bodyAsText())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "JioSaavn getDetails parse error: ${e.message}")
            throw SaavnTransientException("getDetails parse error: ${e.message}", e)
        }
    }

    /**
     * Resolve [target] to a playable stream or null (clean catalogue miss);
     * transient network/HTTP/parse failures throw [SaavnTransientException]
     * when no query produced a usable stream (ADR-029). Each query asks once;
     * the matcher ranks every provable candidate, and up to
     * [STREAM_ATTEMPTS] of them are opened in confidence order: a row that
     * only offers a thin or unlabelled rendition refuses that row, not the
     * whole query (BitChord `streamBest`). The details call supplies the
     * encrypted URL only when the search row lacks it.
     */
    suspend fun resolve(target: JioSaavnMatcher.Target): SaavnResolved? {
        // Transient failures aggregate across queries (ADR-029): a later query
        // or a search-row-only candidate may still win; only when nothing
        // resolved does a seen transient rethrow instead of a clean miss.
        var sawTransient: SaavnTransientException? = null
        for (query in JioSaavnMatcher.queries(target)) {
            val raw =
                try {
                    prioritizeExplicit(searchSongs(query))
                } catch (e: SaavnTransientException) {
                    sawTransient = e
                    continue
                }
            if (raw.isEmpty()) continue
            val ranked = JioSaavnMatcher.rankedWithDiagnostics(raw.map { it.toCandidate() }, target)
            if (ranked.rejects.isNotEmpty()) {
                Logger.d(TAG, "JioSaavn matcher rejects for '${target.title}': ${ranked.rejects}")
            }
            if (ranked.ranked.isEmpty()) continue
            // Open ranked candidates in order, fetching details lazily per
            // candidate, until one offers a usable rendition.
            for (candidate in ranked.ranked.take(STREAM_ATTEMPTS)) {
                val rawPick = raw.firstOrNull { it.id == candidate.id } ?: continue
                // The search row usually already carries the encrypted URL and the
                // 320 flag; the details round-trip only fills gaps in that data.
                // A transient details failure falls back to the search row.
                val source =
                    if (hasCompleteStreamInfo(rawPick)) {
                        rawPick
                    } else {
                        try {
                            fetchSong(rawPick.id) ?: rawPick
                        } catch (e: SaavnTransientException) {
                            sawTransient = e
                            rawPick
                        }
                    }
                val stream = bestStream(source.moreInfo.encryptedMediaUrl, source.moreInfo.supports320)
                val resolved = firstUsableSaavnStream(listOf(candidate), mapOf(candidate.id to stream))
                if (resolved != null) {
                    Logger.i(
                        TAG,
                        "JioSaavn matched id=${resolved.id} artist='${candidate.artist}' " +
                            "kbps=${resolved.kbps} explicit=${candidate.isExplicit} for '${target.title}'",
                    )
                    return resolved
                }
            }
        }
        sawTransient?.let { throw it }
        return null
    }

    /**
     * The stream for a catalogue id directly, with no search and no matching —
     * the hot path for a previously proven resolution. Same usable floor as
     * [resolve]: a rendition at or below [MIN_USABLE_KBPS], or one whose
     * bitrate cannot be stated, is a miss.
     */
    suspend fun getStreamById(saavnId: String): SaavnResolved? {
        val raw = fetchSong(saavnId) ?: return null
        val stream = bestStream(raw.moreInfo.encryptedMediaUrl, raw.moreInfo.supports320) ?: return null
        if (stream.url.isBlank()) return null
        val kbps = stream.kbps
        if (kbps == null || kbps <= MIN_USABLE_KBPS) {
            Logger.d(TAG, "JioSaavn id $saavnId offered ${kbps}kbps; refusing")
            return null
        }
        return SaavnResolved(url = stream.url, kbps = kbps, id = saavnId)
    }

    private fun bestStream(
        encryptedUrl: String,
        supports320: Boolean,
    ): SaavnStream? {
        val decryptedUrl = DesCipher.decryptSaavnUrl(encryptedUrl)
        return selectBestSaavnStream(decryptedUrl, supports320)
    }

    internal fun parseSearchResponse(body: String): List<RawSongItem> {
        val root = json.parseToJsonElement(body).jsonObject
        val results = root["results"] as? JsonArray ?: return emptyList()
        return results.mapNotNull { (it as? JsonObject)?.let { parseRawSong(it) } }
    }

    /**
     * `song.getDetails` does not use the search envelope: it answers with a
     * map keyed by the requested id (or a `songs` array). Both shapes are
     * read so either endpoint changing its mind breaks only one call.
     */
    internal fun parseSongDetails(body: String): RawSongItem? {
        val root = json.parseToJsonElement(body).jsonObject
        val songElement =
            (root["songs"] as? JsonArray)?.firstOrNull() as? JsonObject
                ?: root.values.firstOrNull { it is JsonObject } as? JsonObject
                ?: return null
        return parseRawSong(songElement)
    }

    private fun parseRawSong(obj: JsonObject): RawSongItem {
        val moreInfo = obj["more_info"] as? JsonObject ?: JsonObject(emptyMap())
        return RawSongItem(
            id = obj.str("id"),
            title = obj.str("title"),
            image = obj.str("image"),
            explicitContent = obj.str("explicit_content"),
            moreInfo =
                RawMoreInfo(
                    albumId = moreInfo.str("album_id"),
                    album = moreInfo.str("album"),
                    encryptedMediaUrl = moreInfo.str("encrypted_media_url"),
                    duration = moreInfo.str("duration"),
                    has320 = moreInfo.str("320kbps"),
                    artistMap = RawArtistMap(primaryArtists = parseArtists(moreInfo)),
                ),
        )
    }

    /**
     * Primary artists arrive three ways depending on endpoint: a
     * `more_info.primary_artists` array, a nested
     * `more_info.artistMap.primary_artists` array (with an `artists`
     * sibling), or a comma-joined `primary_artists` string. All three are
     * read so a catalogue reshuffle degrades to fewer credits, not none.
     */
    private fun parseArtists(moreInfo: JsonObject): List<RawArtistMapItem> {
        fun JsonArray.toArtists(): List<RawArtistMapItem> =
            mapNotNull { item ->
                (item as? JsonObject)?.let { RawArtistMapItem(id = it.str("id"), name = it.str("name")) }
            }.filter { it.name.isNotBlank() }

        (moreInfo["primary_artists"] as? JsonArray)?.let { if (it.isNotEmpty()) return it.toArtists() }
        val artistMap = moreInfo["artistMap"] as? JsonObject
        (artistMap?.get("primary_artists") as? JsonArray)?.let { if (it.isNotEmpty()) return it.toArtists() }
        (artistMap?.get("artists") as? JsonArray)?.let { if (it.isNotEmpty()) return it.toArtists() }
        val asString = moreInfo.str("primary_artists")
        if (asString.isNotBlank()) {
            return asString.split(",").map { RawArtistMapItem(name = it.trim()) }.filter { it.name.isNotBlank() }
        }
        return emptyList()
    }

    private fun JsonObject.str(key: String): String = decodeHtmlEntities((this[key] as? JsonPrimitive)?.contentOrNull.orEmpty())
}

/**
 * The first ranked candidate whose decoded stream clears the usable floor:
 * a stated bitrate above [JioSaavnService.MIN_USABLE_KBPS]. A thin or
 * unlabelled rendition refuses only its own row — the caller moves to the
 * next ranked candidate. An unlabelled rendition can never pass the
 * caller's win policy, so it is skipped rather than settled for. Pure (the
 * streams are the caller's to fetch), so the attempt rule is unit-testable
 * without a network or a coroutine test harness.
 */
internal fun firstUsableSaavnStream(
    ranked: List<JioSaavnMatcher.Candidate>,
    streamsById: Map<String, SaavnStream?>,
): SaavnResolved? {
    for (candidate in ranked.take(JioSaavnService.STREAM_ATTEMPTS)) {
        val stream = streamsById[candidate.id] ?: continue
        if (stream.url.isBlank()) continue
        val kbps = stream.kbps
        if (kbps == null) {
            Logger.d(JioSaavnService.TAG, "JioSaavn offered an unlabelled rendition for '${candidate.title}'; refusing")
            continue
        }
        if (kbps <= JioSaavnService.MIN_USABLE_KBPS) {
            Logger.d(JioSaavnService.TAG, "JioSaavn only offered ${kbps}kbps for '${candidate.title}'; refusing")
            continue
        }
        return SaavnResolved(url = stream.url, kbps = kbps, id = candidate.id)
    }
    return null
}

/**
 * Whether a search row carries everything [bestStream] needs — encrypted URL
 * plus the catalogue's 320 flag — so [JioSaavnService.resolve] can skip the
 * details round-trip. Either field blank means the details call decides.
 */
internal fun hasCompleteStreamInfo(raw: RawSongItem): Boolean = raw.moreInfo.encryptedMediaUrl.isNotBlank() && raw.moreInfo.has320.isNotBlank()

/**
 * Decode the HTML entities JioSaavn's api.php leaves in its strings
 * (`&amp;`, `&quot;`, `&#039;`, ...). Undecoded, a title like
 * `Tom &amp; Jerry` normalizes to "tom and amp jerry" and the matcher
 * misses a track it could have proven. `&amp;` decodes last so
 * `&amp;quot;` stays the literal text `&quot;`, and numeric entities are
 * handled generically.
 */
internal fun decodeHtmlEntities(text: String): String {
    if (!text.contains('&')) return text
    var result =
        text
            .replace("&quot;", "\"")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&apos;", "'")
            .replace("&#039;", "'")
            .replace("&#39;", "'")
            .replace("&amp;", "&")
    result =
        NUMERIC_ENTITY.replace(result) { match ->
            match.groupValues[1]
                .toIntOrNull()
                ?.takeIf { it in 1..0xFFFF }
                ?.toChar()
                ?.toString()
                ?: match.value
        }
    return result
}

private val NUMERIC_ENTITY = Regex("&#(\\d+);")