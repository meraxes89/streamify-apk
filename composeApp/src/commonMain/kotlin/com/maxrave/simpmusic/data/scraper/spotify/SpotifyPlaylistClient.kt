package com.maxrave.simpmusic.data.scraper.spotify

import com.maxrave.simpmusic.data.scraper.ScrapedTrack
import com.maxrave.spotify.SpotifyClient
import com.maxrave.spotify.auth.SpotifyTotp
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.ExperimentalTime
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** One Spotify playlist track, normalised across embed and pathfinder response shapes. */
internal data class SpotifyPlaylistItem(
    val uri: String,
    val title: String,
    val artist: String,
    val durationSec: Int,
)

/** A single pathfinder page: normalised tracks plus the raw item count used for offset paging. */
internal data class SpotifyPlaylistPage(
    val name: String?,
    val totalCount: Int?,
    val items: List<SpotifyPlaylistItem>,
    val rawItemCount: Int,
)

/** Parsed Spotify embed `__NEXT_DATA__` payload (first up-to-100 tracks + anonymous session token). */
internal data class SpotifyEmbedPayload(
    val name: String?,
    val items: List<SpotifyPlaylistItem>,
    val accessToken: String?,
)

/** Internal aggregation result so pagination can be tested without the network. */
internal data class SpotifyPlaylistCollection(
    val name: String?,
    val items: List<SpotifyPlaylistItem>,
    val totalCount: Int?,
    val isPartial: Boolean,
    val error: String? = null,
)

/** Public boundary consumed by the playlist importer. */
data class SpotifyPlaylistFetch(
    val name: String?,
    val tracks: List<ScrapedTrack>,
    val totalCount: Int?,
    val isPartial: Boolean,
    val error: String? = null,
)

/** Seam over the anonymous Spotify web-player session, faked in tests. */
interface SpotifyPlaylistGateway {
    suspend fun fetchPlaylist(playlistId: String): SpotifyPlaylistFetch
}

/**
 * Retrieves a public Spotify playlist without any user cookie, token or login.
 *
 * Uses Metrolist's embed-first + Pathfinder v2 (`fetchPlaylistContents`) strategy:
 * 1. Fetch `open.spotify.com/embed/playlist/{id}` once to get metadata, up to 100 tracks,
 *    and the embed session's anonymous `accessToken` (no TOTP or `/api/token` needed).
 * 2. If the playlist has <= 100 tracks, return immediately in a single HTTP request.
 * 3. If it has 100+ tracks, exchange a cached `clienttoken` and page Pathfinder v2
 *    `fetchPlaylistContents` from `offset = 100` onward.
 * 4. If the embed lacks an `accessToken` or Pathfinder v2 fails before advancing, fall back
 *    to the TOTP-minted Pathfinder v1 `fetchPlaylist` path.
 *
 * See ADR-022 (superseding ADR-021).
 */
