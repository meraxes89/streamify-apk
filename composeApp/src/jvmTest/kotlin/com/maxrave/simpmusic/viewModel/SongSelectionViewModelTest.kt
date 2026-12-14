package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.entities.SongEntity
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
import kotlinx.coroutines.launch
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
 * #632 Phase 10 Wave C: SongSelectionViewModel — the multi-select song
 * actions: addToFavorite likes every not-yet-liked song exactly once (and
 * skips already-liked ones rather than re-liking), and the local-playlist
 * list the "add to playlist" sheet offers is the repository's list.
 *
 * The Koin-injected members (DownloadHandler, HomeBrain) are lazy and
 * never touched by these flows, so no Koin module is installed here — the
 * same convention as AnalyticsViewModelSilentRefreshTest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SongSelectionViewModelTest {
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

    private fun song(
        videoId: String,
        liked: Boolean,
    ) = SongEntity(
        videoId = videoId,
        duration = "3:00",
        durationSeconds = 180,
        isAvailable = true,
        isExplicit = false,
        likeStatus = if (liked) "LIKE" else "INDIFFERENT",
        title = "Song $videoId",
        videoType = "song",
        category = null,
        resultType = "song",
        liked = liked,
    )

    private class SongScript(
        var songs: List<SongEntity> = emptyList(),
    ) {
        val liked = mutableListOf<Pair<String, Int>>()
    }

    private fun SongScript.repo(): SongRepository = Proxy.newProxyInstance(
        SongRepository::class.java.classLoader,
        arrayOf(SongRepository::class.java),
    ) { _, method, args ->
        when (method.name) {
            "getSongsByListVideoId" -> flowOf(songs)
            "updateLikeStatus" -> {
                liked += (args?.get(0) as String) to (args?.get(1) as Int)
                Unit
            }
            else -> flowOf<Any?>(null)
        }
    } as SongRepository

    private fun localPlaylistRepo(vararg titles: String): LocalPlaylistRepository =
        Proxy.newProxyInstance(
            LocalPlaylistRepository::class.java.classLoader,
            arrayOf(LocalPlaylistRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getAllLocalPlaylists" -> MutableStateFlow(
                    titles.map {
                        LocalPlaylistEntity(
                            title = it,
                            thumbnail = null,
                            youtubePlaylistId = null,
                        )
                    },
                )
                else -> flowOf<Any?>(null)
            }
        } as LocalPlaylistRepository

    @Test
    fun addToFavoriteLikesOnlyNotYetLikedSongsOnce() = runTest(testDispatcher) {
        val script = SongScript().apply {
            songs = listOf(
                song("v1", liked = false),
                song("v2", liked = true), // already liked — must be skipped
                song("v3", liked = false),
            )
        }
        val vm = SongSelectionViewModel(script.repo(), localPlaylistRepo("Mixtape"))

        vm.addToFavorite(listOf("v1", "v2", "v3"))
        advanceUntilIdle()

        assertEquals(
            listOf("v1" to 1, "v3" to 1),
            script.liked,
            "only not-yet-liked songs must be liked exactly once (liked flag flips to 1)",
        )
    }

    @Test
    fun missingSongsAreSkippedSilently() = runTest(testDispatcher) {
        // The selection lists videoIds the library no longer holds (an
        // offline deletion); songsOf returns the empty list, nothing fires.
        val script = SongScript().apply { songs = emptyList() }
        val vm = SongSelectionViewModel(script.repo(), localPlaylistRepo())

        vm.addToFavorite(listOf("gone-1", "gone-2"))
        advanceUntilIdle()

        assertEquals(emptyList(), script.liked, "no like calls may fire for vanished songs")
    }

    @Test
    fun localPlaylistListFeedsTheAddToPlaylistSheet() = runTest(testDispatcher) {
        val script = SongScript()
        val vm = SongSelectionViewModel(script.repo(), localPlaylistRepo("Mixtape", "Favourites"))

        // WhileSubscribed(5000): the sheet's list only flows to a collector.
        val collected = mutableListOf<List<com.maxrave.domain.data.entities.LocalPlaylistEntity>>()
        val job = launch { vm.listLocalPlaylist.collect { collected.add(it) } }
        advanceUntilIdle()
        job.cancel()

        assertEquals(
            listOf("Mixtape", "Favourites"),
            collected.last().map { it.title },
            "the add-to-playlist sheet must offer the repository's local playlists",
        )
    }
}
