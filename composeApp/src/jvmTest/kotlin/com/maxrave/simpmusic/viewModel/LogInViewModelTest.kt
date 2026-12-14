package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.DiscordRepository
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
 * #632 Phase 10 Wave C: LogInViewModel — the manual cookie/token entry
 * forms: an sp_dc cookie flips the Spotify status, a malformed cookie is
 * rejected without crashing, and every setter lands in the store it
 * claims (the store, not the UI, is the source of truth).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LogInViewModelTest {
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

    private class DataStoreScript {
        val written = mutableMapOf<String, String?>()
        val lastfmSessionKey = MutableStateFlow("")

        fun manager(): DataStoreManager = Proxy.newProxyInstance(
            DataStoreManager::class.java.classLoader,
            arrayOf(DataStoreManager::class.java),
        ) { _, method, args ->
            when (method.name) {
                "setSpdc" -> {
                    written["spdc"] = args?.get(0) as String
                    Unit
                }
                "setVisitorData" -> {
                    written["visitorData"] = args?.get(0) as String
                    Unit
                }
                "setDataSyncId" -> {
                    written["dataSyncId"] = args?.get(0) as String
                    Unit
                }
                "setDiscordToken" -> {
                    written["discordToken"] = args?.get(0) as String
                    Unit
                }
                "getLastfmSessionKey", "lastfmSessionKey" -> lastfmSessionKey
                else -> flowOf<Any?>(null)
            }
        } as DataStoreManager
    }

    private fun discordRepo(): DiscordRepository =
        stubInterface<DiscordRepository> { methodName, _ ->
            when (methodName) {
                "getLoggedIn", "loggedIn" -> flowOf(false)
                else -> flowOf<Any?>(null)
            }
        }

    @Test
    fun spdcCookieFlipsSpotifyStatusAndIsStored() = runTest(testDispatcher) {
        val script = DataStoreScript()
        val vm = LogInViewModel(script.manager(), discordRepo())

        assertEquals(false, vm.spotifyStatus.value, "Spotify status must start false")
        vm.saveSpotifySpdc("sp_dc=abc123; sp_key=xyz; other=1")
        advanceUntilIdle()

        assertEquals("abc123", script.written["spdc"], "the sp_dc value must be persisted")
        assertTrue(vm.spotifyStatus.value, "a stored sp_dc must flip the Spotify status to signed-in")
    }

    @Test
    fun cookieWithoutSpdcStoresEmptyButDoesNotCrash() = runTest(testDispatcher) {
        val script = DataStoreScript()
        val vm = LogInViewModel(script.manager(), discordRepo())

        // No sp_dc in the cookie list: still "finished", status flips, but
        // the stored value is empty (the warning log path).
        vm.saveSpotifySpdc("sp_key=xyz; other=1")
        advanceUntilIdle()

        assertEquals("", script.written["spdc"], "a cookie without sp_dc must store the empty fallback")
        assertTrue(vm.spotifyStatus.value, "the status still flips — the login finished, just without sp_dc")
    }

    @Test
    fun settersLandInTheStore() = runTest(testDispatcher) {
        val script = DataStoreScript()
        val vm = LogInViewModel(script.manager(), discordRepo())

        vm.setVisitorData("visitor-1")
        vm.setDataSyncId("sync-2")
        vm.saveDiscordToken("discord-3")
        advanceUntilIdle()

        assertEquals("visitor-1", script.written["visitorData"])
        assertEquals("sync-2", script.written["dataSyncId"])
        assertEquals("discord-3", script.written["discordToken"])
    }

    @Test
    fun fullCookieListsAreExposedForTheWebLoginPath() = runTest(testDispatcher) {
        val script = DataStoreScript()
        val vm = LogInViewModel(script.manager(), discordRepo())

        val spotifyCookies = listOf<Pair<String, String?>>("sp_dc" to "a", "sp_key" to "b")
        val youtubeCookies = listOf<Pair<String, String?>>("VISITOR_INFO1_LIVE" to "c")
        vm.setFullSpotifyCookies(spotifyCookies)
        vm.setFullYouTubeCookies(youtubeCookies)
        advanceUntilIdle()

        assertEquals(spotifyCookies, vm.fullSpotifyCookies.value)
        assertEquals(youtubeCookies, vm.fullYouTubeCookies.value)
    }
}