@OptIn(ExperimentalTime::class, ExperimentalUuidApi::class)
internal class SpotifyAnonymousPlaylistClient(
    private val httpClient: HttpClient,
    private val spotifyClient: SpotifyClient = SpotifyClient(),
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : SpotifyPlaylistGateway {
    private val sessionMutex = Mutex()
    private val clientTokenMutex = Mutex()
    private var session: WebSession? = null
    private var cachedClientToken: String? = null
    private var clientTokenExpiresAtMs: Long = 0L

    override suspend fun fetchPlaylist(playlistId: String): SpotifyPlaylistFetch {
        val embed = runCatching { fetchEmbedPayload(playlistId) }.getOrNull()
        val collection =
            if (embed != null && embed.items.isNotEmpty()) {
                if (embed.items.size < SPOTIFY_EMBED_CAP) {
                    SpotifyPlaylistCollection(
                        name = embed.name,
                        items = embed.items,
                        totalCount = embed.items.size,
                        isPartial = false,
                    )
                } else if (!embed.accessToken.isNullOrBlank()) {
                    val v2Collection =
                        collectSpotifyPlaylist(
                            pageSize = PATHFINDER_V2_PAGE_SIZE,
                            initialOffset = embed.items.size,
                            initialName = embed.name,
                            initialItems = embed.items,
                        ) { offset, limit ->
                            fetchPathfinderV2Page(playlistId, offset, limit, embed.accessToken)
                        }
                    if (v2Collection.items.size > embed.items.size || !v2Collection.isPartial) {
                        v2Collection
                    } else {
                        // Pathfinder v2 failed on the first continuation page; try TOTP v1 from offset=100.
                        val fallback =
                            collectSpotifyPlaylist(
                                pageSize = SPOTIFY_PAGE_SIZE,
                                initialOffset = embed.items.size,
                                initialName = embed.name,
                                initialItems = embed.items,
                            ) { offset, limit ->
                                fetchPageV1(playlistId, offset, limit)
                            }
                        if (fallback.items.size > v2Collection.items.size || !fallback.isPartial) {
                            fallback
                        } else {
                            v2Collection
                        }
                    }
                } else {
                    collectSpotifyPlaylist(
                        pageSize = SPOTIFY_PAGE_SIZE,
                        initialOffset = embed.items.size,
                        initialName = embed.name,
                        initialItems = embed.items,
                    ) { offset, limit ->
                        fetchPageV1(playlistId, offset, limit)
                    }
                }
            } else {
                collectSpotifyPlaylist { offset, limit ->
                    fetchPageV1(playlistId, offset, limit)
                }
            }

        return SpotifyPlaylistFetch(
            name = collection.name,
            tracks =
                collection.items.map {
                    ScrapedTrack(title = it.title, artist = it.artist, durationSec = it.durationSec)
                },
            totalCount = collection.totalCount,
            isPartial = collection.isPartial,
            error = collection.error,
        )
    }

    private suspend fun fetchEmbedPayload(playlistId: String): SpotifyEmbedPayload? {
        val response =
            httpClient.get("https://open.spotify.com/embed/playlist/$playlistId") {
                header(HttpHeaders.UserAgent, METROLIST_UA)
                header(HttpHeaders.Accept, "text/html")
            }
        if (response.status.value !in 200..299) return null
        return parseSpotifyEmbedPage(response.bodyAsText())
    }

    private suspend fun ensureEmbedClientToken(): String =
        clientTokenMutex.withLock {
            val currentTime = now()
            cachedClientToken?.let { token ->
                if (currentTime < clientTokenExpiresAtMs) return@withLock token
            }
            val payload =
                buildJsonObject {
                    put(
                        "client_data",
                        buildJsonObject {
                            put("client_version", APP_VERSION)
                            put("client_id", WEB_CLIENT_ID)
                            put(
                                "js_sdk_data",
                                buildJsonObject {
                                    put("device_brand", "unknown")
                                    put("device_model", "unknown")
                                    put("os", "android")
                                    put("os_version", "unknown")
                                    put("device_id", Uuid.random().toString())
                                    put("device_type", "computer")
                                },
                            )
                        },
                    )
                }
            val response =
                httpClient.post(CLIENT_TOKEN_URL) {
                    header(HttpHeaders.UserAgent, METROLIST_UA)
                    header(HttpHeaders.Accept, ContentType.Application.Json.toString())
                    header(HttpHeaders.Origin, "https://open.spotify.com")
                    header(HttpHeaders.Referrer, "https://open.spotify.com/")
                    contentType(ContentType.Application.Json)
                    setBody(payload.toString())
                }
            if (response.status.value !in 200..299) {
                throw IllegalStateException("Spotify client token request failed (${response.status.value})")
            }
            val root = jsonParser.parseToJsonElement(response.bodyAsText()).jsonObject
            val grantedToken =
                root["granted_token"]?.jsonObject
                    ?: throw IllegalStateException("Spotify client token missing from response")
            val token =
                grantedToken["token"]?.jsonPrimitive?.contentOrNull
                    ?: throw IllegalStateException("Spotify client token missing from response")
            val expiresAfterSec =
                grantedToken["expires_after_seconds"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                    ?: DEFAULT_CLIENT_TOKEN_LIFETIME_SEC
            cachedClientToken = token
            clientTokenExpiresAtMs = currentTime + (expiresAfterSec * 1000L) - 60_000L
            token
        }

    private suspend fun fetchPathfinderV2Page(
        playlistId: String,
        offset: Int,
        limit: Int,
        accessToken: String,
    ): SpotifyPlaylistPage {
        val clientToken = ensureEmbedClientToken()
        val requestBody =
            buildJsonObject {
                put("operationName", "fetchPlaylistContents")
                put(
                    "variables",
                    buildJsonObject {
                        put("uri", "spotify:playlist:$playlistId")
                        put("offset", offset)
                        put("limit", limit)
                        put("includeEpisodeContentRatingsV2", true)
                    },
                )
                put(
                    "extensions",
                    buildJsonObject {
                        put(
                            "persistedQuery",
                            buildJsonObject {
                                put("version", 1)
                                put("sha256Hash", PLAYLIST_CONTENTS_HASH)
                            },
                        )
                    },
                )
            }

        var rateLimitRetries = 0
        while (true) {
            val response =
                httpClient.post(PATHFINDER_V2_URL) {
                    header(HttpHeaders.Authorization, "Bearer $accessToken")
                    header("client-token", clientToken)
                    header(HttpHeaders.Accept, "application/json")
                    header(HttpHeaders.Origin, "https://open.spotify.com")
                    header(HttpHeaders.Referrer, "https://open.spotify.com/")
                    header("app-platform", "WebPlayer")
                    header("spotify-app-version", APP_VERSION)
                    header(HttpHeaders.UserAgent, METROLIST_UA)
                    contentType(ContentType.Application.Json)
                    setBody(requestBody.toString())
                }
            if (response.status.value == 429) {
                val retryAfter = response.headers[HttpHeaders.RetryAfter]?.toLongOrNull() ?: 2L
                if (retryAfter in 1..5 && rateLimitRetries++ < 2) {
                    delay((retryAfter * 1000L).milliseconds)
                    continue
                }
                throw IllegalStateException("Spotify playlist request rate limited (429)")
            }
            if (response.status.value !in 200..299) {
                throw IllegalStateException("Spotify pathfinder v2 failed (${response.status.value})")
            }
            val root = jsonParser.parseToJsonElement(response.bodyAsText()).jsonObject
            val page = parseSpotifyPlaylistPage(root)
            if (page.rawItemCount == 0 && root["errors"]?.jsonArray?.isNotEmpty() == true) {
                val message = root["errors"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
                throw IllegalStateException(message ?: "Spotify playlist query was rejected")
            }
            return page
        }
    }

    private suspend fun fetchPageV1(
        playlistId: String,
        offset: Int,
        limit: Int,
    ): SpotifyPlaylistPage {
        var active = ensureSession()
        var response = requestPageV1(playlistId, offset, limit, active)
        if (response.status == 401) {
            invalidateSession(active)
            active = ensureSession()
            response = requestPageV1(playlistId, offset, limit, active)
        }
        if (response.status !in 200..299) {
            throw IllegalStateException("Spotify playlist request failed (${response.status})")
        }
        val root = jsonParser.parseToJsonElement(response.body).jsonObject
        val page = parseSpotifyPlaylistPage(root)
        if (page.rawItemCount == 0 && root["errors"]?.jsonArray?.isNotEmpty() == true) {
            val message = root["errors"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
            throw IllegalStateException(message ?: "Spotify playlist query was rejected")
        }
        return page
    }

    private suspend fun requestPageV1(
        playlistId: String,
        offset: Int,
        limit: Int,
        session: WebSession,
    ): PageResponse {
        var last: PageResponse? = null
        for (hash in FETCH_PLAYLIST_HASHES) {
            val payload =
                buildJsonObject {
                    put(
                        "variables",
                        buildJsonObject {
                            put("uri", "spotify:playlist:$playlistId")
                            put("offset", offset)
                            put("limit", limit)
                            put("enableWatchFeedEntrypoint", false)
                        },
                    )
                    put("operationName", "fetchPlaylist")
                    put(
                        "extensions",
                        buildJsonObject {
                            put(
                                "persistedQuery",
                                buildJsonObject {
                                    put("version", 1)
                                    put("sha256Hash", hash)
                                },
                            )
                        },
                    )
                }
            val response =
                httpClient.post(PATHFINDER_V1_URL) {
                    header("Authorization", "Bearer ${session.accessToken}")
                    header("Client-Token", session.clientToken)
                    header("App-Platform", "WebPlayer")
                    header("Accept", "application/json")
                    contentType(ContentType.Application.Json)
                    setBody(payload.toString())
                }
            val body = response.bodyAsText()
            val current = PageResponse(response.status.value, body)
            last = current
            if (!isPersistedQueryRejected(body)) return current
        }
        return last ?: PageResponse(0, "")
    }

    private fun isPersistedQueryRejected(body: String): Boolean =
        runCatching {
            jsonParser.parseToJsonElement(body).jsonObject["errors"]?.jsonArray?.any { error ->
                val errorObject = error as? JsonObject ?: return@any false
                val message = errorObject["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val code =
                    (errorObject["extensions"] as? JsonObject)
                        ?.get("code")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
                message.contains("persisted", ignoreCase = true) ||
                    message.contains("sha256", ignoreCase = true) ||
                    code.contains("persisted", ignoreCase = true)
            } == true
        }.getOrDefault(false)

    private suspend fun ensureSession(): WebSession =
        sessionMutex.withLock {
            session?.let { cached ->
                if (now() < cached.expiresAt - SESSION_EXPIRY_MARGIN_MS) return@withLock cached
            }
            val token = fetchAnonymousToken()
            val clientToken = fetchClientToken()
            WebSession(token.accessToken, clientToken, token.expiresAt).also { session = it }
        }

    private suspend fun invalidateSession(expected: WebSession) {
        sessionMutex.withLock {
            if (session === expected) session = null
        }
    }

    private suspend fun fetchAnonymousToken(): AnonymousToken {
        val (version, cipher) = latestTotpSecret()
        val otp = SpotifyTotp.at(now(), version to cipher)
        val body =
            httpClient
                .get("https://open.spotify.com/api/token") {
                    header("User-Agent", USER_AGENT)
                    header("Accept", "application/json")
                    parameter("reason", "init")
                    parameter("productType", "web-player")
                    parameter("totp", otp)
                    parameter("totpServer", otp)
                    parameter("totpVer", version)
                }.bodyAsText()
        val root = jsonParser.parseToJsonElement(body).jsonObject
        val accessToken =
            root["accessToken"]?.jsonPrimitive?.contentOrNull
                ?: throw IllegalStateException("Spotify anonymous token unavailable")
        val expiresAt =
            root["accessTokenExpirationTimestampMs"]?.jsonPrimitive?.longOrNull
                ?: (now() + DEFAULT_TOKEN_LIFETIME_MS)
        return AnonymousToken(accessToken, expiresAt)
    }

    private suspend fun fetchClientToken(): String {
        val response = spotifyClient.getSpotifyClientToken()
        if (response.status.value !in 200..299) {
            throw IllegalStateException("Spotify client token request failed (${response.status.value})")
        }
        return response
            .bodyAsText()
            .let { jsonParser.parseToJsonElement(it).jsonObject }
            .let { it["granted_token"]?.jsonObject?.get("token")?.jsonPrimitive?.contentOrNull }
            ?: throw IllegalStateException("Spotify client token missing from response")
    }

    private suspend fun latestTotpSecret(): Pair<Int, List<Int>> =
        runCatching {
            jsonParser
                .parseToJsonElement(spotifyClient.getSpotifyLastestTotpSecret().bodyAsText())
                .jsonObject
                .entries
                .mapNotNull { (version, cipher) ->
                    version.toIntOrNull()?.let { it to cipher.jsonArray.mapNotNull { b -> b.jsonPrimitive.intOrNull } }
                }.maxByOrNull { it.first }
        }.getOrNull()
            ?: (FALLBACK_TOTP_VERSION to FALLBACK_TOTP_SECRET)

    private data class AnonymousToken(val accessToken: String, val expiresAt: Long)

    private data class WebSession(val accessToken: String, val clientToken: String, val expiresAt: Long)

    private data class PageResponse(val status: Int, val body: String)

    private companion object {
        val jsonParser =
            Json {
                ignoreUnknownKeys = true
                isLenient = true
            }
        const val SPOTIFY_EMBED_CAP = 100
        const val PATHFINDER_V2_URL = "https://api-partner.spotify.com/pathfinder/v2/query"
        const val PATHFINDER_V1_URL = "https://api-partner.spotify.com/pathfinder/v1/query"
        const val CLIENT_TOKEN_URL = "https://clienttoken.spotify.com/v1/clienttoken"
        const val WEB_CLIENT_ID = "d8a5ed958d274c2e8ee717e6a4b0971d"
        const val APP_VERSION = "1.2.96.390.gd46a85db"
        const val PLAYLIST_CONTENTS_HASH = "e4b2953f160e58e38ac025d79b5a9b3aceee5c4c716598e9830bfceb69faff5f"
        const val PATHFINDER_V2_PAGE_SIZE = 50
        const val DEFAULT_CLIENT_TOKEN_LIFETIME_SEC = 1_209_600L
        const val METROLIST_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
        const val SESSION_EXPIRY_MARGIN_MS = 30_000L
        const val DEFAULT_TOKEN_LIFETIME_MS = 50 * 60_000L
        const val FALLBACK_TOTP_VERSION = 61
        val FALLBACK_TOTP_SECRET =
            listOf(
                44, 55, 47, 42, 70, 40, 34, 114, 76, 74, 50, 111, 120, 97,
                75, 76, 94, 102, 43, 69, 49, 120, 118, 80, 64, 78,
            )

        // Current web-player bundle hash first, previous one as a rotation fallback.
        val FETCH_PLAYLIST_HASHES =
            listOf(
                "9d10e82a075b6d371a5a8161fc8b1b802ca55971d52bb79d127a0251a432c57e",
                "bb67e0af06e8d6f52b531f97468ee4acd44cd0f82b988e15c2ea47b1148efc77",
            )
    }
}

internal const val SPOTIFY_PAGE_SIZE = 100
internal const val SPOTIFY_MAX_TRACKS = 5000

private val embedJsonParser =
    Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

private val NEXT_DATA_REGEX =
    Regex("""<script id="__NEXT_DATA__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)

/** Parses Spotify's `/embed/playlist/{id}` HTML for up to 100 tracks and its session access token. */
internal fun parseSpotifyEmbedPage(html: String): SpotifyEmbedPayload? {
    val scriptMatch = NEXT_DATA_REGEX.find(html) ?: return null
    val root =
        runCatching { embedJsonParser.parseToJsonElement(scriptMatch.groupValues[1]).jsonObject }
            .getOrNull() ?: return null
    val state =
        root["props"]
            ?.jsonObject
            ?.get("pageProps")
            ?.jsonObject
            ?.get("state")
            ?.jsonObject
            ?: return null
    val entity = state["data"]?.jsonObject?.get("entity")?.jsonObject ?: return null
    val name =
        entity["name"]?.jsonPrimitive?.contentOrNull
            ?: entity["title"]?.jsonPrimitive?.contentOrNull
    val accessToken =
        state["settings"]
            ?.jsonObject
            ?.get("session")
            ?.jsonObject
            ?.get("accessToken")
            ?.jsonPrimitive
            ?.contentOrNull
            ?.takeIf { it.isNotBlank() }

    val trackList = entity["trackList"]?.jsonArray ?: JsonArray(emptyList())
    val items =
        trackList.mapIndexedNotNull { index, element ->
            val obj = element as? JsonObject ?: return@mapIndexedNotNull null
            val title =
                obj["title"]?.jsonPrimitive?.contentOrNull?.trim()
                    ?: obj["name"]?.jsonPrimitive?.contentOrNull?.trim()
                    ?: ""
            if (title.isBlank()) return@mapIndexedNotNull null
            val subtitle =
                obj["subtitle"]?.jsonPrimitive?.contentOrNull
                    ?: obj["artist"]?.jsonPrimitive?.contentOrNull
                    ?: ""
            val artist = subtitle.replace('\u00A0', ' ').trim().ifBlank { "Unknown Artist" }
            val durationSec = ((obj["duration"]?.jsonPrimitive?.longOrNull ?: 0L) / 1000L).toInt()
            val uri = obj["uri"]?.jsonPrimitive?.contentOrNull ?: "embed:$index:$title|$artist"
            SpotifyPlaylistItem(uri = uri, title = title, artist = artist, durationSec = durationSec)
        }
    return SpotifyEmbedPayload(name = name, items = items, accessToken = accessToken)
}

/**
 * Pages a playlist through [fetchPage] until the reported total is reached, a page comes
 * back empty, or [maxTracks] is hit. Entries keep playlist order, including repeated tracks.
 * A failure after some pages were already collected returns what was collected with
 * `isPartial = true`.
 */
internal suspend fun collectSpotifyPlaylist(
    pageSize: Int = SPOTIFY_PAGE_SIZE,
    maxTracks: Int = SPOTIFY_MAX_TRACKS,
    initialOffset: Int = 0,
    initialName: String? = null,
    initialItems: List<SpotifyPlaylistItem> = emptyList(),
    fetchPage: suspend (offset: Int, limit: Int) -> SpotifyPlaylistPage,
): SpotifyPlaylistCollection {
    var name: String? = initialName
    var totalCount: Int? = null
    var offset = initialOffset
    var error: String? = null
    val collected = initialItems.toMutableList()
    try {
        // The offset guard also stops an all-episodes playlist, where `collected` never grows.
        while (collected.size < maxTracks && offset < maxTracks * 2) {
            val page = fetchPage(offset, pageSize)
            name = page.name ?: name
            totalCount = page.totalCount ?: totalCount
            collected.addAll(page.items)
            offset += page.rawItemCount
            if (page.rawItemCount == 0) break
            if (totalCount != null && offset >= totalCount) break
        }
    } catch (e: Exception) {
        error = e.message ?: e::class.simpleName
    }
    val complete = totalCount == null || offset >= totalCount
    val capped =
        collected.size > maxTracks ||
            (collected.size >= maxTracks && (totalCount == null || offset < totalCount))
    return SpotifyPlaylistCollection(
        name = name,
        items = collected.take(maxTracks),
        totalCount = totalCount,
        isPartial = error != null || !complete || capped,
        error = error,
    )
}

/** Parses pathfinder `fetchPlaylist` or `fetchPlaylistContents` payload into one page. */
internal fun parseSpotifyPlaylistPage(root: JsonObject): SpotifyPlaylistPage {
    val playlist =
        root["data"]?.jsonObject?.get("playlistV2")?.jsonObject
            ?: return SpotifyPlaylistPage(name = null, totalCount = null, items = emptyList(), rawItemCount = 0)
    val name = playlist["name"]?.jsonPrimitive?.contentOrNull
    val content = playlist["content"]?.jsonObject
    val totalCount = content?.get("totalCount")?.jsonPrimitive?.intOrNull
    val rawItems =
        content?.get("items")?.jsonArray
            ?: return SpotifyPlaylistPage(name = name, totalCount = totalCount, items = emptyList(), rawItemCount = 0)
    return SpotifyPlaylistPage(
        name = name,
        totalCount = totalCount,
        items = rawItems.mapNotNull(::parseSpotifyPlaylistItem),
        rawItemCount = rawItems.size,
    )
}

private fun parseSpotifyPlaylistItem(element: JsonElement): SpotifyPlaylistItem? {
    val entry = element as? JsonObject ?: return null
    val wrapper = (entry["itemV2"] as? JsonObject) ?: (entry["track"] as? JsonObject) ?: entry
    val data = (wrapper["data"] as? JsonObject) ?: wrapper
    val typename = (data["__typename"] as? JsonPrimitive)?.contentOrNull
    if (typename != null && typename != "Track") return null
    val uri =
        (data["uri"] as? JsonPrimitive)?.contentOrNull
            ?: (wrapper["_uri"] as? JsonPrimitive)?.contentOrNull
            ?: (wrapper["uri"] as? JsonPrimitive)?.contentOrNull
    if (uri?.startsWith("spotify:local:") == true) return null
    val title = (data["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    if (title.isBlank()) return null
    val artistNames =
        ((data["artists"] as? JsonObject)?.get("items") as? JsonArray).orEmpty().mapNotNull { artist ->
            val profile = (artist as? JsonObject)?.get("profile") as? JsonObject
            (profile?.get("name") as? JsonPrimitive)?.contentOrNull
        }
    val artist =
        artistNames
            .joinToString(", ")
            .replace('\u00A0', ' ')
            .trim()
            .ifBlank { "Unknown Artist" }
    val durationMs =
        (((data["trackDuration"] as? JsonObject)?.get("totalMilliseconds")) as? JsonPrimitive)?.longOrNull
            ?: (((data["duration"] as? JsonObject)?.get("totalMilliseconds")) as? JsonPrimitive)?.longOrNull
            ?: 0L
    return SpotifyPlaylistItem(
        uri = uri ?: "$title|$artist",
        title = title,
        artist = artist,
        durationSec = (durationMs / 1000L).toInt(),
    )
}
