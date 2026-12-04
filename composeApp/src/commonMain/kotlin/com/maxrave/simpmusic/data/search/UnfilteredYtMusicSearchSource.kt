package com.maxrave.simpmusic.data.search

import com.maxrave.domain.data.model.searchResult.albums.AlbumsResult
import com.maxrave.domain.data.model.searchResult.artists.ArtistsResult
import com.maxrave.domain.data.model.searchResult.playlists.PlaylistsResult
import com.maxrave.domain.data.model.searchResult.songs.Album
import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.domain.data.model.searchResult.songs.SongsResult
import com.maxrave.domain.data.model.searchResult.songs.Thumbnail
import com.maxrave.domain.data.model.searchResult.videos.VideosResult
import com.maxrave.domain.data.type.SearchResultType
import com.maxrave.domain.utils.LIVE_RESULT_TYPE
import com.maxrave.kotlinytmusicscraper.YouTube
import com.maxrave.kotlinytmusicscraper.Ytmusic
import com.maxrave.kotlinytmusicscraper.models.AlbumItem
import com.maxrave.kotlinytmusicscraper.models.ArtistItem
import com.maxrave.kotlinytmusicscraper.models.MusicCardShelfRenderer
import com.maxrave.kotlinytmusicscraper.models.PlaylistItem
import com.maxrave.kotlinytmusicscraper.models.SongItem
import com.maxrave.kotlinytmusicscraper.models.VideoItem
import com.maxrave.kotlinytmusicscraper.models.YTItem
import com.maxrave.kotlinytmusicscraper.models.YouTubeClient
import com.maxrave.kotlinytmusicscraper.models.response.SearchResponse
import com.maxrave.kotlinytmusicscraper.pages.PodcastItem
import com.maxrave.kotlinytmusicscraper.pages.SearchPage
import io.ktor.client.call.body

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
 * Executes a single unfiltered InnerTube `WEB_REMIX` search via [Ytmusic.search] without
 * modifying `core/`, and structurally classifies heterogeneous `sectionListRenderer.contents`.
 */
