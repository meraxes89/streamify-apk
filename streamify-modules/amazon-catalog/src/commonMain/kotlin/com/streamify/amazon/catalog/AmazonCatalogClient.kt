package com.streamify.amazon.catalog

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlin.time.Clock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.random.Random

/**
 * 1:1 Kotlin Multiplatform port of `AmazonCatalogClient` (`amazon-catalog-engine/src/client.mjs`).
 */
class AmazonCatalogClient(
    private val httpClient: HttpClient,
    val sessionManager: AmazonSessionManager = AmazonSessionManager(httpClient),
    val breaker: CircuitBreaker = CircuitBreaker(),
    val pacer: RatePacer = RatePacer(),
    val scraper: AmazonScraper = AmazonScraper(httpClient),
    val firefly: AmazonFireflyClient = AmazonFireflyClient(httpClient, sessionManager),
    val ytmProvider: YouTubeMusicAtvLyricsProvider = YouTubeMusicAtvLyricsProvider(httpClient),
    val lyricsService: AmazonLyricsService = AmazonLyricsService(ytmProvider),
    val podcastService: AmazonPodcastService = AmazonPodcastService(httpClient, sessionManager),
    val videoService: AmazonVideoService = AmazonVideoService(),
    private val json: Json = Json { ignoreUnknownKeys = true }
) : AmazonCatalogApi {

    val stationService: AmazonStationService = AmazonStationService { query, limit ->
        search(query, territory = "US", limit = limit)
    }

    override suspend fun getHome(territory: String): AmazonHomeResult {
        val terr = territory.uppercase()
        sessionManager.getSession(terr)

        val sections = listOf(
            AmazonHomeSection(
                title = "Trending Now & Global Hits",
                sectionId = "amzn:home:trending",
                playlists = listOfNotNull(
                    AmazonMappers.mapAmazonPlaylist(
                        RawAmazonItem(
                            asin = "B01M11SBC8",
                            title = "Today's Hits",
                            description = "The hottest tracks right now on Amazon Music.",
                            author = "Amazon Music",
                            artOriginal = "https://m.media-amazon.com/images/I/71G1Pj3P5kL._SX500_.jpg"
                        )
                    ),
                    AmazonMappers.mapAmazonPlaylist(
                        RawAmazonItem(
                            asin = "B01LTHMQB6",
                            title = "All Hits",
                            description = "Biggest pop, rock and urban anthems.",
                            author = "Amazon Music",
                            artOriginal = "https://m.media-amazon.com/images/I/71wLpWdG1uL._SX500_.jpg"
                        )
                    )
                )
            ),
            AmazonHomeSection(
                title = "Top Charts & Viral",
                sectionId = "amzn:home:charts",
                playlists = listOfNotNull(
                    AmazonMappers.mapAmazonPlaylist(
                        RawAmazonItem(
                            asin = "B07D9G9S41",
                            title = "Top 50 Most Played",
                            description = "The definitive top songs played this week.",
                            author = "Amazon Music",
                            artOriginal = "https://m.media-amazon.com/images/I/81xGg6zB4DL._SX500_.jpg"
                        )
                    )
                )
            ),
            AmazonHomeSection(
                title = "Curated Stations & Moods",
                sectionId = "amzn:home:stations",
                stations = stationService.getGenreStations().take(3)
            )
        )

        return AmazonHomeResult(territory = terr, sections = sections)
    }

    override suspend fun search(query: String, territory: String, limit: Int): AmazonSearchResult {
        if (query.isBlank()) throw IllegalArgumentException("Search query is required")
        val terr = territory.uppercase()

        return breaker.execute(terr) {
            pacer.pace(terr)
            val session = sessionManager.getSession(terr)
            val endpoint = "${session.host}/${session.region}/api/textsearch/search/v1_1/"
            val target = sessionManager.protocol.targets.search

            val payload = buildJsonObject {
                put("customerIdentity", buildJsonObject {
                    put("deviceId", session.deviceId)
                    put("deviceType", session.deviceType)
                })
                put("features", buildJsonObject {
                    put("spellCorrection", buildJsonObject { put("allowCorrection", true) })
                    put("upsell", buildJsonObject { put("allowUpsellForCatalogContent", true) })
                })
                put("locale", "en_US")
                put("musicTerritory", session.musicTerritory)
                put("query", query)
                put("resultSpecs", buildJsonArray {
                    add(buildJsonObject {
                        put("documentSpecs", buildJsonArray {
                            add(buildJsonObject {
                                put("type", "catalog_track")
                                put("fields", buildJsonArray {
                                    add(JsonPrimitive("asin"))
                                    add(JsonPrimitive("title"))
                                    add(JsonPrimitive("artistAsin"))
                                    add(JsonPrimitive("artistName"))
                                    add(JsonPrimitive("artOriginal"))
                                    add(JsonPrimitive("originalReleaseDate"))
                                })
                            })
                        })
                        put("label", "Tracks")
                        put("maxResults", limit)
                    })
                    add(buildJsonObject {
                        put("documentSpecs", buildJsonArray {
                            add(buildJsonObject {
                                put("type", "catalog_artist")
                                put("fields", buildJsonArray {
                                    add(JsonPrimitive("asin"))
                                    add(JsonPrimitive("name"))
                                    add(JsonPrimitive("artOriginal"))
                                })
                            })
                        })
                        put("label", "Artists")
                        put("maxResults", minOf(5, limit))
                    })
                    add(buildJsonObject {
                        put("documentSpecs", buildJsonArray {
                            add(buildJsonObject {
                                put("type", "catalog_album")
                                put("fields", buildJsonArray {
                                    add(JsonPrimitive("asin"))
                                    add(JsonPrimitive("artOriginal"))
                                    add(JsonPrimitive("title"))
                                    add(JsonPrimitive("artistAsin"))
                                    add(JsonPrimitive("artistName"))
                                    add(JsonPrimitive("originalReleaseDate"))
                                })
                            })
                        })
                        put("label", "Albums")
                        put("maxResults", minOf(5, limit))
                    })
                })
            }

            val headers = sessionManager.buildHeaders(session, target)
            val response = httpClient.post(endpoint) {
                contentType(ContentType.Application.Json)
                headers.forEach { (k, v) -> header(k, v) }
                setBody(payload.toString())
            }

            if (response.status.value == 401 || response.status.value == 403) {
                sessionManager.invalidateSession(terr)
                throw HttpStatusException(
                    response.status.value,
                    "Amazon catalog search rejected with HTTP ${response.status.value}"
                )
            }
            if (response.status.value == 429) {
                throw RateLimitedException("HTTP 429 Too Many Requests from Amazon")
            }
            if (response.status.value !in 200..299) {
                throw HttpStatusException(
                    response.status.value,
                    "Search failed with HTTP ${response.status.value}"
                )
            }

            val text = response.bodyAsText()
            val data = try {
                json.parseToJsonElement(text) as? JsonObject ?: buildJsonObject {}
            } catch (_: Throwable) {
                buildJsonObject {}
            }
            formatSearchResults(data, query)
        }
    }

    override suspend fun instantSearch(
        query: String,
        territory: String,
        limit: Int,
        contentTier: String
    ): AmazonInstantSearchResult {
        val terr = territory.uppercase()

        return breaker.execute(terr) {
            pacer.pace(terr)
            val session = sessionManager.getSession(terr)
            val endpoint = "${session.host}/${session.region}/api/textsearch/instantsearch/v1_1/"
            val target = sessionManager.protocol.targets.instantSearch

            val actSuffix = Random.nextInt(100_000, 999_999)
            val payload = buildJsonObject {
                put("customerIdentity", buildJsonObject {
                    put("deviceId", session.deviceId)
                    put("deviceType", session.deviceType)
                })
                put("locale", "en_US")
                put("musicTerritory", session.musicTerritory)
                put("query", query)
                put("maxResults", limit)
                put("textSpec", buildJsonObject { put("enabled", true) })
                put("activityId", "act-${Clock.System.now().toEpochMilliseconds()}-$actSuffix")
                put("contentTier", contentTier)
            }

            val headers = sessionManager.buildHeaders(session, target)
            val response = httpClient.post(endpoint) {
                contentType(ContentType.Application.Json)
                headers.forEach { (k, v) -> header(k, v) }
                setBody(payload.toString())
            }

            if (response.status.value !in 200..299) {
                throw HttpStatusException(response.status.value, "Instant search failed with HTTP ${response.status.value}")
            }

            val data = json.parseToJsonElement(response.bodyAsText()).jsonObject
            val suggestions = (data["results"] as? JsonArray).orEmpty().mapNotNull { el ->
                (el as? JsonObject)?.get("term").asTextOrNull()
            }
            AmazonInstantSearchResult(
                query = query,
                suggestions = suggestions,
                queryId = data["queryId"].asTextOrNull()
            )
        }
    }

    override suspend fun getBrowse(browseId: String, territory: String): AmazonBrowseResult? {
        if (browseId.isBlank()) throw IllegalArgumentException("browseId is required")

        return when {
            browseId.startsWith("amzn:album:") || browseId.contains("/album/") || browseId.contains("/albums/") -> {
                val asin = AmazonFireflyClient.extractEntityId(browseId).ifEmpty { browseId.removePrefix("amzn:album:") }
                getAlbum(asin, territory)?.let { AmazonBrowseResult.Album(it) }
            }
            browseId.startsWith("amzn:playlist:") || browseId.contains("/playlist/") || browseId.contains("/playlists/") -> {
                val asin = AmazonFireflyClient.extractEntityId(browseId).ifEmpty { browseId.removePrefix("amzn:playlist:") }
                getPlaylist(asin, territory)?.let { AmazonBrowseResult.Playlist(it) }
            }
            browseId.startsWith("amzn:artist:") || browseId.contains("/artist/") || browseId.contains("/artists/") -> {
                val asin = AmazonFireflyClient.extractEntityId(browseId).ifEmpty { browseId.removePrefix("amzn:artist:") }
                getArtist(asin, territory)?.let { AmazonBrowseResult.Artist(it) }
            }
            browseId.startsWith("amzn:podcast:") || browseId.contains("/podcasts/") -> {
                AmazonBrowseResult.PodcastShow(getPodcastShow(browseId))
            }
            else -> getAlbum(browseId, territory)?.let { AmazonBrowseResult.Album(it) }
        }
    }

    override suspend fun getNext(trackOrAsin: String, territory: String): AmazonNextResult {
        val asin = trackOrAsin.removePrefix("amzn:track:")
        val searchRes = search("Top Hits", territory = territory, limit = 15)
        val currentId = "amzn:track:$asin"
        return AmazonNextResult(
            currentTrackId = currentId,
            queue = searchRes.tracks.filter { it.id != currentId }
        )
    }

    override suspend fun getNext(track: AmazonTrack, territory: String): AmazonNextResult {
        val artist = track.artists.firstOrNull()?.name.orEmpty()
        val query = if (artist.isNotBlank()) "$artist Top Songs" else track.title.ifBlank { "Top Hits" }
        val searchRes = search(query, territory = territory, limit = 15)
        return AmazonNextResult(
            currentTrackId = track.id,
            queue = searchRes.tracks.filter { it.id != track.id }
        )
    }

    override fun getThumb(url: String?, size: Int): String {
        if (url.isNullOrBlank()) return ""
        return if (url.contains("._S")) {
            url.replace(THUMB_SCALE_REGEX, "._SX${size}_.")
        } else {
            url
        }
    }

    override suspend fun scrapePlaylist(urlOrAsin: String, territory: String): AmazonPlaylist? =
        getPlaylist(urlOrAsin, territory)

    override suspend fun getLyrics(track: String, artist: String, durationSeconds: Int?): AmazonLyricsResult =
        lyricsService.getLyrics(track, artist, durationSeconds)

    override suspend fun getLyrics(
        track: String,
        artist: String,
        durationSeconds: Int?,
        videoId: String?
    ): AmazonLyricsResult =
        lyricsService.getLyrics(track, artist, durationSeconds, videoId)

    override suspend fun probe(territory: String): AmazonProbeResult {
        val session = sessionManager.getSession(territory)
        val state = breaker.getState(territory)
        return AmazonProbeResult(
            territory = territory,
            status = "ONLINE",
            host = session.host,
            region = session.region,
            sessionId = session.sessionId,
            deviceId = session.deviceId,
            deviceType = session.deviceType,
            hasCsrf = !session.csrf?.token.isNullOrBlank(),
            circuitState = state.circuit,
            cooldownMs = state.cooldownMs,
            timestamp = Clock.System.now().toEpochMilliseconds()
        )
    }

    override suspend fun getAlbum(urlOrAsin: String, territory: String): AmazonAlbum? {
        try {
            firefly.getAlbum(urlOrAsin, territory)?.let { return it }
        } catch (_: Throwable) {
        }
        val cleanAsin = urlOrAsin.removePrefix("amzn:album:")
        val url = if (urlOrAsin.startsWith("http")) urlOrAsin else "${sessionManager.protocol.hostFor(territory)}/albums/$cleanAsin"
        return (scraper.scrapeUrl(url) as? AmazonScrapedEntity.Album)?.value
    }

    override suspend fun getPlaylist(urlOrAsin: String, territory: String): AmazonPlaylist? {
        try {
            firefly.getPlaylist(urlOrAsin, territory)?.let { return it }
        } catch (_: Throwable) {
        }
        val cleanAsin = urlOrAsin.removePrefix("amzn:playlist:")
        val url = if (urlOrAsin.startsWith("http")) urlOrAsin else "${sessionManager.protocol.hostFor(territory)}/playlists/$cleanAsin"
        return (scraper.scrapeUrl(url) as? AmazonScrapedEntity.Playlist)?.value
    }

    override suspend fun getArtist(urlOrAsin: String, territory: String): AmazonArtist? {
        try {
            firefly.getArtist(urlOrAsin, territory)?.let { return it }
        } catch (_: Throwable) {
        }
        return null
    }

    override suspend fun searchPodcasts(query: String, territory: String, limit: Int): AmazonPodcastSearchResult =
        podcastService.searchPodcasts(query, territory, limit)

    override suspend fun getPodcastShow(showIdOrUrl: String): AmazonPodcastShow =
        podcastService.getPodcastShow(showIdOrUrl)

    override suspend fun getPodcastEpisode(episodeIdOrUrl: String): AmazonPodcastEpisode =
        podcastService.getPodcastEpisode(episodeIdOrUrl)

    override fun getGenreStations(): List<AmazonGenreStation> =
        stationService.getGenreStations()

    override suspend fun createStation(seedTitle: String, seedArtist: String, limit: Int): AmazonStation =
        stationService.createStation(seedTitle, seedArtist, limit)

    override fun getAudioBadges(input: AmazonBadgeMetadataInput?): AmazonAudioBadgesResult =
        AmazonBadges.detectAudioBadges(input)

    override fun getTrackCredits(input: AmazonCreditsInput?): AmazonTrackCredits? =
        AmazonCredits.extractTrackCredits(input)

    override suspend fun getMusicVideos(artistOrTrack: String): AmazonVideoResult =
        videoService.getMusicVideos(artistOrTrack)

    internal fun formatSearchResults(data: JsonObject, query: String): AmazonSearchResult {
        val tracks = mutableListOf<AmazonTrack>()
        val albums = mutableListOf<AmazonAlbum>()
        val artists = mutableListOf<AmazonArtist>()
        val playlists = mutableListOf<AmazonPlaylist>()

        val sections = data["results"] as? JsonArray ?: return AmazonSearchResult(query = query)
        for (secEl in sections) {
            val section = secEl as? JsonObject ?: continue
            val label = section["label"].asTextOrNull().orEmpty()
            val items = (section["hits"] as? JsonArray) ?: (section["items"] as? JsonArray) ?: continue
            val docs = items.mapNotNull { h ->
                val obj = h as? JsonObject ?: return@mapNotNull null
                (obj["document"] as? JsonObject) ?: obj
            }

            when (label) {
                "Tracks" -> tracks += docs.mapNotNull { doc -> AmazonMappers.mapAmazonTrack(docToRawItem(doc)) }
                "Albums" -> albums += docs.mapNotNull { doc -> AmazonMappers.mapAmazonAlbum(docToRawItem(doc)) }
                "Artists" -> artists += docs.mapNotNull { doc -> AmazonMappers.mapAmazonArtist(docToRawItem(doc)) }
                "Playlists" -> playlists += docs.mapNotNull { doc -> AmazonMappers.mapAmazonPlaylist(docToRawItem(doc)) }
            }
        }

        return AmazonSearchResult(
            query = query,
            tracks = tracks,
            albums = albums,
            artists = artists,
            playlists = playlists
        )
    }

    private fun docToRawItem(doc: JsonObject): RawAmazonItem = RawAmazonItem(
        asin = doc["asin"].asTextOrNull().orEmpty(),
        id = doc["id"].asTextOrNull().orEmpty(),
        title = doc["title"].asTextOrNull().orEmpty(),
        name = doc["name"].asTextOrNull().orEmpty(),
        artistName = doc["artistName"].asTextOrNull(),
        artistAsin = doc["artistAsin"].asTextOrNull(),
        artOriginal = doc["artOriginal"].asTextOrNull(),
        durationNumber = doc["duration"].asDoubleOrNull(),
        durationRaw = doc["duration"].asTextOrNull(),
        releaseDate = doc["originalReleaseDate"].asTextOrNull()
            ?: doc["releaseDate"].asTextOrNull()
    )

    companion object {
        private val THUMB_SCALE_REGEX = Regex("""\._S[XY]\d+_\.""")
    }
}
