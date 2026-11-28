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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Anonymous GraphQL client for Amazon Music's Firefly catalog surface
 * (1:1 port of `amazon-catalog-engine/src/firefly.mjs`).
 */
class AmazonFireflyClient(
    private val httpClient: HttpClient,
    private val sessionManager: AmazonSessionManager,
    private val endpointOverride: String? = null,
    private val apiKeyOverride: String? = null,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    suspend fun query(
        gqlQuery: String,
        variables: JsonObject = buildJsonObject {},
        territory: String = "US"
    ): JsonObject? {
        val terr = territory.uppercase()
        val session = sessionManager.getSession(terr)
        val fireflyCfg = sessionManager.protocol.firefly
        val endpoint = endpointOverride ?: fireflyCfg.endpoint.ifBlank { DEFAULT_ENDPOINT }
        val apiKey = apiKeyOverride ?: fireflyCfg.anonymousApiKey.ifBlank { DEFAULT_ANON_API_KEY }
        val host = session.host.ifBlank { "https://music.amazon.com" }

        val bodyPayload = buildJsonObject {
            put("query", gqlQuery)
            put("variables", variables)
        }

        val response = httpClient.post(endpoint) {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.UserAgent, sessionManager.protocol.userAgent)
            header(HttpHeaders.Accept, "application/json")
            header(HttpHeaders.Origin, host)
            header(HttpHeaders.Referrer, "$host/")
            header("x-api-key", apiKey)
            header("x-amzn-device-id", session.deviceId)
            header("x-amzn-device-type", session.deviceType)
            header("x-amzn-session-id", session.sessionId)
            header("music-territory", session.musicTerritory)
            val csrf = session.csrf
            if (csrf != null && csrf.token.isNotBlank()) {
                header("csrf-token", csrf.token)
                header("csrf-rnd", csrf.rnd)
                header("csrf-ts", csrf.ts)
            }
            setBody(bodyPayload.toString())
        }

        if (!response.status.isSuccess()) {
            throw HttpStatusException(
                response.status.value,
                "Firefly GraphQL failed with HTTP ${response.status.value}"
            )
        }

        val root = json.parseToJsonElement(response.bodyAsText()).jsonObject
        return root["data"] as? JsonObject
    }

    suspend fun getAlbum(urlOrAsin: String, territory: String = "US"): AmazonAlbum? {
        val id = extractEntityId(urlOrAsin)
        if (id.isEmpty()) return null

        val data = query(ALBUM_QUERY, buildJsonObject { put("id", id) }, territory) ?: return null
        val alb = data["album"] as? JsonObject ?: return null

        val primaryArtist = (alb["contributingArtists"] as? JsonObject)
            ?.get("edges")?.let { it as? JsonArray }
            ?.firstOrNull()?.let { it as? JsonObject }
            ?.get("node") as? JsonObject

        val artistName = primaryArtist?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
        val artistId = primaryArtist?.get("id")?.jsonPrimitive?.contentOrNull.orEmpty()
        val artUrl = pickBestImage(alb["images"] as? JsonArray)
        val albumTitle = alb["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val albumId = alb["id"]?.jsonPrimitive?.contentOrNull.orEmpty()

        val rawTracks = (alb["tracks"] as? JsonArray).orEmpty().mapNotNull { el ->
            val t = el as? JsonObject ?: return@mapNotNull null
            RawAmazonItem(
                asin = t["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                title = t["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                durationNumber = t["duration"]?.jsonPrimitive?.doubleOrNull,
                durationRaw = t["duration"]?.jsonPrimitive?.contentOrNull,
                artistName = artistName,
                artistAsin = artistId,
                albumName = albumTitle,
                albumAsin = albumId,
                artOriginal = artUrl
            )
        }

        return AmazonMappers.mapAmazonAlbum(
            RawAmazonItem(
                asin = albumId,
                title = albumTitle,
                artistName = artistName,
                artistAsin = artistId,
                artOriginal = artUrl,
                releaseDate = alb["releaseDate"]?.jsonPrimitive?.contentOrNull,
                trackCount = alb["trackCount"]?.jsonPrimitive?.intOrNull,
                tracks = rawTracks
            )
        )
    }

    suspend fun getPlaylist(urlOrAsin: String, territory: String = "US", limit: Int = 100): AmazonPlaylist? {
        val id = extractEntityId(urlOrAsin)
        if (id.isEmpty()) return null

        val vars = buildJsonObject {
            put("id", id)
            put("limit", limit)
        }
        val data = query(PLAYLIST_QUERY, vars, territory) ?: return null
        val pl = data["playlist"] as? JsonObject ?: return null

        val artUrl = pickBestImage(pl["images"] as? JsonArray)
        val edges = (pl["tracks"] as? JsonObject)?.get("edges") as? JsonArray
        val rawTracks = edges.orEmpty().mapNotNull { edgeEl ->
            val node = (edgeEl as? JsonObject)?.get("node") as? JsonObject ?: return@mapNotNull null
            RawAmazonItem(
                asin = node["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                title = node["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                durationNumber = node["duration"]?.jsonPrimitive?.doubleOrNull,
                durationRaw = node["duration"]?.jsonPrimitive?.contentOrNull,
                artOriginal = artUrl
            )
        }

        val curatorName = (pl["curator"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
        return AmazonMappers.mapAmazonPlaylist(
            RawAmazonItem(
                asin = pl["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                title = pl["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                author = curatorName ?: "Amazon Music",
                description = pl["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                artOriginal = artUrl,
                trackCount = pl["trackCount"]?.jsonPrimitive?.intOrNull,
                tracks = rawTracks
            )
        )
    }

    suspend fun getArtist(urlOrAsin: String, territory: String = "US"): AmazonArtist? {
        val id = extractEntityId(urlOrAsin)
        if (id.isEmpty()) return null

        val data = query(ARTIST_QUERY, buildJsonObject { put("id", id) }, territory) ?: return null
        val art = data["artist"] as? JsonObject ?: return null

        return AmazonMappers.mapAmazonArtist(
            RawAmazonItem(
                asin = art["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                name = art["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                artOriginal = pickBestImage(art["images"] as? JsonArray)
            )
        )
    }

    companion object {
        private const val DEFAULT_ENDPOINT = "https://gql.music.amazon.com"
        private const val DEFAULT_ANON_API_KEY = "amzn1.application.5d9d979e3a5f4e8ea83bc8536b4fde0b"

        private val URL_ENTITY_REGEX = Regex(
            """/(?:albums|album|playlists|playlist|artists|artist|tracks|track)/([A-Z0-9]{8,14})""",
            RegexOption.IGNORE_CASE
        )
        private val URN_ENTITY_REGEX = Regex(
            """^amzn:(?:album|playlist|artist|track):([A-Z0-9]{8,14})$""",
            RegexOption.IGNORE_CASE
        )
        private val RAW_ENTITY_REGEX = Regex("""^[A-Z0-9]{8,14}$""", RegexOption.IGNORE_CASE)

        fun extractEntityId(urlOrId: String?): String {
            if (urlOrId.isNullOrBlank()) return ""
            val clean = urlOrId.trim()
            URL_ENTITY_REGEX.find(clean)?.groupValues?.getOrNull(1)?.let { return it }
            URN_ENTITY_REGEX.find(clean)?.groupValues?.getOrNull(1)?.let { return it }
            if (RAW_ENTITY_REGEX.matches(clean)) return clean
            return ""
        }

        private fun pickBestImage(images: JsonArray?): String {
            if (images == null || images.isEmpty()) return ""
            return images.mapNotNull { it as? JsonObject }
                .sortedWith(
                    compareByDescending<JsonObject> { obj ->
                        val w = obj["width"]?.jsonPrimitive?.intOrNull ?: 0
                        val h = obj["height"]?.jsonPrimitive?.intOrNull ?: 0
                        if (w > 0 && w == h) 1 else 0
                    }.thenByDescending { obj ->
                        obj["width"]?.jsonPrimitive?.intOrNull ?: 0
                    }
                )
                .firstOrNull()
                ?.get("url")?.jsonPrimitive?.contentOrNull
                .orEmpty()
        }

        private val ALBUM_QUERY = """
            query getAlbum(${'$'}id: String!) {
              album(id: ${'$'}id) {
                id
                title
                releaseDate
                trackCount
                duration
                images { url width height }
                contributingArtists { edges { node { id name } } }
                tracks { id title duration }
              }
            }
        """.trimIndent()

        private val PLAYLIST_QUERY = """
            query getPlaylist(${'$'}id: String!, ${'$'}limit: Float) {
              playlist(id: ${'$'}id) {
                id
                title
                description
                trackCount
                curator { name }
                images { url width height }
                tracks(limit: ${'$'}limit) {
                  edges {
                    node { id title duration }
                  }
                }
              }
            }
        """.trimIndent()

        private val ARTIST_QUERY = """
            query getArtist(${'$'}id: String!) {
              artist(id: ${'$'}id) {
                id
                name
                images { url width height }
              }
            }
        """.trimIndent()
    }
}
