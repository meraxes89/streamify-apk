package com.maxrave.simpmusic.data.search

import com.maxrave.domain.data.entities.SearchHistory
import com.maxrave.domain.data.model.searchResult.SearchSuggestions
import com.maxrave.domain.data.model.searchResult.albums.AlbumsResult
import com.maxrave.domain.data.model.searchResult.artists.ArtistsResult
import com.maxrave.domain.data.model.searchResult.playlists.PlaylistsResult
import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.domain.data.model.searchResult.songs.SongsResult
import com.maxrave.domain.data.model.searchResult.videos.VideosResult
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.utils.Resource
import com.streamify.testing.MockKtorClientFactory
import io.ktor.http.HttpMethod
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * MockEngine fixture-driven contracts for the `composeApp` search decorator
 * (#625, S13) through the #615 `MockKtorClientFactory` harness: the single
 * unfiltered InnerTube POST (shape + headers), normalization-coalesced
 * caching, the 2-call fallback when the unfiltered source is empty or fails,
 * suggestion caching, and per-tab typed query caching — zero real network.
 */
class ElasticSearchRepositoryTest {
    /** Proven fixture shape (see [UnfilteredSearchParserTest]): 1 artist card + 1 song shelf row. */
    private fun ytmFixture(): String =
        """
        {
          "contents": {
            "tabbedSearchResultsRenderer": {
              "tabs": [
                {
                  "tabRenderer": {
                    "content": {
                      "sectionListRenderer": {
                        "contents": [
                          {
                            "musicCardShelfRenderer": {
                              "title": { "runs": [{ "text": "Daft Punk" }] },
                              "subtitle": { "runs": [{ "text": "Artist" }] },
                              "thumbnail": {
                                "musicThumbnailRenderer": {
                                  "thumbnail": { "thumbnails": [{ "url": "https://lh3.googleusercontent.com/art=w120-h120-l90-rj", "width": 120, "height": 120 }] }
                                }
                              },
                              "header": { "musicCardShelfHeaderBasicRenderer": { "title": { "runs": [{ "text": "Top result" }] } } },
                              "buttons": [],
                              "onTap": {
                                "browseEndpoint": {
                                  "browseId": "UC_daft_top",
                                  "browseEndpointContextSupportedConfigs": {
                                    "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
                                  }
                                }
                              }
                            }
                          },
                          {
                            "musicShelfRenderer": {
                              "title": { "runs": [{ "text": "Songs" }] },
                              "bottomEndpoint": { "searchEndpoint": { "query": "daft punk", "params": "PARAMS_SONGS" } },
                              "contents": [
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": { "videoId": "vid_instant_crush" },
                                    "flexColumns": [
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Instant Crush", "navigationEndpoint": { "watchEndpoint": { "videoId": "vid_instant_crush", "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" } } } } }] } } },
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Daft Punk", "navigationEndpoint": { "browseEndpoint": { "browseId": "UC_daft_top" } } }, { "text": " • " }, { "text": "Random Access Memories", "navigationEndpoint": { "browseEndpoint": { "browseId": "MPRE_ram" } } }] } } }
                                    ],
                                    "thumbnail": {
                                      "musicThumbnailRenderer": {
                                        "thumbnail": { "thumbnails": [{ "url": "https://lh3.googleusercontent.com/song=w120-h120-l90-rj", "width": 120, "height": 120 }] }
                                      }
                                    }
                                  }
                                }
                              ]
                            }
                          }
                        ]
                      }
                    }
                  }
                }
              ]
            }
          }
        }
        """.trimIndent()

    /** Delegating double with per-tab call counters, like the upstream repository in production. */
    private class RecordingDelegate : SearchRepository {
        val calls = mutableMapOf<String, Int>()

        private fun count(key: String) {
            calls[key] = (calls[key] ?: 0) + 1
        }

        override fun getSearchHistory(): Flow<List<SearchHistory>> = flowOf(emptyList())

        override fun insertSearchHistory(searchHistory: SearchHistory): Flow<Long> = flowOf(1L)

        override suspend fun deleteSearchHistory() {}

        override fun getSearchDataSong(query: String): Flow<Resource<ArrayList<SongsResult>>> =
            flow {
                count("song:$query")
                emit(
                    Resource.Success(
                        arrayListOf(song("vid_lucky", "Get Lucky")),
                    ),
                )
            }

        override fun getSearchDataVideo(query: String): Flow<Resource<ArrayList<VideosResult>>> =
            flow {
                count("video:$query")
                emit(Resource.Success(arrayListOf()))
            }

        override fun getSearchDataPodcast(query: String): Flow<Resource<ArrayList<PlaylistsResult>>> = flowOf(Resource.Success(arrayListOf()))

        override fun getSearchDataFeaturedPlaylist(query: String): Flow<Resource<ArrayList<PlaylistsResult>>> = flowOf(Resource.Success(arrayListOf()))

        override fun getSearchDataArtist(query: String): Flow<Resource<ArrayList<ArtistsResult>>> =
            flow {
                count("artist:$query")
                emit(
                    Resource.Success(
                        arrayListOf(
                            ArtistsResult(
                                artist = "Daft Punk",
                                browseId = "a1",
                                category = "Artist",
                                radioId = "",
                                resultType = "Artist",
                                shuffleId = "",
                                thumbnails = emptyList(),
                            ),
                        ),
                    ),
                )
            }

        override fun getSearchDataAlbum(query: String): Flow<Resource<ArrayList<AlbumsResult>>> = flowOf(Resource.Success(arrayListOf()))

        override fun getSearchDataPlaylist(query: String): Flow<Resource<ArrayList<PlaylistsResult>>> = flowOf(Resource.Success(arrayListOf()))

        override fun getSuggestQuery(query: String): Flow<Resource<SearchSuggestions>> =
            flow {
                count("suggest:$query")
                emit(Resource.Success(SearchSuggestions(listOf("$query!"), emptyList())))
            }

        fun countOf(key: String): Int = calls[key] ?: 0
    }

    private fun song(
        videoId: String,
        title: String,
    ): SongsResult =
        SongsResult(
            album = null,
            artists = listOf(Artist(id = "a1", name = "Daft Punk")),
            category = "Song",
            duration = "04:00",
            durationSeconds = 240,
            feedbackTokens = null,
            isExplicit = false,
            resultType = "Song",
            thumbnails = emptyList(),
            title = title,
            videoId = videoId,
            videoType = null,
            year = "",
        )

    private fun repo(
        delegate: RecordingDelegate,
        factory: MockKtorClientFactory,
    ): ElasticSearchRepository =
        ElasticSearchRepository(
            delegate = delegate,
            unfilteredSource = UnfilteredYtMusicSearchSource(factory.buildClient()),
        )

    @Test
    fun unfilteredFetchPostsInnerTubeShapeAndIsCachedUnderTheNormalizedKey() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                method = HttpMethod.Post,
                host = "music.youtube.com",
                pathPrefix = "/youtubei/v1/search",
                body = ytmFixture(),
            )
            val repository = repo(RecordingDelegate(), factory)

            val first = repository.searchAllUnfiltered("daft punk").first()
            val bundle = assertIs<Resource.Success<UnfilteredSearchBundle>>(first)
            val data = assertNotNull(bundle.data)
            assertEquals(1, data.artists.size)
            assertEquals("UC_daft_top", data.artists.first().browseId)
            assertEquals(1, data.songs.size)
            assertEquals("vid_instant_crush", data.songs.first().videoId)
            assertEquals("PARAMS_SONGS", data.tabParams["SONG"])

            // One POST, exact InnerTube request shape.
            val request = factory.requests.single()
            assertEquals(HttpMethod.Post, request.method)
            assertEquals("music.youtube.com", request.url.host)
            assertEquals("/youtubei/v1/search", request.url.encodedPath)
            assertEquals("67", request.headers["X-YouTube-Client-Name"])
            assertTrue(request.bodyText.contains("\"clientName\":\"WEB_REMIX\""), request.bodyText)
            assertTrue(request.bodyText.contains("\"query\":\"daft punk\""), request.bodyText)

            // The same query in any casing/spacing hits the cache — no second POST.
            val second = repository.searchAllUnfiltered("  DAFT  Punk ").first()
            assertIs<Resource.Success<UnfilteredSearchBundle>>(second)
            assertEquals(1, factory.requests.size)
        }

    @Test
    fun emptyUnfilteredResponseFallsBackToTheTwoCallSongArtistPathAndCachesIt() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                method = HttpMethod.Post,
                host = "music.youtube.com",
                pathPrefix = "/youtubei/v1/search",
                body = "{}",
            )
            val delegate = RecordingDelegate()
            val repository = repo(delegate, factory)

            val first = repository.searchAllUnfiltered("daft punk").first()
            val bundle = assertIs<Resource.Success<UnfilteredSearchBundle>>(first)
            val data = assertNotNull(bundle.data)
            // Fallback bundle: artists first (capped at 3), then songs.
            assertEquals(1, data.artists.size)
            assertEquals(1, data.songs.size)
            assertEquals(2, data.allItems.size)
            assertEquals(1, delegate.countOf("song:daft punk"))
            assertEquals(1, delegate.countOf("artist:daft punk"))

            // The fallback result is cached too.
            repository.searchAllUnfiltered("DAFT punk").first()
            assertEquals(1, factory.requests.size)
            assertEquals(1, delegate.countOf("song:daft punk"))
        }

    @Test
    fun httpFailureOnUnfilteredSourceFallsBackInsteadOfErroring() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                method = HttpMethod.Post,
                host = "music.youtube.com",
                pathPrefix = "/youtubei/v1/search",
                status = io.ktor.http.HttpStatusCode.InternalServerError,
                body = "upstream exploded",
            )
            val delegate = RecordingDelegate()
            val repository = repo(delegate, factory)

            val first = repository.searchAllUnfiltered("daft punk").first()
            val bundle = assertIs<Resource.Success<UnfilteredSearchBundle>>(first)
            assertEquals("vid_lucky", assertNotNull(bundle.data).songs.first().videoId)
            assertEquals(1, factory.requests.size)
            assertEquals(1, delegate.countOf("song:daft punk"))
        }

    @Test
    fun blankQueriesNeverTouchNetworkOrDelegate() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(method = HttpMethod.Post, host = "music.youtube.com", pathPrefix = "/youtubei/v1/search", body = ytmFixture())
            val delegate = RecordingDelegate()
            val repository = repo(delegate, factory)

            val all = repository.searchAllUnfiltered("   ").first()
            val bundle = assertIs<Resource.Success<UnfilteredSearchBundle>>(all)
            assertTrue(assertNotNull(bundle.data).isEmpty)

            val suggestions = repository.getSuggestQuery("  ").first()
            val suggest = assertIs<Resource.Success<SearchSuggestions>>(suggestions)
            assertTrue(assertNotNull(suggest.data).queries.isEmpty())

            assertEquals(0, factory.requests.size)
            assertTrue(delegate.calls.isEmpty())
        }

    @Test
    fun typedTabSearchesCacheIndependentlyPerPrefixAndQuery() =
        runTest {
            val factory = MockKtorClientFactory()
            val delegate = RecordingDelegate()
            val repository = repo(delegate, factory)

            assertIs<Resource.Success<ArrayList<SongsResult>>>(repository.getSearchDataSong("get lucky").first())
            assertEquals(1, delegate.countOf("song:get lucky"))

            // Same query, different casing → cached.
            assertIs<Resource.Success<ArrayList<SongsResult>>>(repository.getSearchDataSong("GET  LUCKY").first())
            assertEquals(1, delegate.countOf("song:get lucky"))

            // A new query goes out again.
            assertIs<Resource.Success<ArrayList<SongsResult>>>(repository.getSearchDataSong("one more time").first())
            assertEquals(1, delegate.countOf("song:one more time"))

            // The video tab has its own cache key for the same query.
            assertIs<Resource.Success<ArrayList<VideosResult>>>(repository.getSearchDataVideo("get lucky").first())
            assertEquals(1, delegate.countOf("video:get lucky"))
        }

    @Test
    fun suggestResultsCacheUnderTheNormalizedQuery() =
        runTest {
            val factory = MockKtorClientFactory()
            val delegate = RecordingDelegate()
            val repository = repo(delegate, factory)

            val first = repository.getSuggestQuery("daft punk").first()
            val suggestions = assertIs<Resource.Success<SearchSuggestions>>(first)
            assertEquals(listOf("daft punk!"), assertNotNull(suggestions.data).queries)
            assertEquals(1, delegate.countOf("suggest:daft punk"))

            repository.getSuggestQuery("  Daft  Punk ").first()
            assertEquals(1, delegate.countOf("suggest:daft punk"))
        }
}
