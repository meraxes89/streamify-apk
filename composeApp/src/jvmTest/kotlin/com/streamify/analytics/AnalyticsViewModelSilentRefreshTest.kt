package com.streamify.analytics

import com.maxrave.domain.data.entities.analytics.PlaybackEventEntity
import com.maxrave.domain.extension.now
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.AlbumRepository
import com.maxrave.domain.repository.AnalyticsRepository
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.LocalResource
import com.maxrave.simpmusic.viewModel.AnalyticsUiState
import com.maxrave.simpmusic.viewModel.AnalyticsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AnalyticsViewModelSilentRefreshTest {
    private val mainDispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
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

    @Test
    fun invalidationTransitionsSuccessToSuccessWithoutLoadingFlicker() = runTest {
        val today = now().date
        val store = mutableListOf(
            PlaybackEventEntity(
                eventId = 1L,
                timestamp = now(),
                videoId = "v_initial",
                durationSecond = 180L,
                listenedSecond = 180L,
            ),
        )
        val ledger = AnalyticsEventLedger(
            fetchPageAfter = { offset, limit, cutoff ->
                val cutoffMs = AnalyticsWindowBuilder.localDateTimeToKeyMs(cutoff)
                store
                    .filter { AnalyticsWindowBuilder.localDateTimeToKeyMs(it.timestamp) > cutoffMs }
                    .sortedByDescending { AnalyticsWindowBuilder.localDateTimeToKeyMs(it.timestamp) }
                    .drop(offset)
                    .take(limit)
            },
        )
        val engine = StreamifyAnalyticsEngine(
            ledger = ledger,
            resolveSong = { null },
            resolveArtist = { null },
            resolveAlbum = { null },
            fetchRecentLocalEvents = { emptyList() },
        )
        val bus = AnalyticsInvalidationBus()

        val dataStore = stubInterface<DataStoreManager> { methodName, _ ->
            when (methodName) {
                "getString" -> flowOf(AnalyticsUiState.DayRange.LAST_7_DAYS.name)
                else -> flowOf<Any?>(null)
            }
        }
        val analyticsRepo = stubInterface<AnalyticsRepository> { _, _ -> flowOf(emptyList<Any>()) }
        val songRepo = stubInterface<SongRepository> { _, _ -> flowOf(null) }
        val artistRepo = stubInterface<ArtistRepository> { _, _ -> flowOf(null) }
        val albumRepo = stubInterface<AlbumRepository> { _, _ -> flowOf(null) }

        val viewModel = AnalyticsViewModel(
            analyticsRepository = analyticsRepo,
            songRepository = songRepo,
            artistRepository = artistRepo,
            albumRepository = albumRepo,
            dataStoreManager = dataStore,
            analyticsEngine = engine,
            eventLedger = ledger,
            invalidationBus = bus,
            invalidationDebounceMs = 0L,
            computeDispatcher = mainDispatcher,
        )

        val statsEmissions = mutableListOf<LocalResource<*>>()
        val collector = backgroundScope.launch {
            viewModel.analyticsUIState.collect { state ->
                statsEmissions += state.stats
            }
        }

        advanceUntilIdle()
        val firstSuccessIdx = statsEmissions.indexOfFirst { it is LocalResource.Success }
        assertTrue(firstSuccessIdx >= 0)
        assertEquals(1L, viewModel.analyticsUIState.value.stats.data?.plays)

        // Emit PLAYBACK_RECORDED -> must transition directly Success -> Success without Loading.
        store += PlaybackEventEntity(
            eventId = 2L,
            timestamp = now(),
            videoId = "v_second",
            durationSecond = 180L,
            listenedSecond = 120L,
        )
        bus.notifyChanged(AnalyticsInvalidationReason.PLAYBACK_RECORDED)
        advanceUntilIdle()

        val postFirstSuccess = statsEmissions.drop(firstSuccessIdx)
        assertTrue(postFirstSuccess.none { it is LocalResource.Loading })
        assertEquals(2L, viewModel.analyticsUIState.value.stats.data?.plays)

        // Verify showRange() routes through StreamifyAnalyticsEngine as well.
        viewModel.showRange(today, today)
        advanceUntilIdle()
        assertEquals(2L, viewModel.analyticsUIState.value.stats.data?.plays)

        collector.cancel()
    }
}
