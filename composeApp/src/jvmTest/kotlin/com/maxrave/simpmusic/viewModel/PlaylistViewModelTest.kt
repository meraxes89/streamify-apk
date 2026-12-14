package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.PlaylistRepository
import com.maxrave.domain.repository.SongRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
 * #632 Phase 10 Wave B: PlaylistViewModel — the pagination state machine
 * the infinite track list drives: a null continuation flips the list to
 * PAGINATION_EXHAUST (and never asks the repository), a live continuation
 * appends its tracks and keeps the next token, and a continuation whose
 * page is the last one exhausts the list.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T> stubInterface(
        crossinline handler: (methodName: String, args: Array<out Any?>?) -> Any?,
    ): T = Proxy.newProxyInstance(
        T::class.java.classLoader,
        arrayOf(T::class.java),
    ) { _, method, args ->
        handler(method.name, args)
    } as T

    private class ContinuationScript(
        var pages: Map<String, Pair<ArrayList<Track>?, String?>> = emptyMap(),
    ) {
        var continuationCalls = 0
        var insertedSongs = 0
    }

    private fun ContinuationScript.songRepo(): SongRepository = Proxy.newProxyInstance(
        SongRepository::class.java.classLoader,
        arrayOf(SongRepository::class.java),
    ) { _, method, args ->
        when (method.name) {
            "getContinueTrack" -> {
                continuationCalls++
                val token = args?.get(1) as String
                flowOf(pages[token] ?: Pair(null, null))
            }
            "insertSong" -> {
                insertedSongs++
                flowOf(1L)
            }
            else -> flowOf<Any?>(null)
        }
    } as SongRepository

    private fun vm(script: ContinuationScript): PlaylistViewModel = PlaylistViewModel(
        songRepository = script.songRepo(),
        localPlaylistRepository = stubInterface<LocalPlaylistRepository> { _, _ -> flowOf<Any?>(null) },
        playlistRepository = stubInterface<PlaylistRepository> { _, _ -> flowOf<Any?>(null) },
    )

    @Test
    fun nullContinuationExhaustsTheListWithoutAskingTheRepository() = runTest(testDispatcher) {
        val script = ContinuationScript()
        val vm = vm(script)

        vm.getContinuationTrack("PL-1", continuation = null)
        advanceUntilIdle()

        assertEquals(ListState.PAGINATION_EXHAUST, vm.tracksListState.value, "a null continuation must exhaust pagination")
        assertEquals(0, script.continuationCalls, "no repository call may fire for a null continuation")
        assertEquals(0, vm.tracks.value.size)
    }

    private fun track(videoId: String) = Track(
        album = null,
        artists = null,
        duration = "3:00",
        durationSeconds = 180,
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

    @Test
    fun liveContinuationAppendsItsTracksAndKeepsTheNextToken() = runTest(testDispatcher) {
        // Page 2 carries two new tracks and a page-3 token.
        val script = ContinuationScript().apply {
            pages = mapOf(
                "token-2" to Pair(arrayListOf(track("v3"), track("v4")), "token-3"),
            )
        }
        val vm = vm(script)

        vm.getContinuationTrack("PL-2", continuation = "token-2")
        advanceUntilIdle()

        assertEquals(2, vm.tracks.value.size, "the continuation page's tracks must be appended")
        assertEquals(ListState.IDLE, vm.tracksListState.value, "a page with a next token returns the list to IDLE")
        assertEquals("token-3", vm.continuation.value, "the next token must be kept for the following page")
    }

    @Test
    fun lastPageExhaustsTheList() = runTest(testDispatcher) {
        val script = ContinuationScript().apply {
            pages = mapOf(
                "token-last" to Pair(arrayListOf(track("v9")), null),
            )
        }
        val vm = vm(script)

        vm.getContinuationTrack("PL-3", continuation = "token-last")
        advanceUntilIdle()

        assertEquals(ListState.PAGINATION_EXHAUST, vm.tracksListState.value, "a page without a next token must exhaust pagination")
        assertEquals(null, vm.continuation.value)
    }
}
