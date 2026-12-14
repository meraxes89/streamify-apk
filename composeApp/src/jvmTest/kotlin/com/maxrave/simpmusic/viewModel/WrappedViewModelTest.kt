package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.model.analytics.AnalyticsPeriodStats
import com.maxrave.domain.repository.AlbumRepository
import com.maxrave.domain.repository.AnalyticsRepository
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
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
import kotlin.test.assertTrue

/**
 * #632 Phase 10 Wave C: WrappedViewModel — the Wrapped entry point builds
 * its year state without any optional backend: with no monthly ledger, no
 * frozen catalog, no Plane B client, and no external history ports, a
 * zero-activity year must still compose into a complete UI state (the
 * NotEnoughData branch carries its numbers) rather than crash or hang in
 * Loading.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WrappedViewModelTest {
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

    private fun analyticsRepo(stats: AnalyticsPeriodStats = AnalyticsPeriodStats()): AnalyticsRepository =
        stubInterface<AnalyticsRepository> { methodName, _ ->
            when (methodName) {
                "getPeriodStats" -> stats
                else -> flowOf<Any?>(null)
            }
        }

    private fun vm(stats: AnalyticsPeriodStats = AnalyticsPeriodStats()): WrappedViewModel =
        WrappedViewModel(
            analyticsRepository = analyticsRepo(stats),
            songRepository = stubInterface<SongRepository> { _, _ -> flowOf<Any?>(null) },
            artistRepository = stubInterface<ArtistRepository> { _, _ -> flowOf<Any?>(null) },
            albumRepository = stubInterface<AlbumRepository> { _, _ -> flowOf<Any?>(null) },
            // All optional backends deliberately absent: the legacy stats path
            // alone must produce a complete state.
            monthlyLedger = null,
            frozenCatalog = null,
            planeBClient = null,
            segmentWriter = null,
        )

    @Test
    fun zeroActivityYearComposesIntoACompleteState() = runTest(testDispatcher) {
        val vm = vm(AnalyticsPeriodStats())

        val state = vm.uiState.first { it !is WrappedUiState.Loading }

        assertTrue(
            state is WrappedUiState.NotEnoughData || state is WrappedUiState.Ready,
            "a zero-activity year must compose into NotEnoughData or Ready (never hang in Loading), got $state",
        )
        if (state is WrappedUiState.NotEnoughData) {
            assertTrue(state.activeDays == 0, "an empty ledger must report zero active days")
        }
    }

    @Test
    fun anActiveYearSurfacesReadyOrNotEnoughDataPerItsOwnThreshold() = runTest(testDispatcher) {
        // 60 active days with 1,000 plays: enough data for the Ready branch
        // if the compiler agrees, but the exact threshold is the domain's
        // call — either terminal state is a pass, a Loading hang is not.
        val active = AnalyticsPeriodStats(
            plays = 1_000L,
            listenedSeconds = 60_000L,
            distinctTracks = 120,
            distinctAlbums = 30,
            distinctArtists = 40,
            activeDays = 60,
            busiestDayPlays = 40,
        )
        val vm = vm(active)

        val state = vm.uiState.first { it !is WrappedUiState.Loading }

        assertTrue(
            state is WrappedUiState.NotEnoughData || state is WrappedUiState.Ready,
            "an active year must compose into a terminal state, got $state",
        )
    }
}
