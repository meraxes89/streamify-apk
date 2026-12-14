package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.domain.data.model.podcast.PodcastBrowse
import com.maxrave.domain.data.entities.PodcastsEntity
import com.maxrave.domain.repository.PodcastRepository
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
 * #632 Phase 10 Wave B: PodcastViewModel — the podcast page's state
 * machine: Loading on entry, Success carries the fetched browse data, and
 * the favorite flag tracks the saved entity (null entity → not favorite).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PodcastViewModelTest {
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

    private class PodcastScript {
        val entity = MutableStateFlow<PodcastsEntity?>(null)
        var browse: Resource<PodcastBrowse> = Resource.Error("podcast fetch failed")
    }

    private fun PodcastScript.repo(): PodcastRepository = Proxy.newProxyInstance(
        PodcastRepository::class.java.classLoader,
        arrayOf(PodcastRepository::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "getPodcast" -> entity
            "getPodcastData" -> flowOf(browse)
            "insertPodcast", "favoritePodcast" -> flowOf(1L)
            "insertEpisodes" -> flowOf(listOf(1L))
            "updatePodcastInLibraryNow" -> flowOf(1)
            else -> flowOf<Any?>(null)
        }
    } as PodcastRepository

    private fun podcastBrowse() = PodcastBrowse(
        title = "Song Exploder",
        author = Artist(
            id = "UC-artist-1",
            name = "Song Exploder",
        ),
        authorThumbnail = "https://img.example/author.jpg",
        thumbnail = emptyList(),
        description = "Episodes broken down.",
        listEpisode = emptyList(),
    )

    @Test
    fun successSurfacesTheBrowseData() = runTest(testDispatcher) {
        val script = PodcastScript().apply { browse = Resource.Success(podcastBrowse()) }
        val vm = PodcastViewModel(script.repo())

        assertEquals(PodcastUIState.Loading, vm.uiState.value, "the page starts in Loading")
        vm.getPodcastBrowse("pod-1")
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state is PodcastUIState.Success, "a successful fetch must surface Success, got $state")
        assertEquals("pod-1", (state as PodcastUIState.Success).id)
        assertEquals("Song Exploder", state.data.title)
        assertEquals(false, vm.isFavorite.value, "a null entity must render as not-favorite")
    }

    @Test
    fun fetchErrorSurfacesErrorState() = runTest(testDispatcher) {
        val script = PodcastScript().apply { browse = Resource.Error("offline") }
        val vm = PodcastViewModel(script.repo())

        vm.getPodcastBrowse("pod-2")
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state is PodcastUIState.Error, "a failed fetch must surface Error, got $state")
        assertEquals("offline", (state as PodcastUIState.Error).message)
    }

    @Test
    fun favoriteFlagMirrorsTheSavedEntity() = runTest(testDispatcher) {
        val script = PodcastScript().apply { browse = Resource.Success(podcastBrowse()) }
        val vm = PodcastViewModel(script.repo())

        vm.getPodcastBrowse("pod-3")
        advanceUntilIdle()
        assertEquals(false, vm.isFavorite.value)

        // The saved entity flips the flag when the page is fetched again.
        script.entity.value =
            PodcastsEntity(
                podcastId = "pod-3",
                title = "Song Exploder",
                authorId = "UC-artist-1",
                authorName = "Song Exploder",
                authorThumbnail = null,
                description = null,
                thumbnail = null,
                isFavorite = true,
                listEpisodes = emptyList(),
            )
        vm.getPodcastBrowse("pod-3")
        advanceUntilIdle()
        assertEquals(true, vm.isFavorite.value, "an entity with isFavorite=true must render the page as favorited")
    }
}
