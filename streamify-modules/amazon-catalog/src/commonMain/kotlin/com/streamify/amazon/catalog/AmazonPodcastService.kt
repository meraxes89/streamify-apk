package com.streamify.amazon.catalog

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.decodeURLPart
import io.ktor.http.encodeURLParameter
import io.ktor.http.isSuccess
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Podcast Show and Episode discovery (1:1 port of `amazon-catalog-engine/src/podcasts.mjs`).
 */
class AmazonPodcastService(
    private val httpClient: HttpClient,
    private val sessionManager: AmazonSessionManager? = null,
    private val userAgent: String = AmazonProtocol.DEFAULT_USER_AGENT,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    private val cacheMutex = Mutex()
    private val cache = mutableMapOf<String, AmazonPodcastShow>()

    suspend fun searchPodcasts(
        query: String,
        territory: String = "US",
        limit: Int = 10
    ): AmazonPodcastSearchResult {
        if (query.isBlank()) throw IllegalArgumentException("Podcast search query is required")

        if (sessionManager != null) {
            try {
                val terr = territory.uppercase()
                val session = sessionManager.getSession(terr)
                val endpoint = "${session.host}/${session.region}/api/textsearch/search/v1_1/"
                val target = sessionManager.protocol.targets.search

                val payload = buildJsonObject {
                    put("customerIdentity", buildJsonObject {
                        put("deviceId", session.deviceId)
                        put("deviceType", session.deviceType)
                    })
                    put("locale", "en_US")
                    put("musicTerritory", session.musicTerritory)
                    put("query", query)
                    put("resultSpecs", buildJsonArray {
                        add(buildJsonObject {
                            put("documentSpecs", buildJsonArray {
                                add(buildJsonObject {
                                    put("type", "catalog_podcast_show")
                                    put("fields", buildJsonArray {
                                        add(kotlinx.serialization.json.JsonPrimitive("id"))
                                        add(kotlinx.serialization.json.JsonPrimitive("artOriginal"))
                                        add(kotlinx.serialization.json.JsonPrimitive("title.GLOBAL"))
                                        add(kotlinx.serialization.json.JsonPrimitive("provider"))
                                    })
                                })
                            })
                            put("label", "PodcastShows")
                            put("maxResults", limit)
                        })
                        add(buildJsonObject {
                            put("documentSpecs", buildJsonArray {
                                add(buildJsonObject {
                                    put("type", "catalog_podcast_episode")
                                    put("fields", buildJsonArray {
                                        add(kotlinx.serialization.json.JsonPrimitive("id"))
                                        add(kotlinx.serialization.json.JsonPrimitive("artOriginal"))
                                        add(kotlinx.serialization.json.JsonPrimitive("title.GLOBAL"))
                                        add(kotlinx.serialization.json.JsonPrimitive("podcast.title.GLOBAL"))
                                    })
                                })
                            })
                            put("label", "PodcastEpisodes")
                            put("maxResults", limit)
                        })
                    })
                }

                val headers = sessionManager.buildHeaders(session, target)
                val response = httpClient.post(endpoint) {
                    contentType(ContentType.Application.Json)
                    headers.forEach { (k, v) -> header(k, v) }
                    setBody(payload.toString())
                }

                if (response.status.isSuccess()) {
                    val data = json.parseToJsonElement(response.bodyAsText()).jsonObject
                    return formatTenzingPodcastResults(data, query)
                }
            } catch (_: Throwable) {
                // Fall through to HTML scraper fallback
            }
        }

        val url = "https://music.amazon.com/search/${query.encodeURLParameter()}?filter=PODCASTS"
        val response = httpClient.get(url) {
            header(HttpHeaders.UserAgent, userAgent)
            header(HttpHeaders.Accept, "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        }
        if (!response.status.isSuccess()) {
            throw HttpStatusException(response.status.value, "Podcast search failed with HTTP ${response.status.value}")
        }
        return extractPodcastSearchResults(response.bodyAsText(), query, limit)
    }

    internal fun formatTenzingPodcastResults(data: JsonObject, query: String): AmazonPodcastSearchResult {
        val shows = mutableListOf<AmazonPodcastShow>()
        val episodes = mutableListOf<AmazonPodcastEpisode>()

        val sections = data["results"] as? JsonArray ?: return AmazonPodcastSearchResult(query = query)
        for (sectionEl in sections) {
            val section = sectionEl as? JsonObject ?: continue
            val label = section["label"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val hits = section["hits"] as? JsonArray ?: continue
            val docs = hits.mapNotNull { h ->
                val obj = h as? JsonObject ?: return@mapNotNull null
                (obj["document"] as? JsonObject) ?: obj
            }

            if (label == "PodcastShows") {
                for (doc in docs) {
                    val id = doc["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val artUrl = extractArtUrl(doc["artOriginal"])
                    val title = extractGlobalTitle(doc["title"])
                    val categories = (doc["category"] as? JsonArray).orEmpty().mapNotNull {
                        (it as? JsonObject)?.get("title")?.jsonPrimitive?.contentOrNull
                    }
                    shows.add(
                        AmazonPodcastShow(
                            id = "amzn:podcast:$id",
                            rawId = id,
                            title = title,
                            provider = doc["provider"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            categories = categories,
                            thumbnails = AmazonMappers.formatAmazonArtwork(artUrl),
                            url = "https://music.amazon.com/podcasts/$id"
                        )
                    )
                }
            } else if (label == "PodcastEpisodes") {
                for (doc in docs) {
                    val id = doc["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val artUrl = extractArtUrl(doc["artOriginal"])
                    val title = extractGlobalTitle(doc["title"])
                    val podcastTitle = extractGlobalTitle((doc["podcast"] as? JsonObject)?.get("title"))
                    episodes.add(
                        AmazonPodcastEpisode(
                            id = "amzn:episode:$id",
                            rawId = id,
                            title = title,
                            podcastTitle = podcastTitle,
                            thumbnails = AmazonMappers.formatAmazonArtwork(artUrl),
                            url = "https://music.amazon.com/podcasts/episodes/$id"
                        )
                    )
                }
            }
        }

        return AmazonPodcastSearchResult(query = query, shows = shows, episodes = episodes)
    }

    suspend fun getPodcastShow(showIdOrUrl: String): AmazonPodcastShow {
        val url = if (showIdOrUrl.startsWith("http")) {
            showIdOrUrl
        } else {
            val cleanId = showIdOrUrl.replace(PREFIX_REGEX, "")
            "https://music.amazon.com/podcasts/$cleanId"
        }

        cacheMutex.withLock {
            cache[url]?.let { return it }
        }

        val response = httpClient.get(url) {
            header(HttpHeaders.UserAgent, userAgent)
            header(HttpHeaders.Accept, "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        }
        if (!response.status.isSuccess()) {
            throw HttpStatusException(response.status.value, "Failed to fetch podcast show: HTTP ${response.status.value}")
        }

        val show = parsePodcastShowHtml(response.bodyAsText(), url)
        cacheMutex.withLock {
            cache[url] = show
        }
        return show
    }

    suspend fun getPodcastEpisode(episodeIdOrUrl: String): AmazonPodcastEpisode {
        val url = if (episodeIdOrUrl.startsWith("http")) {
            episodeIdOrUrl
        } else {
            val cleanId = episodeIdOrUrl.replace(PREFIX_REGEX, "")
            "https://music.amazon.com/podcasts/episodes/$cleanId"
        }

        val response = httpClient.get(url) {
            header(HttpHeaders.UserAgent, userAgent)
            header(HttpHeaders.Accept, "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        }
        if (!response.status.isSuccess()) {
            throw HttpStatusException(response.status.value, "Failed to fetch podcast episode: HTTP ${response.status.value}")
        }

        return parsePodcastEpisodeHtml(response.bodyAsText(), url)
    }

    fun parsePodcastShowHtml(html: String, sourceUrl: String): AmazonPodcastShow {
        val title = getMeta(html, "og:title") ?: "Podcast Show"
        val description = getMeta(html, "og:description").orEmpty()
        val image = getMeta(html, "og:image").orEmpty()
        var provider = "Amazon Music"

        val ldMatch = JSON_LD_REGEX.find(html)
        if (ldMatch != null) {
            try {
                val obj = json.parseToJsonElement(ldMatch.groupValues[1]) as? JsonObject
                val p = (obj?.get("provider") as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
                    ?: (obj?.get("author") as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
                if (!p.isNullOrBlank()) provider = p
            } catch (_: Throwable) {
            }
        }

        return AmazonPodcastShow(
            id = "amzn:podcast:${extractId(sourceUrl)}",
            title = title,
            description = description,
            provider = provider,
            thumbnails = AmazonMappers.formatAmazonArtwork(image),
            episodes = emptyList()
        )
    }

    fun parsePodcastEpisodeHtml(html: String, sourceUrl: String): AmazonPodcastEpisode {
        val title = getMeta(html, "og:title") ?: "Podcast Episode"
        val description = getMeta(html, "og:description").orEmpty()
        val image = getMeta(html, "og:image").orEmpty()
        val audioUrl = getMeta(html, "og:audio") ?: getMeta(html, "twitter:player:stream")

        return AmazonPodcastEpisode(
            id = "amzn:episode:${extractId(sourceUrl)}",
            title = title,
            description = description,
            thumbnails = AmazonMappers.formatAmazonArtwork(image),
            streamUrl = audioUrl,
            isDirectAudioStream = !audioUrl.isNullOrBlank()
        )
    }

    private fun extractPodcastSearchResults(html: String, query: String, limit: Int): AmazonPodcastSearchResult {
        val shows = mutableListOf<AmazonPodcastShow>()
        val seen = mutableSetOf<String>()
        for (m in SHOW_HREF_REGEX.findAll(html)) {
            val asin = m.groupValues[1]
            if (!seen.add(asin)) continue
            val rawSlug = m.groupValues[2]
            val title = rawSlug.decodeURLPart().replace('-', ' ')
            shows.add(
                AmazonPodcastShow(
                    id = "amzn:podcast:$asin",
                    rawId = asin,
                    title = title,
                    url = "https://music.amazon.com/podcasts/$asin/$rawSlug"
                )
            )
            if (shows.size >= limit) break
        }
        return AmazonPodcastSearchResult(query = query, shows = shows)
    }

    internal fun extractId(url: String): String {
        val cleaned = url.replace(PREFIX_REGEX, "").substringBefore('?').substringBefore('#')
        val parts = cleaned.split('/').filter { it.isNotBlank() }
        for (i in parts.indices.reversed()) {
            val seg = parts[i]
            if (ID_SEGMENT_REGEX.matches(seg) && seg.lowercase() !in STRUCTURAL_SEGMENTS) {
                return seg
            }
        }
        return if (parts.size == 1 && parts[0].isNotBlank()) parts[0] else ""
    }

    private fun getMeta(html: String, prop: String): String? {
        val regex = Regex(
            """<meta[^>]+(?:property|name)=["']${Regex.escape(prop)}["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        )
        return regex.find(html)?.groupValues?.getOrNull(1)
    }

    private fun extractArtUrl(el: JsonElement?): String = when (el) {
        is JsonObject -> el["URL"]?.jsonPrimitive?.contentOrNull
            ?: el["artUrl"]?.jsonPrimitive?.contentOrNull
            ?: ""
        is kotlinx.serialization.json.JsonPrimitive -> el.contentOrNull.orEmpty()
        else -> ""
    }

    private fun extractGlobalTitle(el: JsonElement?): String = when (el) {
        is JsonObject -> el["GLOBAL"]?.jsonPrimitive?.contentOrNull.orEmpty()
        is kotlinx.serialization.json.JsonPrimitive -> el.contentOrNull.orEmpty()
        else -> ""
    }

    companion object {
        private val PREFIX_REGEX = Regex("""^amzn:(podcast|episode):""")
        private val JSON_LD_REGEX = Regex(
            """<script\s+type=["']application/ld\+json["']>([\s\S]*?)</script>""",
            RegexOption.IGNORE_CASE
        )
        private val SHOW_HREF_REGEX = Regex("""/podcasts/([a-zA-Z0-9]{8,12})/([^"'>]+)""")
        private val ID_SEGMENT_REGEX = Regex("""^[A-Za-z0-9-]{8,40}$""")
        private val STRUCTURAL_SEGMENTS = setOf("podcasts", "episodes")
    }
}
