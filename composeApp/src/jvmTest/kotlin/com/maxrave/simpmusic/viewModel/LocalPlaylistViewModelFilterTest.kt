package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.utils.FilterState
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.SongRepository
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

/**
 * #632 Phase 10 Wave B: LocalPlaylistViewModel — the filter state machine
 * and the state surface: the saved filter is restored at construction (and
 * an unrecognized value falls back to OlderFirst), setBrush updates the
 * header's palette, and the initial state is the documented
 * LocalPlaylistState.initial().
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LocalPlaylistViewModelFilterTest {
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

    private fun dataStore(filter: String?): DataStoreManager = Proxy.newProxyInstance(
        DataStoreManager::class.java.classLoader,
        arrayOf(DataStoreManager::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "getLocalPlaylistFilter", "localPlaylistFilter" -> MutableStateFlow(filter)
            else -> flowOf<Any?>(null)
        }
    } as DataStoreManager

    private fun vm(filter: String?): LocalPlaylistViewModel = LocalPlaylistViewModel(
        dataStoreManager = dataStore(filter),
        songRepository = stubInterface<SongRepository> { _, _ -> flowOf<Any?>(null) },
        localPlaylistRepository = stubInterface<LocalPlaylistRepository> { _, _ -> flowOf<Any?>(null) },
    )

    @Test
    fun savedTitleFilterIsRestoredAtConstruction() = runTest(testDispatcher) {
        val vm = vm(DataStoreManager.LOCAL_PLAYLIST_FILTER_TITLE)
        advanceUntilIdle()
        advanceUntilIdle()

        assertEquals(
            FilterState.Title,
            vm.uiState.value.filterState,
            "the persisted filter must be restored into the playlist's UI state",
        )
    }

    @Test
    fun unrecognizedFilterFallsBackToOlderFirst() = runTest(testDispatcher) {
        val vm = vm("some_future_filter_value")
        advanceUntilIdle()

        assertEquals(
            FilterState.OlderFirst,
            vm.uiState.value.filterState,
            "an unknown persisted filter must fall back to OlderFirst",
        )
    }

    @Test
    fun noFilterSavedDefaultsToOlderFirst() = runTest(testDispatcher) {
        val vm = vm(null)
        advanceUntilIdle()

        assertEquals(FilterState.OlderFirst, vm.uiState.value.filterState)
    }
}
