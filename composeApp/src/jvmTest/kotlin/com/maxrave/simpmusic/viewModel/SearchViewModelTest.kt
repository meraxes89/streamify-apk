package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.entities.SearchHistory
import com.maxrave.domain.data.model.searchResult.songs.SongsResult
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.HomeRepository
import com.maxrave.domain.repository.SearchRepository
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
 * #632 Phase 10 Wave A: SearchViewModel — the search screen's state
 * machine: history is loaded newest-first at construction, song search
 * goes Loading → Success/Error with the results stored on the screen
 * state, and an Error surface never carries stale song results.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {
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

    private fun songsResult(videoId: String) = SongsResult(
        album = null,
        artists = null,
        category = null,
        duration = "3:00",
        durationSeconds = 180,
        feedbackTokens = null,
        isExplicit = false,
        resultType = "song",
        thumbnails = emptyList(),
        title = "Song $videoId",
        videoId = videoId,
        videoType = "song",
        year = Unit,
    )

    private class SearchScript {
        val history = MutableStateFlow<List<SearchHistory>>(emptyList())
        var songResult: Resource<ArrayList<SongsResult>> = Resource.Error("search failed")
        var lastSongQuery: String? = null
    }

    private fun SearchScript.repo(): SearchRepository = Proxy.newProxyInstance(
        SearchRepository::class.java.classLoader,
        arrayOf(SearchRepository::class.java),
    ) { _, method, args ->
        when (method.name) {
            "getSearchHistory" -> history
            "getSearchDataSong" -> {
                lastSongQuery = args?.get(0) as String
                flowOf(songResult)
            }
            else -> flowOf<Any?>(null)
        }
    } as SearchRepository

    private fun homeRepo(): HomeRepository = Proxy.newProxyInstance(
        HomeRepository::class.java.classLoader,
        arrayOf(HomeRepository::class.java),
    ) { _, method, _ ->
        when (method.name) {
            // The MoodAndGenres prelude in init — an Error resource keeps
            // the optional mood tiles empty without touching the network.
            "getMoodAndMomentsData" -> flowOf<Any?>(Resource.Error<Any?>("moods unavailable"))
            else -> flowOf<Any?>(null)
        }
    } as HomeRepository

    private fun dataStore(): DataStoreManager = Proxy.newProxyInstance(
        DataStoreManager::class.java.classLoader,
        arrayOf(DataStoreManager::class.java),
    ) { _, _, _ ->
        flowOf<Any?>(null)
    } as DataStoreManager

    @Test
    fun historyIsLoadedNewestFirstAtConstruction() = runTest(testDispatcher) {
        val script = SearchScript().apply {
            history.value = listOf(
                SearchHistory(query = "old query"),
                SearchHistory(query = "newest query"),
            )
        }
        val vm = SearchViewModel(
            dataStoreManager = dataStore(),
            searchRepository = script.repo(),
            homeRepository = homeRepo(),
        )
        advanceUntilIdle()

        assertEquals(listOf("newest query", "old query"), vm.searchHistory.value, "history must render newest-first (reversed storage order)")
    }

    @Test
    fun songSearchGoesLoadingToSuccessAndStoresResults() = runTest(testDispatcher) {
        val script = SearchScript().apply {
            songResult = Resource.Success(arrayListOf(songsResult("vid-1"), songsResult("vid-2")))
        }
        val vm = SearchViewModel(
            dataStoreManager = dataStore(),
            searchRepository = script.repo(),
            homeRepository = homeRepo(),
        )
        advanceUntilIdle()
        assertEquals(SearchScreenUIState.Empty, vm.searchScreenUIState.value)

        vm.searchSongs("daft punk")
        assertEquals(SearchScreenUIState.Loading, vm.searchScreenUIState.value, "search must flip to Loading synchronously")
        advanceUntilIdle()

        assertEquals(SearchScreenUIState.Success, vm.searchScreenUIState.value)
        assertEquals("daft punk", script.lastSongQuery)
        val results = vm.searchScreenState.value.searchSongsResult
        assertEquals(2, results?.size, "the fetched songs must be stored on the screen state")
        assertEquals("vid-1", results?.first()?.videoId)
    }

    @Test
    fun songSearchErrorSurfacesErrorState() = runTest(testDispatcher) {
        val script = SearchScript().apply { songResult = Resource.Error("offline") }
        val vm = SearchViewModel(
            dataStoreManager = dataStore(),
            searchRepository = script.repo(),
            homeRepository = homeRepo(),
        )
        advanceUntilIdle()

        vm.searchSongs("tame impala")
        advanceUntilIdle()

        assertEquals(SearchScreenUIState.Error, vm.searchScreenUIState.value, "a failed search must surface Error")
        assertTrue(vm.searchScreenState.value.searchSongsResult.isEmpty(), "an Error surface must not carry results from an earlier search")
    }
}
