package com.maxrave.simpmusic.viewModel

import com.maxrave.common.LibraryChipType
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.AlbumRepository
import com.maxrave.domain.repository.AnalyticsRepository
import com.maxrave.domain.repository.CacheRepository
import com.maxrave.domain.repository.CommonRepository
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.PlaylistRepository
import com.maxrave.domain.repository.PodcastRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.LocalResource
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
 * #632 Phase 10 Wave A: LibraryViewModel — the saved chip is restored at
 * construction unless the user picked one in the meantime, the chip tap is
 * persisted, and the library overview card feed is relayed from
 * getLibraryOverview.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModelTest {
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

    private class DataStoreScript(
        var stringValues: Map<String, String?> = emptyMap(),
    ) {
        val written = mutableListOf<Pair<String, String>>()
        val strings = mutableMapOf<String, MutableStateFlow<String?>>(
            "library_current_screen" to MutableStateFlow(null),
            "AccountThumbUrl" to MutableStateFlow(null),
        )
        val cookie = MutableStateFlow("")
        val loggedIn = MutableStateFlow("false")

        fun manager(): DataStoreManager = Proxy.newProxyInstance(
            DataStoreManager::class.java.classLoader,
            arrayOf(DataStoreManager::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getString" -> strings.getOrPut(args?.get(0) as String) { MutableStateFlow(null) }
                "putString" -> {
                    val key = args?.get(0) as String
                    val value = args?.get(1) as String
                    strings.getOrPut(key) { MutableStateFlow(null) }.value = value
                    written += key to value
                    Unit
                }
                "cookie" -> cookie
                "loggedIn" -> loggedIn
                else -> flowOf<Any?>(null)
            }
        } as DataStoreManager
    }

    private fun commonRepo(overview: MutableStateFlow<com.maxrave.domain.data.model.library.LibraryOverview?>) =
        Proxy.newProxyInstance(
            CommonRepository::class.java.classLoader,
            arrayOf(CommonRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getLibraryOverview" -> overview
                else -> flowOf<Any?>(null)
            }
        } as CommonRepository

    private fun viewModel(
        dataStore: DataStoreManager,
        overview: MutableStateFlow<com.maxrave.domain.data.model.library.LibraryOverview?> =
            MutableStateFlow(null),
    ): LibraryViewModel = LibraryViewModel(
        dataStoreManager = dataStore,
        analyticsRepository = stubInterface<AnalyticsRepository> { _, _ -> flowOf<Any?>(null) },
        songRepository = stubInterface<SongRepository> { _, _ -> flowOf<Any?>(null) },
        commonRepository = commonRepo(overview),
        playlistRepository = stubInterface<PlaylistRepository> { _, _ -> flowOf<Any?>(null) },
        localPlaylistRepository = stubInterface<LocalPlaylistRepository> { _, _ -> flowOf<Any?>(null) },
        albumRepository = stubInterface<AlbumRepository> { _, _ -> flowOf<Any?>(null) },
        podcastRepository = stubInterface<PodcastRepository> { _, _ -> flowOf<Any?>(null) },
        cacheRepository = stubInterface<CacheRepository> { _, _ -> flowOf<Any?>(null) },
    )

    @Test
    fun savedChipIsRestoredAtConstruction() = runTest(testDispatcher) {
        val script = DataStoreScript()
        script.strings["library_current_screen"]?.value = "downloaded_playlist"
        val vm = viewModel(script.manager())
        advanceUntilIdle()

        assertEquals(LibraryChipType.DOWNLOADED_PLAYLIST, vm.currentScreen.value, "the persisted chip must be restored at construction")
    }

    @Test
    fun unknownChipValueFallsBackToYourLibrary() = runTest(testDispatcher) {
        val script = DataStoreScript()
        script.strings["library_current_screen"]?.value = "not_a_chip"
        val vm = viewModel(script.manager())
        advanceUntilIdle()

        assertEquals(LibraryChipType.YOUR_LIBRARY, vm.currentScreen.value, "an unrecognized stored value must fall back to YOUR_LIBRARY")
    }

    @Test
    fun chipTapIsPersistedAndRestored() = runTest(testDispatcher) {
        val script = DataStoreScript()
        val vm = viewModel(script.manager())
        advanceUntilIdle()

        vm.setCurrentScreen(LibraryChipType.LOCAL_PLAYLIST)
        advanceUntilIdle()

        assertEquals(LibraryChipType.LOCAL_PLAYLIST, vm.currentScreen.value)
        assertEquals("library_current_screen" to "local_playlist", script.written.single(), "the chip must be persisted through DataStore")
    }

    @Test
    fun libraryOverviewIsRelayedFromTheRepository() = runTest(testDispatcher) {
        val script = DataStoreScript()
        val overview = MutableStateFlow<com.maxrave.domain.data.model.library.LibraryOverview?>(null)
        val vm = viewModel(script.manager(), overview)
        advanceUntilIdle()

        // The overview starts as the repository's initial null.
        assertEquals(null, vm.libraryOverview.value)

        val preview =
            com.maxrave.domain.data.model.library.LibraryCollectionPreview(count = 42, thumbnails = emptyList())
        overview.value =
            com.maxrave.domain.data.model.library.LibraryOverview(
                favorite = preview,
                followed = preview,
                mostPlayed = preview,
                downloaded = preview,
            )
        advanceUntilIdle()

        assertEquals(42, vm.libraryOverview.value?.favorite?.count, "overview emissions must be relayed to the UI state")
    }
}
