package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.model.browse.artist.ArtistBrowse
import com.maxrave.domain.data.model.searchResult.songs.Thumbnail
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.repository.LyricsCanvasRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.Resource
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
 * #632 Phase 10 Wave B: ArtistViewModel — the artist page's state
 * machine: browseArtist loads the page data, tracks the liked-songs count
 * through the artist's songs, and a fetch error surfaces the Error screen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ArtistViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        stopKoin()
        startKoin { modules(module { single<MediaPlayerHandler> { handler() } }) }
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

    private class ArtistScript {
        var artistData: Resource<ArtistBrowse?> = Resource.Error("artist fetch failed")
        val likedSongs = MutableStateFlow(emptyList<com.maxrave.domain.data.entities.SongEntity>())
        val storedArtist = MutableStateFlow<com.maxrave.domain.data.entities.ArtistEntity?>(null)
        var lastChannelId: String? = null
    }

    private fun ArtistScript.repo(): ArtistRepository = Proxy.newProxyInstance(
        ArtistRepository::class.java.classLoader,
        arrayOf(ArtistRepository::class.java),
    ) { _, method, args ->
        when (method.name) {
            "getArtistData" -> {
                lastChannelId = args?.get(0) as String
                flowOf(artistData)
            }
            "getLikedSongsByArtist" -> flowOf<List<com.maxrave.domain.data.entities.SongEntity>>(emptyList())
            "getArtistById" -> storedArtist
            "insertArtist" -> Unit
            "updateArtistInLibrary" -> Unit
            else -> null
        }
    } as ArtistRepository

    private fun artistBrowse(name: String) = ArtistBrowse(
        albums = null,
        channelId = "UC-1",
        description = "French house duo.",
        name = name,
        radioId = null,
        related = null,
        shuffleId = null,
        singles = null,
        songs = null,
        video = null,
        featuredOn = null,
        videoList = null,
        subscribed = null,
        subscribers = "2,456,023 subscribers",
        thumbnails = listOf(
            Thumbnail(height = 120, url = "https://img.example/artist-120.jpg", width = 120),
            Thumbnail(height = 544, url = "https://img.example/artist-544.jpg", width = 544),
        ),
        views = "1B views",
    )

    private fun songRepo(): SongRepository = stubInterface<SongRepository> { methodName, _ ->
        when (methodName) {
            "getLikedSongsByArtist" -> flowOf(emptyList<com.maxrave.domain.data.entities.SongEntity>())
            else -> flowOf<Any?>(null)
        }
    }

    @Test
    fun browseArtistSurfacesTheLoadedPage() = runTest(testDispatcher) {
        val script = ArtistScript().apply {
            artistData = Resource.Success(artistBrowse("Daft Punk"))
        }
        val vm = ArtistViewModel(
            artistRepository = script.repo(),
            songRepository = songRepo(),
            lyricsCanvasRepository = stubInterface<LyricsCanvasRepository> { _, _ -> flowOf<Any?>(null) },
        )

        vm.browseArtist("UC-1")
        advanceUntilIdle()

        assertEquals("UC-1", script.lastChannelId)
        val state = vm.artistScreenState.value
        assertTrue(state is ArtistScreenState.Success, "a successful fetch must surface the Success screen, got $state")
        assertEquals("Daft Punk", (state as ArtistScreenState.Success).data.title)
        assertEquals("https://img.example/artist-544.jpg", state.data.imageUrl, "the largest thumbnail must be picked")
        assertEquals("2,456,023 subscribers", state.data.subscribers)
    }

    @Test
    fun fetchErrorSurfacesTheErrorScreen() = runTest(testDispatcher) {
        val script = ArtistScript().apply { artistData = Resource.Error("offline") }
        val vm = ArtistViewModel(
            artistRepository = script.repo(),
            songRepository = songRepo(),
            lyricsCanvasRepository = stubInterface<LyricsCanvasRepository> { _, _ -> flowOf<Any?>(null) },
        )

        vm.browseArtist("UC-2")
        advanceUntilIdle()

        val state = vm.artistScreenState.value
        assertTrue(state is ArtistScreenState.Error, "a failed fetch must surface the Error screen, got $state")
        assertEquals("offline", (state as ArtistScreenState.Error).message)
    }

    @Test
    fun nullDataSurfacesTheGenericErrorScreen() = runTest(testDispatcher) {
        val script = ArtistScript().apply { artistData = Resource.Success(null) }
        val vm = ArtistViewModel(
            artistRepository = script.repo(),
            songRepository = songRepo(),
            lyricsCanvasRepository = stubInterface<LyricsCanvasRepository> { _, _ -> flowOf<Any?>(null) },
        )

        vm.browseArtist("UC-3")
        advanceUntilIdle()

        val state = vm.artistScreenState.value
        assertTrue(state is ArtistScreenState.Error, "Success(null) must surface the Error screen (the else branch), got $state")
    }
}
