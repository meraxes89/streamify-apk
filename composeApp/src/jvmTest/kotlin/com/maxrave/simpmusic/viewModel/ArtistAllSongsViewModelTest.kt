package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.entities.ArtistEntity
import com.maxrave.domain.data.entities.ArtistMotionEntity
import com.maxrave.domain.data.model.browse.album.AlbumBrowse
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.browse.artist.Albums
import com.maxrave.domain.data.model.browse.artist.ArtistBrowse
import com.maxrave.domain.data.model.browse.artist.Related
import com.maxrave.domain.data.model.browse.artist.ResultAlbum
import com.maxrave.domain.data.model.browse.artist.ResultSong
import com.maxrave.domain.data.model.browse.artist.Singles
import com.maxrave.domain.data.model.browse.artist.Songs
import com.maxrave.domain.data.model.searchResult.songs.Album
import com.maxrave.domain.repository.AlbumRepository
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.repository.ArtistSongsPage
import com.maxrave.domain.utils.Resource
import com.maxrave.simpmusic.data.discography.ArtistDiscographyCache
import com.maxrave.simpmusic.data.discography.ArtistDiscographyEngine
import com.maxrave.simpmusic.data.discography.DiscographySort
import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.LocalDateTime
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ArtistAllSongsViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun streamsContinuationAndReleasesPast100SongsWithoutWaitingForScroll() =
        runTest(testDispatcher) {
            val first100 = (1..100).map { resultSong("v$it") }
            val extraAlbumTracks = (98..125).map { track("v$it") }
            val initialArtist =
                artistBrowse(
                    songs = Songs(browseId = "VL_POP", results = first100.take(50), continuation = "cont_1"),
                    albums = listOf(ResultAlbum(browseId = "ALB_1", isExplicit = false, thumbnails = emptyList(), title = "Alb 1", year = "2024")),
                    singles = emptyList(),
                )
            val pages =
                mapOf(
                    "cont_1" to
                        ArtistSongsPage(
                            tracks = (51..100).map { track("v$it") },
                            continuation = null,
                        ),
                )
            val repo = FakeArtistRepository(initialArtist, pages)
            val albumRepo = albumRepositoryWith(mapOf("ALB_1" to extraAlbumTracks))
            val vm = createViewModel(repo, albumRepo)

            vm.load("UC_TEST", "Test Artist")
            advanceUntilIdle()

            assertEquals(125, vm.uiState.value.tracks.size)
            assertFalse(vm.uiState.value.isIndexing)
        }

    @Test
    fun sortSearchAndFollowWorkInMemory() =
        runTest(testDispatcher) {
            val initialArtist =
                artistBrowse(
                    songs = Songs(browseId = "VL_POP", results = listOf(resultSong("v1")), continuation = null),
                    albums =
                        listOf(
                            ResultAlbum(browseId = "ALB_OLD", isExplicit = false, thumbnails = emptyList(), title = "Debut", year = "2010"),
                            ResultAlbum(browseId = "ALB_NEW", isExplicit = false, thumbnails = emptyList(), title = "Latest", year = "2025"),
                        ),
                    singles = emptyList(),
                )
            val repo = FakeArtistRepository(initialArtist, emptyMap())
            val albumRepo =
                albumRepositoryWith(
                    mapOf(
                        "ALB_OLD" to listOf(track("v_old")),
                        "ALB_NEW" to listOf(track("v_new")),
                    ),
                )
            val vm = createViewModel(repo, albumRepo)

            vm.load("UC_TEST", "Test Artist")
            advanceUntilIdle()

            assertEquals(3, vm.uiState.value.tracks.size)

            vm.setSortOption(DiscographySort.OLDEST)
            assertEquals(
                "v_old",
                vm.uiState.value.tracks
                    .first()
                    .videoId,
            )

            vm.setSearchQuery("v_new")
            assertEquals(
                listOf("v_new"),
                vm.uiState.value.tracks
                    .map { it.videoId },
            )

            vm.setSearchQuery("")
            vm.toggleFollowed()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.isFollowed)
            assertEquals("UC_TEST" to 1, repo.lastFollowedUpdate)
        }

    private fun createViewModel(
        artistRepo: ArtistRepository,
        albumRepo: AlbumRepository,
    ): ArtistAllSongsViewModel {
        val writer =
            object : BrainSegmentWriter {
                private val map = HashMap<String, String>()

                override suspend fun appendLine(
                    segment: String,
                    line: String,
                ): Long = 0L

                override suspend fun writeSnapshot(
                    segment: String,
                    json: String,
                ) {
                    map[segment] = json
                }

                override suspend fun readSnapshot(segment: String): String? = map[segment]

                override suspend fun readLines(segment: String): List<String> = emptyList()

                override suspend fun clearSegment(segment: String) {
                    map.remove(segment)
                }

                override suspend fun truncateLog(segment: String) = Unit
            }
        val engine =
            ArtistDiscographyEngine(
                artistRepository = artistRepo,
                albumRepository = albumRepo,
                cache = ArtistDiscographyCache(writer, clockMs = { 1_000_000L }),
                clockMs = { 1_000_000L },
                spacingDelayMs = { 0L },
                backoffDelayMs = { 0L },
            )
        return ArtistAllSongsViewModel(
            artistRepository = artistRepo,
            albumRepository = albumRepo,
            discographyEngine = engine,
        )
    }

    private class FakeArtistRepository(
        private val artist: ArtistBrowse,
        private val pages: Map<String, ArtistSongsPage>,
    ) : ArtistRepository {
        var lastFollowedUpdate: Pair<String, Int>? = null

        override fun getAllArtists(limit: Int): Flow<List<ArtistEntity>> = flowOf(emptyList())

        override fun getArtistById(id: String): Flow<ArtistEntity?> = flowOf(null)

        override suspend fun insertArtist(artistEntity: ArtistEntity) = Unit

        override suspend fun updateArtistImage(
            channelId: String,
            thumbnail: String,
        ) = Unit

        override suspend fun updateArtistNameLogo(
            channelId: String,
            nameLogoUrl: String?,
            nameLogoColor: String?,
        ) = Unit

        override suspend fun getArtistMotion(channelId: String): ArtistMotionEntity? = null

        override suspend fun upsertArtistMotion(entity: ArtistMotionEntity) = Unit

        override suspend fun updateFollowedStatus(
            channelId: String,
            followedStatus: Int,
        ): Boolean? {
            lastFollowedUpdate = channelId to followedStatus
            return true
        }

        override fun syncFollowedArtistsToYouTube(): Flow<Pair<Int, Int>> = flowOf(0 to 0)

        override fun getFollowedArtists(): Flow<List<ArtistEntity>> = flowOf(emptyList())

        override suspend fun updateArtistInLibrary(
            inLibrary: LocalDateTime,
            channelId: String,
        ) = Unit

        override fun getArtistData(channelId: String): Flow<Resource<ArtistBrowse>> = flowOf(Resource.Success(artist))

        override suspend fun getArtistSongsContinuation(continuation: String): Resource<ArtistSongsPage> =
            pages[continuation]?.let { Resource.Success(it) } ?: Resource.Error("Not found")
    }

    private fun emptyAlbumRepository(): AlbumRepository = albumRepositoryWith(emptyMap())

    private fun albumRepositoryWith(map: Map<String, List<Track>>): AlbumRepository =
        Proxy.newProxyInstance(
            AlbumRepository::class.java.classLoader,
            arrayOf(AlbumRepository::class.java),
        ) { _, method, args ->
            if (method.name == "getAlbumData") {
                val id = args[0] as String
                val tracks = map[id].orEmpty()
                flowOf(
                    Resource.Success(
                        AlbumBrowse(
                            artists = emptyList(),
                            audioPlaylistId = "",
                            description = null,
                            duration = null,
                            durationSeconds = 0,
                            thumbnails = emptyList(),
                            title = "Album",
                            trackCount = tracks.size,
                            tracks = tracks,
                            type = "Album",
                            year = null,
                        ),
                    ),
                )
            } else {
                flowOf<Any?>(null)
            }
        } as AlbumRepository

    private fun artistBrowse(
        songs: Songs,
        albums: List<ResultAlbum> = emptyList(),
        singles: List<com.maxrave.domain.data.model.browse.artist.ResultSingle> = emptyList(),
    ) = ArtistBrowse(
        albums = Albums(browseId = "", results = albums, params = ""),
        channelId = "UC_TEST",
        description = null,
        name = "Test Artist",
        radioId = null,
        related = Related(browseId = "", results = emptyList()),
        shuffleId = null,
        singles = Singles(browseId = "", params = "", results = singles),
        songs = songs,
        subscribed = false,
        subscribers = null,
        thumbnails = emptyList(),
        views = null,
        video = emptyList(),
        featuredOn = emptyList(),
        videoList = null,
    )

    private fun resultSong(id: String) =
        ResultSong(
            videoId = id,
            title = "Song $id",
            artists = emptyList(),
            album = Album(id = "alb", name = "Alb"),
            likeStatus = "INDIFFERENT",
            thumbnails = emptyList(),
            isAvailable = true,
            isExplicit = false,
            videoType = "MUSIC_VIDEO_TYPE_ATV",
        )

    private fun track(id: String) =
        Track(
            album = null,
            artists = emptyList(),
            duration = "3:00",
            durationSeconds = 180,
            isAvailable = true,
            isExplicit = false,
            likeStatus = "INDIFFERENT",
            thumbnails = emptyList(),
            title = "Track $id",
            videoId = id,
            videoType = "MUSIC_VIDEO_TYPE_ATV",
            category = null,
            feedbackTokens = null,
            resultType = null,
            year = null,
        )
}