class UnfilteredYtMusicSearchSource(
    private val youTube: YouTube,
    private val ytMusic: Ytmusic = Ytmusic(),
) {
    suspend fun searchUnfiltered(query: String): Result<UnfilteredSearchBundle> =
        runCatching {
            ytMusic.locale = youTube.locale
            ytMusic.visitorData = youTube.visitorData
            ytMusic.dataSyncId = youTube.dataSyncId
            ytMusic.cookie = youTube.cookie

            val response =
                ytMusic
                    .search(
                        client = YouTubeClient.WEB_REMIX,
                        query = query,
                        params = null,
                    ).body<SearchResponse>()
            parseSearchResponse(response)
        }

    companion object {
        private val THUMB_RESIZE_REGEX = Regex("([wh])120")

        fun parseSearchResponse(response: SearchResponse): UnfilteredSearchBundle {
            val sections =
                response.contents
                    ?.tabbedSearchResultsRenderer
                    ?.tabs
                    ?.firstOrNull()
                    ?.tabRenderer
                    ?.content
                    ?.sectionListRenderer
                    ?.contents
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

            fun addYTItem(ytItem: YTItem) {
                ytItem.toDomainResult()?.let(::addDomainItem)
            }

            for (section in sections) {
                section.musicCardShelfRenderer?.let { card ->
                    parseTopCardHero(card)?.let(::addDomainItem)
                    card.contents?.forEach { content ->
                        content.musicResponsiveListItemRenderer?.let { renderer ->
                            SearchPage.toYTItem(renderer)?.let(::addYTItem)
                        }
                    }
                }

                section.musicShelfRenderer?.let { shelf ->
                    val shelfParam = shelf.bottomEndpoint?.searchEndpoint?.params
                    var firstShelfKind: String? = null
                    shelf.contents?.forEach { content ->
                        val renderer = content.musicResponsiveListItemRenderer ?: return@forEach
                        val ytItem = SearchPage.toYTItem(renderer)
                        if (ytItem != null) {
                            val domain = ytItem.toDomainResult()
                            if (domain != null) {
                                if (firstShelfKind == null) firstShelfKind = domain.categoryKind()
                                addDomainItem(domain)
                            }
                        } else {
                            SearchPage.toPodcast(renderer)?.let { podcast ->
                                if (firstShelfKind == null) firstShelfKind = "PODCAST"
                                addDomainItem(podcast.toDomainPodcast())
                            }
                        }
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

        private fun parseTopCardHero(card: MusicCardShelfRenderer): SearchResultType? {
            val title = card.title.runs?.joinToString("") { it.text }?.trim().orEmpty()
            if (title.isEmpty()) return null
            val subtitleRuns = card.subtitle.runs.orEmpty()
            val subtitleText = subtitleRuns.joinToString("") { it.text }
            val thumbUrl = card.thumbnail.musicThumbnailRenderer?.getThumbnailUrl()?.let(::upscaleThumb).orEmpty()
            val thumbs = if (thumbUrl.isNotEmpty()) listOf(Thumbnail(544, thumbUrl, 544)) else emptyList()

            val watch = card.onTap.watchEndpoint
            if (watch?.videoId != null) {
                val videoId = watch.videoId!!
                val videoType = watch.watchEndpointMusicSupportedConfigs?.watchEndpointMusicConfig?.musicVideoType
                val artistRuns =
                    subtitleRuns.mapNotNull { run ->
                        val browseId = run.navigationEndpoint?.browseEndpoint?.browseId
                        if (browseId != null || run.text.isNotBlank() && run.text != " • " && !run.text.equals("Song", true) && !run.text.equals("Video", true)) {
                            Artist(id = browseId, name = run.text)
                        } else {
                            null
                        }
                    }
                return if (videoType == "MUSIC_VIDEO_TYPE_ATV") {
                    SongsResult(
                        album = null,
                        artists = artistRuns,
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
                        artists = artistRuns,
                        category = "Video",
                        duration = "",
                        durationSeconds = 0,
                        resultType = "Video",
                        thumbnails = thumbs,
                        title = title,
                        videoId = videoId,
                        videoType = videoType,
                        views = "",
                    )
                }
            }

            val browse = card.onTap.browseEndpoint ?: return null
            val browseId = browse.browseId
            val pageType = browse.browseEndpointContextSupportedConfigs?.browseEndpointContextMusicConfig?.pageType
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
                        author = subtitleText,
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

        private fun YTItem.toDomainResult(): SearchResultType? =
            when (this) {
                is SongItem ->
                    SongsResult(
                        album = album?.let { Album(id = it.id, name = it.name) },
                        artists = artists.map { Artist(id = it.id, name = it.name) },
                        category = "Song",
                        duration = duration?.let { "%02d:%02d".format(it / 60, it % 60) }.orEmpty(),
                        durationSeconds = duration ?: 0,
                        feedbackTokens = null,
                        isExplicit = explicit,
                        resultType = if (isLive) LIVE_RESULT_TYPE else "Song",
                        thumbnails = listOf(Thumbnail(544, upscaleThumb(thumbnail), 544)),
                        title = title,
                        videoId = id,
                        videoType = musicVideoType,
                        year = "",
                    )

                is VideoItem ->
                    VideosResult(
                        artists = artists.map { Artist(id = it.id, name = it.name) },
                        category = "Video",
                        duration = duration?.let { "%02d:%02d".format(it / 60, it % 60) }.orEmpty(),
                        durationSeconds = duration ?: 0,
                        resultType = if (isLive) LIVE_RESULT_TYPE else "Video",
                        thumbnails = listOf(Thumbnail(544, upscaleThumb(thumbnail), 544)),
                        title = title,
                        videoId = id,
                        videoType = musicVideoType,
                        views = view.orEmpty(),
                    )

                is ArtistItem ->
                    ArtistsResult(
                        artist = title,
                        browseId = id,
                        category = "Artist",
                        radioId = radioEndpoint?.playlistId.orEmpty(),
                        resultType = "Artist",
                        shuffleId = shuffleEndpoint?.playlistId.orEmpty(),
                        thumbnails = listOf(Thumbnail(544, upscaleThumb(thumbnail), 544)),
                    )

                is AlbumItem ->
                    AlbumsResult(
                        artists = artists?.map { Artist(id = it.id, name = it.name) }.orEmpty(),
                        browseId = browseId,
                        category = "Album",
                        duration = "",
                        isExplicit = explicit,
                        resultType = "Album",
                        thumbnails = listOf(Thumbnail(544, upscaleThumb(thumbnail), 544)),
                        title = title,
                        type = "Album",
                        year = year?.toString().orEmpty(),
                    )

                is PlaylistItem ->
                    PlaylistsResult(
                        author = author?.name.orEmpty(),
                        browseId = id,
                        category = "Playlist",
                        itemCount = songCountText.orEmpty(),
                        resultType = "Playlist",
                        thumbnails = listOf(Thumbnail(544, upscaleThumb(thumbnail), 544)),
                        title = title,
                    )

                else -> null
            }

        private fun PodcastItem.toDomainPodcast(): PlaylistsResult =
            PlaylistsResult(
                author = author.name,
                browseId = id,
                category = "Podcast",
                itemCount = "",
                resultType = "Podcast",
                thumbnails = thumbnail.thumbnails.map { Thumbnail(it.height, upscaleThumb(it.url), it.width) },
                title = title,
            )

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
    }
}
