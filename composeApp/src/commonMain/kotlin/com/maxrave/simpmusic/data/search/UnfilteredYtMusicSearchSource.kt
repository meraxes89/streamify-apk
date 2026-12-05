package com.maxrave.simpmusic.data.search

import com.maxrave.domain.data.model.searchResult.albums.AlbumsResult
import com.maxrave.domain.data.model.searchResult.artists.ArtistsResult
import com.maxrave.domain.data.model.searchResult.playlists.PlaylistsResult
import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.domain.data.model.searchResult.songs.SongsResult
import com.maxrave.domain.data.model.searchResult.songs.Thumbnail
import com.maxrave.domain.data.model.searchResult.videos.VideosResult
import com.maxrave.domain.data.type.SearchResultType
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

data class UnfilteredSearchBundle(
    val allItems: List<SearchResultType>,
    val songs: ArrayList<SongsResult>,
    val artists: ArrayList<ArtistsResult>,
    val albums: ArrayList<AlbumsResult>,
    val videos: ArrayList<VideosResult>,
    val playlists: ArrayList<PlaylistsResult>,
    val podcasts: ArrayList<PlaylistsResult>,
    val tabParams: Map<String, String> = emptyMap(),
) {
    val isEmpty: Boolean get() = allItems.isEmpty()
}

/**
 * Executes a single unfiltered InnerTube `WEB_REMIX` search via Ktor `HttpClient` directly in
 * `composeApp` (zero `core/` edits, zero dependency on `:kotlinYtmusicScraper`), and structurally
 * classifies heterogeneous `sectionListRenderer.contents`.
 */
