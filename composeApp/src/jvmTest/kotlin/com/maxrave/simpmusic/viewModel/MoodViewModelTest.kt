package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.model.mood.moodmoments.MoodsMomentObject
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.HomeRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #632 Phase 10 Wave B: MoodViewModel — the shelf is fetched once per
 * params and not refetched on screen re-entry (the `loadedParams`
 * memoization), errors clear it so a retry happens, and `loading` brackets
 * the whole fetch.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MoodViewModelTest {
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

    private class HomeRepoScript {
        var getMoodDataCalls = 0
        var lastParams: String? = null
        var result: Resource<MoodsMomentObject> =
            Resource.Error("mood fetch failed")

        fun repo(): HomeRepository = Proxy.newProxyInstance(
            HomeRepository::class.java.classLoader,
            arrayOf(HomeRepository::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getMoodData" -> {
                    getMoodDataCalls++
                    lastParams = args?.get(0) as String
                    flowOf(result)
                }
                else -> flowOf<Any?>(null)
            }
        } as HomeRepository
    }

    private fun moodObject(params: String) = MoodsMomentObject(
        endpoint = "FEel_moods_endpoint/$params",
        header = "Moods",
        items = emptyList(),
        params = params,
    )

    @Test
    fun successStoresTheShelfAndLoadingBracketsTheFetch() = runTest(testDispatcher) {
        val script = HomeRepoScript().apply { result = Resource.Success(moodObject("mood-p1")) }
        val dataStore = stubInterface<DataStoreManager> { _, _ -> flowOf<Any?>(null) }
        val vm = MoodViewModel(dataStore, script.repo())

        assertTrue(!vm.loading.value, "loading must start false")
        vm.getMood("mood-p1")
        // While the coroutine is pending, loading is already true.
        assertTrue(vm.loading.value, "loading must be true while the fetch is pending")
        advanceUntilIdle()

        assertEquals("mood-p1", script.lastParams)
        assertEquals(1, script.getMoodDataCalls)
        assertEquals("mood-p1", vm.moodsMomentObject.value?.params)
        assertTrue(!vm.loading.value, "loading must be false after the fetch completes")
    }

    @Test
    fun sameParamsAreNotRefetchedWhileCached() = runTest(testDispatcher) {
        val script = HomeRepoScript().apply { result = Resource.Success(moodObject("mood-p1")) }
        val dataStore = stubInterface<DataStoreManager> { _, _ -> flowOf<Any?>(null) }
        val vm = MoodViewModel(dataStore, script.repo())

        vm.getMood("mood-p1")
        advanceUntilIdle()
        assertEquals(1, script.getMoodDataCalls)

        // Re-entry (LaunchedEffect re-fires on back navigation): no refetch.
        vm.getMood("mood-p1")
        advanceUntilIdle()
        assertEquals(1, script.getMoodDataCalls, "the same params must not be refetched while cached")

        // Different params must fetch again.
        vm.getMood("mood-p2")
        advanceUntilIdle()
        assertEquals(2, script.getMoodDataCalls)
    }

    @Test
    fun errorClearsTheShelfAndAllowsRetry() = runTest(testDispatcher) {
        val script = HomeRepoScript().apply { result = Resource.Error("network down") }
        val dataStore = stubInterface<DataStoreManager> { _, _ -> flowOf<Any?>(null) }
        val vm = MoodViewModel(dataStore, script.repo())

        vm.getMood("mood-p1")
        advanceUntilIdle()
        assertNull(vm.moodsMomentObject.value, "an Error emission must clear the shelf")
        assertTrue(!vm.loading.value)

        // A failed load must retry on the next getMood with same params
        // (loadedParams was not remembered on error).
        vm.getMood("mood-p1")
        advanceUntilIdle()
        assertEquals(2, script.getMoodDataCalls, "a failed load must retry the same params")
    }
}
