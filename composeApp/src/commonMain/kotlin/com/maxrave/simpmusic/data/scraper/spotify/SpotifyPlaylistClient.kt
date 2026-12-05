package com.maxrave.simpmusic.data.scraper.spotify

import com.maxrave.spotify.SpotifyClient
import com.maxrave.spotify.auth.SpotifyTotp
import com.maxrave.simpmusic.data.scraper.ScrapedTrack
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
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
import kotlin.time.ExperimentalTime

/** One Spotify playlist track, normalised across the pathfinder response shape. */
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
 * It mints Spotify's own anonymous web-player session (TOTP-protected) and pages the
 * web player's pathfinder `fetchPlaylist` query. See ADR-021.
 */
@OptIn(ExperimentalTime::class)
internal class SpotifyAnonymousPlaylistClient(
    private val httpClient: HttpClient,
    private val spotifyClient: SpotifyClient = SpotifyClient(),
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : SpotifyPlaylistGateway {
    private val sessionMutex = Mutex()
    private var session: WebSession? = null

    override suspend fun fetchPlaylist(playlistId: String): SpotifyPlaylistFetch {
        val collection =
            collectSpotifyPlaylist { offset, limit ->
                fetchPage(playlistId, offset, limit)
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

    private suspend fun fetchPage(
        playlistId: String,
        offset: Int,
        limit: Int,
    ): SpotifyPlaylistPage {
        var active = ensureSession()
        var response = requestPage(playlistId, offset, limit, active)
        if (response.status == 401) {
            invalidateSession(active)
            active = ensureSession()
            response = requestPage(playlistId, offset, limit, active)
        }
        if (response.status !in 200..299) {
            throw IllegalStateException("Spotify playlist request failed (${response.status})")
        }
        val root = Json.parseToJsonElement(response.body).jsonObject
        val page = parseSpotifyPlaylistPage(root)
        if (page.rawItemCount == 0 && root["errors"]?.jsonArray?.isNotEmpty() == true) {
            val message = root["errors"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
            throw IllegalStateException(message ?: "Spotify playlist query was rejected")
        }
        return page
    }

    private suspend fun requestPage(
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
                httpClient.post(PATHFINDER_URL) {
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
            Json.parseToJsonElement(body).jsonObject["errors"]?.jsonArray?.any { error ->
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
        val root = Json.parseToJsonElement(body).jsonObject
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
            .let { Json.parseToJsonElement(it).jsonObject }
            .let { it["granted_token"]?.jsonObject?.get("token")?.jsonPrimitive?.contentOrNull }
            ?: throw IllegalStateException("Spotify client token missing from response")
    }

    private suspend fun latestTotpSecret(): Pair<Int, List<Int>> =
        runCatching {
            Json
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
        const val PATHFINDER_URL = "https://api-partner.spotify.com/pathfinder/v1/query"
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

/**
 * Pages a playlist through [fetchPage] until the reported total is reached, a page comes
 * back empty, or [maxTracks] is hit. Entries keep playlist order, including repeated tracks.
 * A failure after some pages were already collected returns what was collected with
 * `isPartial = true`.
 */
internal suspend fun collectSpotifyPlaylist(
    pageSize: Int = SPOTIFY_PAGE_SIZE,
    maxTracks: Int = SPOTIFY_MAX_TRACKS,
    fetchPage: suspend (offset: Int, limit: Int) -> SpotifyPlaylistPage,
): SpotifyPlaylistCollection {
    var name: String? = null
    var totalCount: Int? = null
    var offset = 0
    var error: String? = null
    val collected = mutableListOf<SpotifyPlaylistItem>()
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

/** Parses the web worker's pathfinder `fetchPlaylist` payload into one page. */
internal fun parseSpotifyPlaylistPage(root: JsonObject): SpotifyPlaylistPage {
    val playlist = root["data"]?.jsonObject?.get("playlistV2")?.jsonObject
        ?: return SpotifyPlaylistPage(name = null, totalCount = null, items = emptyList(), rawItemCount = 0)
    val name = playlist["name"]?.jsonPrimitive?.contentOrNull
    val content = playlist["content"]?.jsonObject
    val totalCount = content?.get("totalCount")?.jsonPrimitive?.intOrNull
    val rawItems = content?.get("items")?.jsonArray
        ?: return SpotifyPlaylistPage(name = name, totalCount = totalCount, items = emptyList(), rawItemCount = 0)
    return SpotifyPlaylistPage(
        name = name,
        totalCount = totalCount,
        items = rawItems.mapNotNull(::parseSpotifyPlaylistItem),
        rawItemCount = rawItems.size,
    )
}

private fun parseSpotifyPlaylistItem(element: JsonElement): SpotifyPlaylistItem? {
    val data =
        ((element as? JsonObject)?.get("itemV2") as? JsonObject)?.get("data") as? JsonObject
            ?: return null
    if ((data["__typename"] as? JsonPrimitive)?.contentOrNull != "Track") return null
    val title = (data["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    if (title.isBlank()) return null
    val artistNames =
        ((data["artists"] as? JsonObject)?.get("items") as? JsonArray).orEmpty().mapNotNull { artist ->
            val profile = (artist as? JsonObject)?.get("profile") as? JsonObject
            (profile?.get("name") as? JsonPrimitive)?.contentOrNull
        }
    val artist = artistNames.joinToString(", ").ifBlank { "Unknown Artist" }
    val durationMs =
        (((data["trackDuration"] as? JsonObject)?.get("totalMilliseconds")) as? JsonPrimitive)?.longOrNull ?: 0L
    val uri = (data["uri"] as? JsonPrimitive)?.contentOrNull ?: "$title|$artist"
    return SpotifyPlaylistItem(uri = uri, title = title, artist = artist, durationSec = (durationMs / 1000L).toInt())
}
