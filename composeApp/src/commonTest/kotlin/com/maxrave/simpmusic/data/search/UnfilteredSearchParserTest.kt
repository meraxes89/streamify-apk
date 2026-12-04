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
import com.maxrave.kotlinytmusicscraper.models.response.SearchResponse
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class UnfilteredSearchParserTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun queryCacheNormalizesKeysEvictsLruAndCoalescesInFlight() =
        runTest {
            val cache = SearchQueryCache(maxQueryEntries = 2, maxSuggestEntries = 2)
            cache.putQuery("SONG:${cache.normalizeQuery("  Daft  Punk ")}", listOf("a"))
            cache.putQuery("SONG:${cache.normalizeQuery("weeknd")}", listOf("b"))

            assertIs<CacheLookup.Fresh<List<String>>>(cache.getQuery<List<String>>("SONG:daft punk"))

            // Insert 3rd entry; "weeknd" is now LRU and should be evicted
            cache.putQuery("SONG:${cache.normalizeQuery("adele")}", listOf("c"))
            assertIs<CacheLookup.Miss>(cache.getQuery<List<String>>("SONG:weeknd"))
            assertIs<CacheLookup.Fresh<List<String>>>(cache.getQuery<List<String>>("SONG:daft punk"))

            // Coalesce concurrent requests
            var executions = 0
            val d1 = async {
                cache.coalesce("ALL:daft punk") {
                    executions++
                    delay(20)
                    "shared_result"
                }
            }
            val d2 = async {
                cache.coalesce("ALL:daft punk") {
                    executions++
                    "should_not_run"
                }
            }
            assertEquals("shared_result", d1.await())
            assertEquals("shared_result", d2.await())
            assertEquals(1, executions)
        }

    @Test
    fun parseSearchResponseHandlesTopCardAndLocalizedShelvesStructurally() {
        val rawPayload =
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
                                  "header": { "musicCardShelfHeaderBasicRenderer": { "title": { "runs": [{ "text": "Mejor resultado" }] } } },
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
                                  "title": { "runs": [{ "text": "Canciones" }] },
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

        val response = json.decodeFromString<SearchResponse>(rawPayload)
        val bundle = UnfilteredYtMusicSearchSource.parseSearchResponse(response)

        assertEquals(1, bundle.artists.size)
        assertEquals("UC_daft_top", bundle.artists.first().browseId)
        assertTrue(bundle.artists.first().thumbnails.first().url.contains("w544"))

        assertEquals(1, bundle.songs.size)
        assertEquals("vid_instant_crush", bundle.songs.first().videoId)
        assertEquals("Instant Crush", bundle.songs.first().title)
        assertTrue(bundle.songs.first().thumbnails.first().url.contains("w544"))
        assertEquals("PARAMS_SONGS", bundle.tabParams["SONG"])
    }

    @Test
    fun elasticSearchRepositoryCachesRepeatQueriesAndFallsBackCleanly() =
        runTest {
            var songCalls = 0
            var artistCalls = 0
            val fakeDelegate =
                object : SearchRepository {
                    override fun getSearchHistory(): Flow<List<SearchHistory>> = flowOf(emptyList())

                    override fun insertSearchHistory(searchHistory: SearchHistory): Flow<Long> = flowOf(1L)

                    override suspend fun deleteSearchHistory() {}

                    override fun getSearchDataSong(query: String): Flow<Resource<ArrayList<SongsResult>>> =
                        flow {
                            songCalls++
                            emit(
                                Resource.Success(
                                    arrayListOf(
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
                                            title = "Get Lucky",
                                            videoId = "vid_lucky",
                                            videoType = null,
                                            year = "",
                                        ),
                                    ),
                                ),
                            )
                        }

                    override fun getSearchDataVideo(query: String): Flow<Resource<ArrayList<VideosResult>>> = flowOf(Resource.Success(arrayListOf()))

                    override fun getSearchDataPodcast(query: String): Flow<Resource<ArrayList<PlaylistsResult>>> = flowOf(Resource.Success(arrayListOf()))

                    override fun getSearchDataFeaturedPlaylist(query: String): Flow<Resource<ArrayList<PlaylistsResult>>> = flowOf(Resource.Success(arrayListOf()))

                    override fun getSearchDataArtist(query: String): Flow<Resource<ArrayList<ArtistsResult>>> =
                        flow {
                            artistCalls++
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

                    override fun getSuggestQuery(query: String): Flow<Resource<SearchSuggestions>> = flowOf(Resource.Success(SearchSuggestions(emptyList(), emptyList())))
                }

            val repo = ElasticSearchRepository(delegate = fakeDelegate, unfilteredSource = null)

            // First call triggers fallback (1 song + 1 artist)
            val first = repo.searchAllUnfiltered("daft punk").first()
            assertIs<Resource.Success<UnfilteredSearchBundle>>(first)
            assertEquals(1, songCalls)
            assertEquals(1, artistCalls)

            // Repeat normalized query hits cache (0 network calls)
            val second = repo.searchAllUnfiltered("  Daft  Punk ").first()
            assertIs<Resource.Success<UnfilteredSearchBundle>>(second)
            assertEquals(1, songCalls)
            assertEquals(1, artistCalls)
        }
}
