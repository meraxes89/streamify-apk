package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.model.searchResult.playlists.PlaylistsResult
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.PlaylistRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.mediaservice.handler.SleepTimerState
import com.streamify.amazon.catalog.AmazonCatalogApi
import com.maxrave.domain.manager.DataStoreManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #632 Phase 10 Wave A: NowPlayingBottomSheetViewModel — the sheet's
 * playlist surfaces: local playlists and YouTube playlists feed the "add
 * to playlist" list (the VLLM liked-music entry is filtered out), and the
 * sleep-timer countdown renders on the sheet.
 *
 * The sheet reads mediaPlayerHandler in its init (BaseViewModel's Koin
 * injection), so the test installs a Koin module with a proxy handler —
 * the SoundCloudPlayerViewModelTest convention.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NowPlayingBottomSheetViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val sleepTimer = MutableStateFlow(SleepTimerState(isDone = false, timeRemaining = 0))

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        stopKoin()
        startKoin {
            modules(
                module {
                    single<MediaPlayerHandler> { handler() }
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
    ) { _, method, _ ->
        when (method.name) {
            "getSleepTimerState" -> sleepTimer
            "getPlayer" -> null
            "isPlaying" -> false
            else -> null
        }
    } as MediaPlayerHandler

    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T> stubInterface(
        crossinline handler: (methodName: String, args: Array<out Any?>?) -> Any?,
    ): T = Proxy.newProxyInstance(
        T::class.java.classLoader,
        arrayOf(T::class.java),
    ) { _, method, args ->
        handler(method.name, args)
    } as T

    private fun localPlaylist(vararg titles: String) =
        titles.map {
            LocalPlaylistEntity(
                title = it,
                thumbnail = null,
                youtubePlaylistId = null,
            )
        }

    private fun playlistsResult(browseId: String) = PlaylistsResult(
        author = "Author $browseId",
        browseId = browseId,
        category = "category",
        itemCount = "12",
        resultType = "playlist",
        thumbnails = emptyList(),
        title = browseId,
    )

    @Test
    fun localAndYouTubePlaylistsFeedTheAddToPlaylistList() = runTest(testDispatcher) {
        val localPlaylists = MutableStateFlow(localPlaylist("Road trip", "Chill"))
        val youtubePlaylists = MutableStateFlow(
            listOf(playlistsResult("VL_1"), playlistsResult("VLLM"), playlistsResult("VL_2")),
        )
        val vm = NowPlayingBottomSheetViewModel(
            dataStoreManager = stubInterface<DataStoreManager> { _, _ -> flowOf<Any?>(null) },
            localPlaylistRepository = stubInterface<LocalPlaylistRepository> { methodName, _ ->
                when (methodName) {
                    "getAllLocalPlaylists" -> localPlaylists
                    else -> flowOf<Any?>(null)
                }
            },
            playlistRepository = stubInterface<PlaylistRepository> { methodName, _ ->
                when (methodName) {
                    "getLibraryPlaylist" -> youtubePlaylists
                    else -> flowOf<Any?>(null)
                }
            },
            songRepository = stubInterface<SongRepository> { _, _ -> flowOf<Any?>(null) },
            amazonCatalog = stubInterface<AmazonCatalogApi> { _, _ -> null },
        )
        advanceUntilIdle()

        assertEquals(listOf("Road trip", "Chill"), vm.uiState.value.listLocalPlaylist.map { it.title }, "local playlists must feed the sheet's list")
        assertEquals(
            listOf("VL_1", "VL_2"),
            vm.uiState.value.listYouTubePlaylist.map { it.browseId },
            "the VLLM liked-music entry must be filtered from the YouTube list",
        )
    }

    @Test
    fun sleepTimerCountdownRendersOnTheSheet() = runTest(testDispatcher) {
        val localPlaylists = MutableStateFlow(emptyList<LocalPlaylistEntity>())
        val youtubePlaylists = MutableStateFlow<List<PlaylistsResult>?>(null)
        val vm = NowPlayingBottomSheetViewModel(
            dataStoreManager = stubInterface<DataStoreManager> { _, _ -> flowOf<Any?>(null) },
            localPlaylistRepository = stubInterface<LocalPlaylistRepository> { methodName, _ ->
                when (methodName) {
                    "getAllLocalPlaylists" -> localPlaylists
                    else -> flowOf<Any?>(null)
                }
            },
            playlistRepository = stubInterface<PlaylistRepository> { methodName, _ ->
                when (methodName) {
                    "getLibraryPlaylist" -> youtubePlaylists
                    else -> flowOf<Any?>(null)
                }
            },
            songRepository = stubInterface<SongRepository> { _, _ -> flowOf<Any?>(null) },
            amazonCatalog = stubInterface<AmazonCatalogApi> { _, _ -> null },
        )
        advanceUntilIdle()

        assertEquals(0, vm.uiState.value.sleepTimer.timeRemaining)

        sleepTimer.value = SleepTimerState(isDone = false, timeRemaining = 42)
        advanceUntilIdle()

        assertEquals(42, vm.uiState.value.sleepTimer.timeRemaining, "the sleep timer's remaining minutes must render on the sheet")
        assertTrue(!vm.uiState.value.sleepTimer.isDone)
    }
}
