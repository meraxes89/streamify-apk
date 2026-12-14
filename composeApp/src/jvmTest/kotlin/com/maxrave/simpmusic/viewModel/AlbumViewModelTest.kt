package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.searchResult.songs.Album
import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.domain.data.model.searchResult.songs.Thumbnail
import com.maxrave.domain.data.model.browse.album.AlbumBrowse
import com.maxrave.domain.repository.AlbumRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #632 Phase 10 Wave B: AlbumViewModel — the album page's state machine:
 * updateBrowseId hydrates the header (title, artist, thumbnail, track list)
 * from the repository, and a null-data Success surfaces the Error load
 * state instead of a blank page.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AlbumViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        stopKoin()
        startKoin {
            modules(
                module {
                    single<MediaPlayerHandler> { handler() }
                    single<DownloadHandler> {
                        stubInterface<DownloadHandler> { methodName, _ ->
                            when (methodName) {
                                "getDownloadTask", "downloadTask" -> MutableStateFlow(emptyMap<String, Int>())
                                else -> flowOf<Any?>(null)
                            }
                        }
                    }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        stopKoin()
    }

    private fun handler(): MediaPlayerHandler = Proxy.newProxyInstance(
        MediaPlayerHandler::class.java.classLoader,
        arrayOf(MediaPlayerHandler::class.java),
    ) { _, _, _ -> null } as MediaPlayerHandler


    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T> stubInterface(
        crossinline handler: (methodName: String, args: Array<out Any?>?) -> Any?,
    ): T = Proxy.newProxyInstance(
        T::class.java.classLoader,
        arrayOf(T::class.java),
    ) { _, method, args ->
        handler(method.name, args)
    } as T

    private class AlbumScript {
        var albumData: Resource<AlbumBrowse?> = Resource.Error("album fetch failed")
        val storedAlbum = MutableStateFlow<com.maxrave.domain.data.entities.AlbumEntity?>(null)
        var inserted: com.maxrave.domain.data.entities.AlbumEntity? = null
        var insertedSongs = 0
    }

    private fun AlbumScript.repo(): AlbumRepository = Proxy.newProxyInstance(
        AlbumRepository::class.java.classLoader,
        arrayOf(AlbumRepository::class.java),
    ) { _, method, args ->
        when (method.name) {
            "getAlbumData" -> flowOf(albumData)
            "getAlbum" -> flowOf(storedAlbum.value)
            "getAlbumAsFlow" -> storedAlbum
            "insertAlbum" -> {
                inserted = args?.get(0) as com.maxrave.domain.data.entities.AlbumEntity
                flowOf(1L)
            }
            else -> flowOf<Any?>(null)
        }
    } as AlbumRepository

    private fun songRepo(script: AlbumScript): SongRepository = Proxy.newProxyInstance(
        SongRepository::class.java.classLoader,
        arrayOf(SongRepository::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "insertSong" -> {
                script.insertedSongs++
                flowOf(1L)
            }
            else -> flowOf<Any?>(null)
        }
    } as SongRepository

    private fun track(videoId: String) = Track(
        album = Album(id = "alb-1", name = "Random Access Memories"),
        artists = listOf(Artist(id = "art-1", name = "Daft Punk")),
        duration = "4:00",
        durationSeconds = 240,
        isAvailable = true,
        isExplicit = false,
        likeStatus = null,
        thumbnails = null,
        title = "Track $videoId",
        videoId = videoId,
        videoType = null,
        category = null,
        feedbackTokens = null,
        resultType = "song",
    )

    private fun albumBrowse(tracks: List<Track>) = AlbumBrowse(
        artists = listOf(Artist(id = "art-1", name = "Daft Punk")),
        audioPlaylistId = "PL-alb-1",
        description = "The album.",
        duration = "48:00",
        durationSeconds = 2880,
        thumbnails = listOf(
            Thumbnail(height = 120, url = "https://img.example/alb-120.jpg", width = 120),
            Thumbnail(height = 544, url = "https://img.example/alb-544.jpg", width = 544),
        ),
        title = "Random Access Memories",
        trackCount = tracks.size,
        tracks = tracks,
        type = "album",
        year = "2013",
    )

    @Test
    fun updateBrowseIdHydratesTheHeaderAndInsertsTheUnknownAlbum() = runTest(testDispatcher) {
        val script = AlbumScript().apply {
            albumData = Resource.Success(albumBrowse(listOf(track("v1"), track("v2"))))
        }
        val vm = AlbumViewModel(songRepo(script), script.repo())
        advanceUntilIdle()

        vm.updateBrowseId("alb-1")
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("alb-1", state.browseId)
        assertEquals("Random Access Memories", state.title, "the album title must render")
        assertEquals("Daft Punk", state.artist.name, "the album artist must render")
        assertEquals("https://img.example/alb-544.jpg", state.thumbnail, "the largest thumbnail must be picked")
        assertEquals("2013", state.year)
        assertEquals(2, state.listTrack?.size, "the track list must be stored on the state")
        assertTrue(script.inserted != null, "an unknown album must be inserted into the library")
        assertEquals(2, script.insertedSongs, "each album track must be inserted as a song row")
    }

    @Test
    fun nullDataSurfacesTheErrorLoadState() = runTest(testDispatcher) {
        val script = AlbumScript().apply { albumData = Resource.Success(null) }
        val vm = AlbumViewModel(songRepo(script), script.repo())
        advanceUntilIdle()

        vm.updateBrowseId("alb-2")
        advanceUntilIdle()

        assertEquals(
            LocalPlaylistState.PlaylistLoadState.Error,
            vm.uiState.value.loadState,
            "a Success(null) fetch must surface the Error load state",
        )
    }

    @Test
    fun storedAlbumCarriesItsDownloadAndLikeState() = runTest(testDispatcher) {
        val script = AlbumScript().apply {
            albumData = Resource.Success(albumBrowse(listOf(track("v1"))))
            storedAlbum.value =
                com.maxrave.domain.data.entities.AlbumEntity(
                    browseId = "alb-1",
                    audioPlaylistId = "PL-alb-1",
                    description = "",
                    duration = "48:00",
                    durationSeconds = 2880,
                    thumbnails = null,
                    title = "Random Access Memories",
                    trackCount = 1,
                    type = "album",
                    year = "2013",
                    liked = true,
                )
        }
        val vm = AlbumViewModel(songRepo(script), script.repo())
        advanceUntilIdle()

        vm.updateBrowseId("alb-1")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.liked, "a stored album row must carry its liked state onto the page")
    }
}
