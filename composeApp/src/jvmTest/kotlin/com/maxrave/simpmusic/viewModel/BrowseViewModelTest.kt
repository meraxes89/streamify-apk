package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.model.home.BrowsePage
import com.maxrave.domain.data.model.home.Content
import com.maxrave.domain.repository.HomeRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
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
 * #632 Phase 10 Wave B: BrowseViewModel — the browse screen's state
 * machine: Loading on (re)entry, Success only for pages that actually
 * carry content (moods or contents), everything else Error. The browse
 * fetch restarts from Loading on every call — the screen's pull-to-refresh
 * contract.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BrowseViewModelTest {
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

    private class BrowseScript {
        var getBrowsePageCalls = 0
        var lastBrowseId: String? = null
        var lastParams: String? = null
        var result: Resource<BrowsePage> = Resource.Error("browse failed")
        var resultFlow: Flow<Resource<BrowsePage>>? = null
    }

    private fun BrowseScript.repo(): HomeRepository = Proxy.newProxyInstance(
        HomeRepository::class.java.classLoader,
        arrayOf(HomeRepository::class.java),
    ) { _, method, args ->
        when (method.name) {
            "getBrowsePage" -> {
                getBrowsePageCalls++
                lastBrowseId = args?.get(0) as String
                lastParams = args?.get(1) as String?
                resultFlow ?: flow { emit(result) }
            }
            else -> flowOf<Any?>(null)
        }
    } as HomeRepository

    private fun page(vararg contents: Content) = BrowsePage(
        title = "Browse",
        contents = contents.toList(),
        moods = emptyList(),
    )

    @Test
    fun successStateRequiresNonEmptyContents() = runTest(testDispatcher) {
        val script = BrowseScript().apply {
            result = Resource.Success(page(Content(album = null, artists = null, description = null, isExplicit = null, playlistId = null, browseId = null, thumbnails = emptyList(), title = "Chill", videoId = null, views = null)))
        }
        val vm = BrowseViewModel(script.repo())

        assertEquals(BrowseUIState.Loading, vm.uiState.value, "the state machine starts in Loading")
        vm.getBrowsePage("FEmusic_chill", null)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state is BrowseUIState.Success, "a page with contents must render Success, got $state")
        assertEquals("Chill", (state as BrowseUIState.Success).page.contents.single().title)
        assertEquals("FEmusic_chill", script.lastBrowseId)
        assertEquals(null, script.lastParams)
    }

    @Test
    fun emptyPageIsErrorNotSuccess() = runTest(testDispatcher) {
        // Success resource but an empty page: the "browse fetch returned
        // nothing useful" case — the VM must render Error, not a blank screen.
        val script = BrowseScript().apply { result = Resource.Success(page()) }
        val vm = BrowseViewModel(script.repo())

        vm.getBrowsePage("FEmusic_empty", null)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state is BrowseUIState.Error, "an empty Success page must surface Error, got $state")
    }

    @Test
    fun resourceErrorSurfacesErrorMessage() = runTest(testDispatcher) {
        val script = BrowseScript().apply { result = Resource.Error("offline") }
        val vm = BrowseViewModel(script.repo())

        vm.getBrowsePage("FEmusic_chill", null)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state is BrowseUIState.Error, "a Resource.Error must surface Error, got $state")
    }

    @Test
    fun refetchRestartsFromLoading() = runTest(testDispatcher) {
        val script = BrowseScript().apply {
            result = Resource.Success(
                BrowsePage(title = "Moods", contents = emptyList(), moods = emptyList()),
            )
        }
        val vm = BrowseViewModel(script.repo())

        vm.getBrowsePage("FEmusic_moods", null)
        advanceUntilIdle()
        assertTrue(vm.uiState.value is BrowseUIState.Error)

        // Second call must reset to Loading before the next result arrives.
        val pending = MutableSharedFlow<Resource<BrowsePage>>(replay = 0)
        script.resultFlow = pending
        vm.getBrowsePage("FEmusic_moods", "next-token")
        runCurrent()
        assertEquals(BrowseUIState.Loading, vm.uiState.value, "getBrowsePage must reset to Loading before the new fetch")
        pending.emit(Resource.Error("done"))
        advanceUntilIdle()
        assertEquals(2, script.getBrowsePageCalls)
        assertEquals("next-token", script.lastParams)
    }
}
