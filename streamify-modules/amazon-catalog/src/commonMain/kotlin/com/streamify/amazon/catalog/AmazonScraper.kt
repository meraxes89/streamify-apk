package com.streamify.amazon.catalog

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

sealed class AmazonScrapedEntity {
    data class Track(val value: AmazonTrack) : AmazonScrapedEntity()
    data class Album(val value: AmazonAlbum) : AmazonScrapedEntity()
    data class Playlist(val value: AmazonPlaylist) : AmazonScrapedEntity()
    data class HydrationState(val raw: JsonObject) : AmazonScrapedEntity()
}

/**
 * Fallback Tiers 2 & 3 HTML scraper for public Amazon Music web URLs
 * (1:1 port of `amazon-catalog-engine/src/scraper.mjs`).
 */
class AmazonScraper(
    private val httpClient: HttpClient,
    private val userAgent: String = AmazonProtocol.DEFAULT_USER_AGENT,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    suspend fun scrapeUrl(url: String): AmazonScrapedEntity? {
        if (url.isBlank()) throw IllegalArgumentException("Valid Amazon Music URL is required")

        val response = httpClient.get(url) {
            header(HttpHeaders.UserAgent, userAgent)
            header(HttpHeaders.Accept, "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8")
            header(HttpHeaders.AcceptLanguage, "en-US,en;q=0.9")
        }

        if (!response.status.isSuccess()) {
            throw HttpStatusException(
                response.status.value,
                "Scraper fetch failed with HTTP ${response.status.value} on $url"
            )
        }

        return parseHtml(response.bodyAsText(), url)
    }

    fun parseHtml(html: String, sourceUrl: String = ""): AmazonScrapedEntity? {
        extractJsonLd(html)?.let { jsonLd ->
            mapJsonLd(jsonLd, sourceUrl)?.let { return it }
        }
        extractHydrationState(html)?.let { return AmazonScrapedEntity.HydrationState(it) }
        return extractMetaTags(html, sourceUrl)
    }

    private fun extractJsonLd(html: String): JsonObject? {
        for (match in JSON_LD_REGEX.findAll(html)) {
            val raw = match.groupValues.getOrNull(1) ?: continue
            try {
                val obj = json.parseToJsonElement(raw) as? JsonObject ?: continue
                if (obj.containsKey("@type") || obj.containsKey("itemListElement")) {
                    return obj
                }
            } catch (_: Throwable) {
                // ignore malformed ld+json block
            }
        }
        return null
    }

    private fun mapJsonLd(data: JsonObject, sourceUrl: String): AmazonScrapedEntity? {
        val type = data["@type"]?.jsonPrimitive?.contentOrNull
        return when (type) {
            "MusicRecording" -> {
                val track = AmazonMappers.mapAmazonTrack(
                    RawAmazonItem(
                        id = extractAsin(sourceUrl),
                        title = data["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        artistName = artistNameFrom(data["byArtist"]),
                        albumName = (data["inAlbum"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull,
                        durationRaw = data["duration"]?.jsonPrimitive?.contentOrNull,
                        artOriginal = data["image"]?.jsonPrimitive?.contentOrNull
                    )
                )
                track?.let { AmazonScrapedEntity.Track(it) }
            }
            "MusicAlbum" -> {
                val albumArtist = artistNameFrom(data["byArtist"])
                val albumImg = data["image"]?.jsonPrimitive?.contentOrNull
                val list = ((data["track"] as? JsonObject)?.get("itemListElement") as? JsonArray)
                    ?: (data["tracks"] as? JsonArray)
                val tracks = list.orEmpty().mapNotNull { el ->
                    val entry = el as? JsonObject ?: return@mapNotNull null
                    val item = (entry["item"] as? JsonObject) ?: entry
                    RawAmazonItem(
                        title = item["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        artistName = artistNameFrom(item["byArtist"]) ?: albumArtist,
                        durationRaw = item["duration"]?.jsonPrimitive?.contentOrNull,
                        artOriginal = albumImg
                    )
                }
                val album = AmazonMappers.mapAmazonAlbum(
                    RawAmazonItem(
                        asin = extractAsin(sourceUrl),
                        title = data["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        artistName = albumArtist,
                        artOriginal = albumImg,
                        releaseDate = data["datePublished"]?.jsonPrimitive?.contentOrNull,
                        tracks = tracks
                    )
                )
                album?.let { AmazonScrapedEntity.Album(it) }
            }
            "MusicPlaylist" -> {
                val list = (data["track"] as? JsonObject)?.get("itemListElement") as? JsonArray
                val tracks = list.orEmpty().mapNotNull { el ->
                    val entry = el as? JsonObject ?: return@mapNotNull null
                    val item = (entry["item"] as? JsonObject) ?: entry
                    RawAmazonItem(
                        title = item["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        artistName = artistNameFrom(item["byArtist"]),
                        durationRaw = item["duration"]?.jsonPrimitive?.contentOrNull
                    )
                }
                val playlist = AmazonMappers.mapAmazonPlaylist(
                    RawAmazonItem(
                        asin = extractAsin(sourceUrl),
                        title = data["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        description = data["description"]?.jsonPrimitive?.contentOrNull,
                        artOriginal = data["image"]?.jsonPrimitive?.contentOrNull,
                        tracks = tracks
                    )
                )
                playlist?.let { AmazonScrapedEntity.Playlist(it) }
            }
            else -> null
        }
    }

    private fun artistNameFrom(el: kotlinx.serialization.json.JsonElement?): String? = when (el) {
        is JsonObject -> el["name"]?.jsonPrimitive?.contentOrNull
        is kotlinx.serialization.json.JsonPrimitive -> el.contentOrNull
        else -> null
    }

    private fun extractHydrationState(html: String): JsonObject? {
        val match = NEXT_DATA_REGEX.find(html) ?: INITIAL_STATE_REGEX.find(html) ?: return null
        val raw = match.groupValues.getOrNull(1) ?: return null
        return try {
            json.parseToJsonElement(raw) as? JsonObject
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractMetaTags(html: String, sourceUrl: String): AmazonScrapedEntity? {
        fun getMeta(prop: String): String? {
            val regex = Regex(
                """<meta[^>]+(?:property|name)=["']${Regex.escape(prop)}["'][^>]+content=["']([^"']+)["']""",
                RegexOption.IGNORE_CASE
            )
            return regex.find(html)?.groupValues?.getOrNull(1)
        }

        val title = getMeta("og:title") ?: getMeta("twitter:title") ?: ""
        val description = getMeta("og:description") ?: getMeta("twitter:description") ?: ""
        val image = getMeta("og:image") ?: getMeta("twitter:image") ?: ""
        val type = getMeta("og:type") ?: "music.song"
        val asin = extractAsin(sourceUrl)

        if (sourceUrl.contains("/playlist") || type == "music.playlist") {
            return AmazonMappers.mapAmazonPlaylist(
                RawAmazonItem(asin = asin, title = title, description = description, artOriginal = image)
            )?.let { AmazonScrapedEntity.Playlist(it) }
        }

        if (sourceUrl.contains("/album") || type == "music.album") {
            return AmazonMappers.mapAmazonAlbum(
                RawAmazonItem(
                    asin = asin,
                    title = title,
                    artistName = getMeta("music:musician").orEmpty(),
                    artOriginal = image
                )
            )?.let { AmazonScrapedEntity.Album(it) }
        }

        return AmazonMappers.mapAmazonTrack(
            RawAmazonItem(
                asin = asin,
                title = title,
                artistName = getMeta("music:musician").orEmpty(),
                albumName = getMeta("music:album").orEmpty(),
                artOriginal = image
            )
        )?.let { AmazonScrapedEntity.Track(it) }
    }

    private fun extractAsin(url: String): String =
        ASIN_URL_REGEX.find(url)?.groupValues?.getOrNull(1).orEmpty()

    companion object {
        private val JSON_LD_REGEX = Regex(
            """<script\s+type=["']application/ld\+json["']>([\s\S]*?)</script>""",
            RegexOption.IGNORE_CASE
        )
        private val NEXT_DATA_REGEX = Regex(
            """<script\s+id=["']__NEXT_DATA__["'][^>]*>([\s\S]*?)</script>""",
            RegexOption.IGNORE_CASE
        )
        private val INITIAL_STATE_REGEX = Regex(
            """window\.__INITIAL_STATE__\s*=\s*(\{[\s\S]*?\});"""
        )
        private val ASIN_URL_REGEX = Regex(
            """/(?:albums|playlists|tracks|artists)/([A-Z0-9]{8,12})""",
            RegexOption.IGNORE_CASE
        )
    }
}