class UnfilteredYtMusicSearchSource(
    private val httpClient: HttpClient = HttpClient(),
) {
    suspend fun searchUnfiltered(
        query: String,
        hl: String = "en",
        gl: String = "US",
    ): Result<UnfilteredSearchBundle> =
        runCatching {
            val payload =
                buildJsonObject {
                    putJsonObject("context") {
                        putJsonObject("client") {
                            put("clientName", "WEB_REMIX")
                            put("clientVersion", "1.20241118.01.00")
                            put("hl", hl)
                            put("gl", gl)
                        }
                    }
                    put("query", query)
                }

            val rawText =
                httpClient
                    .post("https://music.youtube.com/youtubei/v1/search?prettyPrint=false") {
                        contentType(ContentType.Application.Json)
                        header("Origin", "https://music.youtube.com")
                        header("Referer", "https://music.youtube.com/")
                        header("X-YouTube-Client-Name", "67")
                        header("X-YouTube-Client-Version", "1.20241118.01.00")
                        setBody(payload.toString())
                    }.bodyAsText()

            val root = json.parseToJsonElement(rawText).jsonObject
            parseSearchResponseJson(root)
        }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val THUMB_RESIZE_REGEX = Regex("([wh])120")

        fun parseSearchResponseJson(root: JsonObject): UnfilteredSearchBundle {
            val sections =
                root["contents"]
                    ?.asObj()
                    ?.get("tabbedSearchResultsRenderer")
                    ?.asObj()
                    ?.get("tabs")
                    ?.asArr()
                    ?.firstOrNull()
                    ?.asObj()
                    ?.get("tabRenderer")
                    ?.asObj()
                    ?.get("content")
                    ?.asObj()
                    ?.get("sectionListRenderer")
                    ?.asObj()
                    ?.get("contents")
                    ?.asArr()
                    .orEmpty()

            val allItems = ArrayList<SearchResultType>()
            val songs = ArrayList<SongsResult>()
            val artists = ArrayList<ArtistsResult>()
            val albums = ArrayList<AlbumsResult>()
            val videos = ArrayList<VideosResult>()
            val playlists = ArrayList<PlaylistsResult>()
            val podcasts = ArrayList<PlaylistsResult>()
            val seenIds = HashSet<String>()
            val tabParams = LinkedHashMap<String, String>()

            fun addDomainItem(item: SearchResultType) {
                val dedupKey = item.dedupKey()
                if (dedupKey != null && !seenIds.add(dedupKey)) return
                allItems.add(item)
                when (item) {
                    is SongsResult -> songs.add(item)
                    is ArtistsResult -> artists.add(item)
                    is AlbumsResult -> albums.add(item)
                    is VideosResult -> videos.add(item)
                    is PlaylistsResult -> {
                        if (item.resultType == "Podcast") {
                            podcasts.add(item)
                        } else {
                            playlists.add(item)
                        }
                    }
                }
            }

            for (sectionElem in sections) {
                val section = sectionElem.asObj() ?: continue

                section["musicCardShelfRenderer"]?.asObj()?.let { card ->
                    parseTopCardHero(card)?.let(::addDomainItem)
                    card["contents"]?.asArr()?.forEach { contentElem ->
                        contentElem
                            .asObj()
                            ?.get("musicResponsiveListItemRenderer")
                            ?.asObj()
                            ?.let(::parseListItem)
                            ?.let(::addDomainItem)
                    }
                }

                section["musicShelfRenderer"]?.asObj()?.let { shelf ->
                    val shelfParam =
                        shelf["bottomEndpoint"]
                            ?.asObj()
                            ?.get("searchEndpoint")
                            ?.asObj()
                            ?.get("params")
                            ?.asStr()
                    var firstShelfKind: String? = null
                    shelf["contents"]?.asArr()?.forEach { contentElem ->
                        val renderer =
                            contentElem.asObj()?.get("musicResponsiveListItemRenderer")?.asObj()
                                ?: return@forEach
                        val parsed = parseListItem(renderer) ?: return@forEach
                        if (firstShelfKind == null) firstShelfKind = parsed.categoryKind()
                        addDomainItem(parsed)
                    }
                    if (!shelfParam.isNullOrBlank() && firstShelfKind != null) {
                        tabParams[firstShelfKind!!] = shelfParam
                    }
                }
            }

            return UnfilteredSearchBundle(
                allItems = allItems,
                songs = songs,
                artists = artists,
                albums = albums,
                videos = videos,
                playlists = playlists,
                podcasts = podcasts,
                tabParams = tabParams,
            )
        }

        private fun parseTopCardHero(card: JsonObject): SearchResultType? {
            val title = card["title"]?.asObj()?.runsText()?.trim().orEmpty()
            if (title.isEmpty()) return null
            val subtitleRuns = card["subtitle"]?.asObj()?.get("runs")?.asArr().orEmpty()
            val thumbs = extractThumbnails(card["thumbnail"]?.asObj())
            val onTap = card["onTap"]?.asObj() ?: return null

            onTap["watchEndpoint"]?.asObj()?.let { watch ->
                val videoId = watch["videoId"]?.asStr() ?: return null
                val videoType =
                    watch["watchEndpointMusicSupportedConfigs"]
                        ?.asObj()
                        ?.get("watchEndpointMusicConfig")
                        ?.asObj()
                        ?.get("musicVideoType")
                        ?.asStr()
                val artists =
                    subtitleRuns.mapNotNull { runElem ->
                        val run = runElem.asObj() ?: return@mapNotNull null
                        val text = run["text"]?.asStr()?.trim().orEmpty()
                        val browseId =
                            run["navigationEndpoint"]
                                ?.asObj()
                                ?.get("browseEndpoint")
                                ?.asObj()
                                ?.get("browseId")
                                ?.asStr()
                        if (browseId != null) {
                            Artist(id = browseId, name = text)
                        } else {
                            null
                        }
                    }
                return if (videoType == "MUSIC_VIDEO_TYPE_ATV") {
                    SongsResult(
                        album = null,
                        artists = artists,
                        category = "Song",
                        duration = "",
                        durationSeconds = 0,
                        feedbackTokens = null,
                        isExplicit = false,
                        resultType = "Song",
                        thumbnails = thumbs,
                        title = title,
                        videoId = videoId,
                        videoType = videoType,
                        year = "",
                    )
                } else {
                    VideosResult(
                        artists = artists,
                        category = "Video",
                        duration = "",
                        durationSeconds = 0,
                        resultType = "Video",
                        thumbnails = thumbs,
                        title = title,
                        videoId = videoId,
                        videoType = videoType,
                        views = "",
                        year = "",
                    )
                }
            }

            val browse = onTap["browseEndpoint"]?.asObj() ?: return null
            val browseId = browse["browseId"]?.asStr() ?: return null
            val pageType =
                browse["browseEndpointContextSupportedConfigs"]
                    ?.asObj()
                    ?.get("browseEndpointContextMusicConfig")
                    ?.asObj()
                    ?.get("pageType")
                    ?.asStr()

            return when (pageType) {
                "MUSIC_PAGE_TYPE_ARTIST" ->
                    ArtistsResult(
                        artist = title,
                        browseId = browseId,
                        category = "Artist",
                        radioId = "",
                        resultType = "Artist",
                        shuffleId = "",
                        thumbnails = thumbs,
                    )

                "MUSIC_PAGE_TYPE_ALBUM" ->
                    AlbumsResult(
                        artists = emptyList(),
                        browseId = browseId,
                        category = "Album",
                        duration = "",
                        isExplicit = false,
                        resultType = "Album",
                        thumbnails = thumbs,
                        title = title,
                        type = "Album",
                        year = "",
                    )

                "MUSIC_PAGE_TYPE_PLAYLIST" ->
                    PlaylistsResult(
                        author = subtitleRuns.joinToString("") { it.asObj()?.get("text")?.asStr().orEmpty() },
                        browseId = browseId.removePrefix("VL"),
                        category = "Playlist",
                        itemCount = "",
                        resultType = "Playlist",
                        thumbnails = thumbs,
                        title = title,
                    )

                else -> null
            }
        }

        private fun parseListItem(renderer: JsonObject): SearchResultType? {
            val flexColumns = renderer["flexColumns"]?.asArr().orEmpty()
            val primaryRuns =
                flexColumns
                    .getOrNull(0)
                    ?.asObj()
                    ?.get("musicResponsiveListItemFlexColumnRenderer")
                    ?.asObj()
                    ?.get("text")
                    ?.asObj()
                    ?.get("runs")
                    ?.asArr()
                    .orEmpty()
            val secondaryRuns =
                flexColumns
                    .getOrNull(1)
                    ?.asObj()
                    ?.get("musicResponsiveListItemFlexColumnRenderer")
                    ?.asObj()
                    ?.get("text")
                    ?.asObj()
                    ?.get("runs")
                    ?.asArr()
                    .orEmpty()

            val title = primaryRuns.joinToString("") { it.asObj()?.get("text")?.asStr().orEmpty() }.trim()
            if (title.isEmpty()) return null
            val thumbs = extractThumbnails(renderer["thumbnail"]?.asObj())

            val primaryNav = primaryRuns.firstOrNull()?.asObj()?.get("navigationEndpoint")?.asObj()
            val rowNav = renderer["navigationEndpoint"]?.asObj()
            val watchEndpoint =
                primaryNav?.get("watchEndpoint")?.asObj()
                    ?: rowNav?.get("watchEndpoint")?.asObj()
            val playlistVideoId = renderer["playlistItemData"]?.asObj()?.get("videoId")?.asStr()

            if (watchEndpoint != null || playlistVideoId != null) {
                val videoId = watchEndpoint?.get("videoId")?.asStr() ?: playlistVideoId ?: return null
                val videoType =
                    watchEndpoint
                        ?.get("watchEndpointMusicSupportedConfigs")
                        ?.asObj()
                        ?.get("watchEndpointMusicConfig")
                        ?.asObj()
                        ?.get("musicVideoType")
                        ?.asStr()

                val artists =
                    secondaryRuns.mapNotNull { runElem ->
                        val run = runElem.asObj() ?: return@mapNotNull null
                        val nav = run["navigationEndpoint"]?.asObj()?.get("browseEndpoint")?.asObj() ?: return@mapNotNull null
                        val bId = nav["browseId"]?.asStr() ?: return@mapNotNull null
                        if (bId.startsWith("UC")) {
                            Artist(id = bId, name = run["text"]?.asStr().orEmpty())
                        } else {
                            null
                        }
                    }

                return if (videoType == "MUSIC_VIDEO_TYPE_ATV" || videoType == null) {
                    SongsResult(
                        album = null,
                        artists = artists,
                        category = "Song",
                        duration = "",
                        durationSeconds = 0,
                        feedbackTokens = null,
                        isExplicit = false,
                        resultType = "Song",
                        thumbnails = thumbs,
                        title = title,
                        videoId = videoId,
                        videoType = videoType,
                        year = "",
                    )
                } else {
                    VideosResult(
                        artists = artists,
                        category = "Video",
                        duration = "",
                        durationSeconds = 0,
                        resultType = "Video",
                        thumbnails = thumbs,
                        title = title,
                        videoId = videoId,
                        videoType = videoType,
                        views = "",
                        year = "",
                    )
                }
            }

            val browseEndpoint =
                rowNav?.get("browseEndpoint")?.asObj()
                    ?: primaryNav?.get("browseEndpoint")?.asObj()
                    ?: return null
            val browseId = browseEndpoint["browseId"]?.asStr() ?: return null
            val pageType =
                browseEndpoint["browseEndpointContextSupportedConfigs"]
                    ?.asObj()
                    ?.get("browseEndpointContextMusicConfig")
                    ?.asObj()
                    ?.get("pageType")
                    ?.asStr()

            return when (pageType) {
                "MUSIC_PAGE_TYPE_ARTIST" ->
                    ArtistsResult(
                        artist = title,
                        browseId = browseId,
                        category = "Artist",
                        radioId = "",
                        resultType = "Artist",
                        shuffleId = "",
                        thumbnails = thumbs,
                    )

                "MUSIC_PAGE_TYPE_ALBUM" -> {
                    val artists =
                        secondaryRuns.mapNotNull { runElem ->
                            val run = runElem.asObj() ?: return@mapNotNull null
                            val bId =
                                run["navigationEndpoint"]
                                    ?.asObj()
                                    ?.get("browseEndpoint")
                                    ?.asObj()
                                    ?.get("browseId")
                                    ?.asStr()
                                    ?: return@mapNotNull null
                            Artist(id = bId, name = run["text"]?.asStr().orEmpty())
                        }
                    AlbumsResult(
                        artists = artists,
                        browseId = browseId,
                        category = "Album",
                        duration = "",
                        isExplicit = false,
                        resultType = "Album",
                        thumbnails = thumbs,
                        title = title,
                        type = "Album",
                        year = "",
                    )
                }

                "MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE" ->
                    PlaylistsResult(
                        author = secondaryRuns.firstOrNull()?.asObj()?.get("text")?.asStr().orEmpty(),
                        browseId = browseId,
                        category = "Podcast",
                        itemCount = "",
                        resultType = "Podcast",
                        thumbnails = thumbs,
                        title = title,
                    )

                else ->
                    PlaylistsResult(
                        author = secondaryRuns.firstOrNull()?.asObj()?.get("text")?.asStr().orEmpty(),
                        browseId = browseId.removePrefix("VL"),
                        category = "Playlist",
                        itemCount = "",
                        resultType = "Playlist",
                        thumbnails = thumbs,
                        title = title,
                    )
            }
        }

        private fun extractThumbnails(thumbObj: JsonObject?): List<Thumbnail> {
            val arr =
                thumbObj
                    ?.get("musicThumbnailRenderer")
                    ?.asObj()
                    ?.get("thumbnail")
                    ?.asObj()
                    ?.get("thumbnails")
                    ?.asArr()
                    ?: return emptyList()
            return arr.mapNotNull { elem ->
                val obj = elem.asObj() ?: return@mapNotNull null
                val url = obj["url"]?.asStr()?.let(::upscaleThumb) ?: return@mapNotNull null
                val w = obj["width"]?.jsonPrimitive?.intOrNull ?: 544
                val h = obj["height"]?.jsonPrimitive?.intOrNull ?: 544
                Thumbnail(height = h, url = url, width = w)
            }
        }

        private fun upscaleThumb(url: String): String = THUMB_RESIZE_REGEX.replace(url, "$1544")

        private fun SearchResultType.dedupKey(): String? =
            when (this) {
                is SongsResult -> "S:$videoId"
                is VideosResult -> "V:$videoId"
                is ArtistsResult -> "AR:$browseId"
                is AlbumsResult -> "AL:$browseId"
                is PlaylistsResult -> "PL:$browseId"
                else -> null
            }

        private fun SearchResultType.categoryKind(): String =
            when (this) {
                is SongsResult -> "SONG"
                is VideosResult -> "VIDEO"
                is ArtistsResult -> "ARTIST"
                is AlbumsResult -> "ALBUM"
                is PlaylistsResult -> if (resultType == "Podcast") "PODCAST" else "PLAYLIST"
                else -> "OTHER"
            }

        private fun JsonObject.runsText(): String? =
            get("runs")?.asArr()?.joinToString("") { it.asObj()?.get("text")?.asStr().orEmpty() }

        private fun JsonElement.asObj(): JsonObject? = this as? JsonObject

        private fun JsonElement.asArr(): JsonArray? = this as? JsonArray

        private fun JsonElement.asStr(): String? = jsonPrimitive.contentOrNull
    }
}
