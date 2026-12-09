package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.model.home.HomeItem
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.HomeRepository
import com.maxrave.domain.utils.Resource
import com.streamify.brain.api.AnchorArtist
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.HomeBrain
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.HomeFeedSnapshot
import com.streamify.brain.api.Signal
import com.streamify.brain.api.TasteCore
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.spi.ExposureRecord
import com.streamify.brain.spi.ExposureStorePort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeViewModelTest {

    private fun fakeDataStore(): DataStoreManager {
        val backing = HashMap<String, MutableStateFlow<String?>>()
        return Proxy.newProxyInstance(
            DataStoreManager::class.java.classLoader,
            arrayOf(DataStoreManager::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getString" -> {
                    val key = args[0] as String
                    backing.getOrPut(key) { MutableStateFlow(null) }
                }
                "putString" -> {
                    val key = args[0] as String
                    val value = args[1] as String
                    backing.getOrPut(key) { MutableStateFlow(null) }.value = value
                    Unit
                }
                else -> null
            }
        } as DataStoreManager
    }

    private fun fakeHomeRepository(): HomeRepository =
        Proxy.newProxyInstance(
            HomeRepository::class.java.classLoader,
            arrayOf(HomeRepository::class.java),
        ) { _, _, _ ->
            emptyFlow<Any>()
        } as HomeRepository

    private class FakeHomeBrain : HomeBrain {
        val events = ArrayList<HomeEvent>()
        var onRefresh: suspend (Boolean) -> Unit = {}

        override val feed: StateFlow<HomeFeedSnapshot> = MutableStateFlow(HomeFeedSnapshot.Empty)
        override val tasteCore: TasteCore = object : TasteCore {
            override val snapshot: StateFlow<TasteSnapshot> = MutableStateFlow(TasteSnapshot())
            override fun scoreArtist(id: ArtistId): Double = 0.0
            override fun scoreGenre(id: GenreId): Double = 0.0
            override fun relatedArtists(limit: Int): List<ArtistId> = emptyList()
            override fun circadianBoost(artistIds: List<ArtistId>, genres: List<GenreId>, hourOfDay: Int): Double = 0.0
            override suspend fun ingest(signal: Signal) = Unit
            override suspend fun syncFromLog() = Unit
            override suspend fun rebuild() = Unit
        }

        override fun currentConfig(): HomeBrainConfig = HomeBrainConfig()
        override fun onEvent(event: HomeEvent) {
            events.add(event)
        }
        override suspend fun refresh(forceRemote: Boolean) = onRefresh(forceRemote)
        override suspend fun applyStagedRefresh() = Unit
        override suspend fun saveCalibration(artists: List<AnchorArtist>, genres: List<GenreId>) = Unit
        override fun updateConfig(transform: (HomeBrainConfig) -> HomeBrainConfig) = Unit
    }

    private class RecordingExposureStore : ExposureStorePort {
        var flushCalls: Int = 0
        val flushed = CompletableDeferred<Unit>()

        override suspend fun readRecent(sinceEpochMs: Long): List<ExposureRecord> = emptyList()
        override suspend fun append(record: ExposureRecord) = Unit
        override suspend fun pruneBefore(cutoffEpochMs: Long) = Unit
        override suspend fun clearDismissed(trackKey: TrackKey?, artistIds: List<ArtistId>) = Unit
        override suspend fun flush() {
            flushCalls++
            flushed.complete(Unit)
        }
    }

    @Test
    fun exposedUiFlowsAreReadOnlyAndNotMutableFlows() = runBlocking {
        val workScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val vm = HomeViewModel(
                dataStoreManager = fakeDataStore(),
                homeRepository = fakeHomeRepository(),
                homeBrain = FakeHomeBrain(),
                workScope = workScope,
                autoInit = false,
            )

            assertFalse(vm.loading is MutableStateFlow<*>)
            assertFalse(vm.loadingChart is MutableStateFlow<*>)
            assertFalse(vm.regionCodeChart is MutableStateFlow<*>)
            assertFalse(vm.showSnackBarErrorState is MutableSharedFlow<*>)
        } finally {
            workScope.cancel()
        }
    }

    @Test
    fun refreshHomeBrainCancelsPreviousInFlightRefresh() = runBlocking {
        val firstStarted = CompletableDeferred<Unit>()
        val firstGate = CompletableDeferred<Unit>()
        val secondDone = CompletableDeferred<Unit>()
        var firstCancelled = false
        var calls = 0

        val brain = FakeHomeBrain().apply {
            onRefresh = { _ ->
                calls++
                if (calls == 1) {
                    firstStarted.complete(Unit)
                    try {
                        firstGate.await()
                    } catch (ce: CancellationException) {
                        firstCancelled = true
                        throw ce
                    }
                } else {
                    secondDone.complete(Unit)
                }
            }
        }
        val workScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val vm = HomeViewModel(
                dataStoreManager = fakeDataStore(),
                homeRepository = fakeHomeRepository(),
                homeBrain = brain,
                brainComputeDispatcher = Dispatchers.Default,
                workScope = workScope,
                autoInit = false,
            )

            vm.refreshHomeBrain(forceRemote = false)
            withTimeout(2_000L) { firstStarted.await() }

            // Triggering via exploreChart or setParams must funnel through refreshHomeBrain and cancel job #1.
            vm.exploreChart("US", refreshBrain = true)
            withTimeout(2_000L) { secondDone.await() }
            withTimeout(2_000L) {
                while (!firstCancelled) {
                    delay(10L)
                }
            }

            assertTrue(firstCancelled, "Superseded brain refresh must be cancelled before starting a new one")
            assertEquals(2, calls)
        } finally {
            workScope.cancel()
        }
    }

    @Test
    fun flushBrainExposuresRunsOnInjectedFlushScope() = runBlocking {
        val exposureStore = RecordingExposureStore()
        val flushScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val workScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val vm = HomeViewModel(
                dataStoreManager = fakeDataStore(),
                homeRepository = fakeHomeRepository(),
                homeBrain = FakeHomeBrain(),
                exposureStore = exposureStore,
                flushScope = flushScope,
                brainComputeDispatcher = Dispatchers.Default,
                workScope = workScope,
                autoInit = false,
            )

            // Cancel workScope first to verify flushBrainExposures runs on the injected flushScope.
            workScope.cancel()
            vm.flushBrainExposures()
            withTimeout(2_000L) { exposureStore.flushed.await() }

            assertEquals(1, exposureStore.flushCalls)
        } finally {
            flushScope.cancel()
            workScope.cancel()
        }
    }

    @Test
    fun setParamsAlwaysForwardsCanonicalMoodKeyAlongsideLocalizedLabel() = runBlocking {
        val brain = FakeHomeBrain()
        val workScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val vm = HomeViewModel(
                dataStoreManager = fakeDataStore(),
                homeRepository = fakeHomeRepository(),
                homeBrain = brain,
                workScope = workScope,
                autoInit = false,
            )

            vm.setParams(HomeViewModel.HOME_PARAMS_FOCUS, moodLabel = "تركيز")

            val event = brain.events.filterIsInstance<HomeEvent.MoodFilterChanged>().single()
            assertEquals(HomeViewModel.HOME_PARAMS_FOCUS, event.moodParams)
            assertEquals("تركيز", event.moodLabel)
            assertEquals("focus", event.moodKey)
        } finally {
            workScope.cancel()
        }
    }

    @Test
    fun finiteBrainQueueDoesNotUseRadioPlaylistId() = runBlocking {
        val workScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val vm = HomeViewModel(
                dataStoreManager = fakeDataStore(),
                homeRepository = fakeHomeRepository(),
                homeBrain = FakeHomeBrain(),
                workScope = workScope,
                autoInit = false,
            )
            val items = listOf(
                com.streamify.brain.api.RankedTrackItem(
                    candidate = com.streamify.brain.api.CandidateItem(
                        trackKey = TrackKey("vid_1"),
                        videoId = "vid_1",
                        title = "Track One",
                        sourcePool = com.streamify.brain.api.SlotPool.FAMILIAR,
                        originTag = com.streamify.brain.api.OriginTag.FAVORITES,
                    ),
                    score = 1.0,
                    breakdown = com.streamify.brain.api.ScoreBreakdown(
                        total = 1.0,
                        components = emptyMap(),
                        fatigueMultiplier = 1.0,
                        dominantReason = com.streamify.brain.api.Reason.YourTopSong,
                    ),
                    reason = com.streamify.brain.api.Reason.YourTopSong,
                ),
            )

            val (finiteQueue, _) = vm.buildBrainQueueData(items, startRadioFromSingle = false)
            assertEquals(com.maxrave.domain.mediaservice.handler.PlaylistType.PLAYLIST, finiteQueue.playlistType)
            assertEquals(null, finiteQueue.playlistId)

            val (radioQueue, _) = vm.buildBrainQueueData(items, startRadioFromSingle = true)
            assertEquals(com.maxrave.domain.mediaservice.handler.PlaylistType.RADIO, radioQueue.playlistType)
            assertEquals("RDAMVMvid_1", radioQueue.playlistId)
        } finally {
            workScope.cancel()
        }
    }

    @Test
    fun flushBrainExposuresCoalescesConcurrentCallsIntoSingleTrackedJob() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val gatedStore = object : ExposureStorePort {
            override suspend fun readRecent(sinceEpochMs: Long): List<ExposureRecord> = emptyList()
            override suspend fun append(record: ExposureRecord) {}
            override suspend fun pruneBefore(cutoffEpochMs: Long) {}
            override suspend fun flush() {
                calls++
                gate.await()
            }
        }
        val flushScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val workScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val vm = HomeViewModel(
                dataStoreManager = fakeDataStore(),
                homeRepository = fakeHomeRepository(),
                homeBrain = FakeHomeBrain(),
                exposureStore = gatedStore,
                flushScope = flushScope,
                brainComputeDispatcher = Dispatchers.Default,
                workScope = workScope,
                autoInit = false,
            )

            val job1 = vm.flushBrainExposures()
            val job2 = vm.flushBrainExposures()
            assertEquals(job1, job2, "Concurrent flushBrainExposures() must reuse the active Job")

            gate.complete(Unit)
            withTimeout(2_000L) { job1?.join() }
            assertEquals(1, calls)
        } finally {
            flushScope.cancel()
            workScope.cancel()
        }
    }

    private fun testDataStore(): DataStoreManager {
        val backing = HashMap<String, MutableStateFlow<String?>>()
        val emptyTextFlow = MutableStateFlow("")
        return Proxy.newProxyInstance(
            DataStoreManager::class.java.classLoader,
            arrayOf(DataStoreManager::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getString" -> {
                    val key = args[0] as String
                    backing.getOrPut(key) { MutableStateFlow(null) }
                }
                "putString" -> {
                    val key = args[0] as String
                    val value = args[1] as String
                    backing.getOrPut(key) { MutableStateFlow(null) }.value = value
                    Unit
                }
                "getLocation", "getChartKey", "getCookie" -> emptyTextFlow
                else -> emptyTextFlow
            }
        } as DataStoreManager
    }

    private fun testShelf(title: String): HomeItem = HomeItem(
        contents = emptyList(),
        title = title,
    )

    @Test
    fun getHomeItemListEagerlyPreloadsFirstContinuationAndDeduplicatesShelves() = runBlocking {
        val workScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val continueCalls = ArrayList<String>()
        val repo = Proxy.newProxyInstance(
            HomeRepository::class.java.classLoader,
            arrayOf(HomeRepository::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getHomeData" -> flowOf(
                    Resource.Success(
                        Triple("cont_1", listOf(testShelf("Quick picks"), testShelf("Listen again")), null),
                    ),
                )
                "getHomeDataContinue" -> {
                    val token = args[0] as String
                    continueCalls.add(token)
                    flowOf(
                        Resource.Success(
                            Pair("cont_2", listOf(testShelf("Listen again"), testShelf("Page 1 Shelf"))),
                        ),
                    )
                }
                "getMoodAndMomentsData" -> flowOf(Resource.Error<Any>("skip"))
                "getChartData" -> flowOf(Resource.Error<Any>("skip"))
                "getNewRelease" -> flowOf(Resource.Error<Any>("skip"))
                else -> emptyFlow<Any>()
            }
        } as HomeRepository

        try {
            val vm = HomeViewModel(
                dataStoreManager = testDataStore(),
                homeRepository = repo,
                homeBrain = FakeHomeBrain(),
                workScope = workScope,
                autoInit = false,
            )

            vm.getHomeItemList(params = null, refreshBrain = false)
            withTimeout(5_000L) {
                vm.continuation.first { it == "cont_2" }
                vm.homeListState.first { it != ListState.LOADING && it != ListState.PAGINATING }
            }

            assertEquals(listOf("cont_1"), continueCalls)
            assertEquals(
                listOf("Quick picks", "Listen again", "Page 1 Shelf"),
                vm.homeItemList.value.map { it.title },
            )
            assertEquals("cont_2", vm.continuation.value)
            assertEquals(ListState.IDLE, vm.homeListState.value)
        } finally {
            workScope.cancel()
        }
    }

    @Test
    fun getContinueHomeItemPreventsDuplicateContinuationLoops() = runBlocking {
        val workScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val continueCalls = ArrayList<String>()
        val repo = Proxy.newProxyInstance(
            HomeRepository::class.java.classLoader,
            arrayOf(HomeRepository::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getHomeData" -> flowOf(
                    Resource.Success(
                        Triple("cont_1", listOf(testShelf("Quick picks")), null),
                    ),
                )
                "getHomeDataContinue" -> {
                    val token = args[0] as String
                    continueCalls.add(token)
                    when (token) {
                        "cont_1" -> flowOf(Resource.Success(Pair("cont_loop", listOf(testShelf("Page 1")))))
                        else -> flowOf(Resource.Success(Pair("cont_loop", listOf(testShelf("Loop Shelf")))))
                    }
                }
                "getMoodAndMomentsData", "getChartData", "getNewRelease" -> flowOf(Resource.Error<Any>("skip"))
                else -> emptyFlow<Any>()
            }
        } as HomeRepository

        try {
            val vm = HomeViewModel(
                dataStoreManager = testDataStore(),
                homeRepository = repo,
                homeBrain = FakeHomeBrain(),
                workScope = workScope,
                autoInit = false,
            )

            vm.getHomeItemList(params = null, refreshBrain = false)
            withTimeout(5_000L) {
                vm.continuation.first { it == "cont_loop" }
            }
            // Eager preload already consumed cont_1 -> continuation is now cont_loop.
            vm.getContinueHomeItem("cont_loop")
            withTimeout(5_000L) {
                vm.continuation.first { it == null }
                vm.homeListState.first { it != ListState.PAGINATING }
            }
            // Calling again with the same already-requested token must not re-fetch.
            vm.getContinueHomeItem("cont_loop")

            assertEquals(listOf("cont_1", "cont_loop"), continueCalls)
            assertEquals(null, vm.continuation.value)
            assertEquals(ListState.IDLE, vm.homeListState.value)
        } finally {
            workScope.cancel()
        }
    }

    @Test
    fun homeChipFeedPagerContinuesActiveChipThenCyclesPoolAndResets() {
        val pager = HomeChipFeedPager(
            chipPool = listOf("chip_a", "chip_b"),
            random = kotlin.random.Random(0),
        )
        assertTrue(pager.hasMore(isFiltered = false))
        assertFalse(pager.hasMore(isFiltered = true))

        val first = pager.nextRequest(isFiltered = false) as ChipFeedRequest.Initial
        pager.onPageLoaded("chip_cont_1")
        assertTrue(pager.hasMore(isFiltered = false))

        val second = pager.nextRequest(isFiltered = false) as ChipFeedRequest.Continue
        assertEquals(first.params, second.params)
        assertEquals("chip_cont_1", second.token)
        pager.onPageLoaded(null)

        val third = pager.nextRequest(isFiltered = false) as ChipFeedRequest.Initial
        assertTrue(third.params != first.params)
        pager.onPageLoaded(null)

        assertFalse(pager.hasMore(isFiltered = false))
        assertEquals(null, pager.nextRequest(isFiltered = false))

        pager.reset()
        assertTrue(pager.hasMore(isFiltered = false))
    }

    @Test
    fun unfilteredHomeChainsIntoMoodChipsWhenMainContinuationExhausts() = runBlocking {
        val workScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val requestedParams = ArrayList<String?>()
        val repo = Proxy.newProxyInstance(
            HomeRepository::class.java.classLoader,
            arrayOf(HomeRepository::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getHomeData" -> {
                    val param = args[0] as String?
                    requestedParams.add(param)
                    if (param == null) {
                        flowOf(Resource.Success(Triple(null, listOf(testShelf("Main Shelf")), null)))
                    } else {
                        flowOf(Resource.Success(Triple(null, listOf(testShelf("Chip $param")), null)))
                    }
                }
                "getHomeDataContinue" -> flowOf(Resource.Success(Pair(null, emptyList<HomeItem>())))
                "getMoodAndMomentsData", "getChartData", "getNewRelease" -> flowOf(Resource.Error<Any>("skip"))
                else -> emptyFlow<Any>()
            }
        } as HomeRepository

        try {
            val vm = HomeViewModel(
                dataStoreManager = testDataStore(),
                homeRepository = repo,
                homeBrain = FakeHomeBrain(),
                workScope = workScope,
                autoInit = false,
            )

            vm.getHomeItemList(params = null, refreshBrain = false)
            withTimeout(5_000L) {
                vm.homeListState.first { it != ListState.LOADING }
            }
            assertEquals(ListState.IDLE, vm.homeListState.value)

            vm.getContinueHomeItem(null)
            withTimeout(5_000L) {
                vm.homeItemList.first { it.size >= 2 }
                vm.homeListState.first { it != ListState.PAGINATING }
            }
            assertEquals(2, requestedParams.size)
            val chosenChip = requestedParams[1]
            assertTrue(chosenChip != null && chosenChip in HomeChipFeedPager.DEFAULT_CHIP_POOL)
            assertEquals(listOf("Main Shelf", "Chip $chosenChip"), vm.homeItemList.value.map { it.title })
            assertEquals(ListState.IDLE, vm.homeListState.value)
        } finally {
            workScope.cancel()
        }
    }

    @Test
    fun filteredHomeDoesNotChainIntoOtherMoodChips() = runBlocking {
        val workScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val requestedParams = ArrayList<String?>()
        val repo = Proxy.newProxyInstance(
            HomeRepository::class.java.classLoader,
            arrayOf(HomeRepository::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getHomeData" -> {
                    requestedParams.add(args[0] as String?)
                    flowOf(Resource.Success(Triple(null, listOf(testShelf("Focus Shelf")), null)))
                }
                "getMoodAndMomentsData", "getChartData", "getNewRelease" -> flowOf(Resource.Error<Any>("skip"))
                else -> emptyFlow<Any>()
            }
        } as HomeRepository

        try {
            val vm = HomeViewModel(
                dataStoreManager = testDataStore(),
                homeRepository = repo,
                homeBrain = FakeHomeBrain(),
                workScope = workScope,
                autoInit = false,
            )

            vm.setParams(HomeViewModel.HOME_PARAMS_FOCUS)
            vm.getHomeItemList(params = HomeViewModel.HOME_PARAMS_FOCUS, refreshBrain = false)
            withTimeout(5_000L) {
                vm.homeListState.first { it != ListState.LOADING }
            }
            assertEquals(ListState.PAGINATION_EXHAUST, vm.homeListState.value)

            vm.getContinueHomeItem(null)
            assertEquals(listOf<String?>(HomeViewModel.HOME_PARAMS_FOCUS), requestedParams)
        } finally {
            workScope.cancel()
        }
    }

    @Test
    fun pageZeroPublishesBeforeQuickPicksContinuationHunt() = runBlocking {
        val workScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val contGate = CompletableDeferred<Unit>()
        val repo = Proxy.newProxyInstance(
            HomeRepository::class.java.classLoader,
            arrayOf(HomeRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getHomeData" -> flowOf(
                    Resource.Success(Triple("cont-1", listOf(testShelf("Listen again")), null)),
                )
                "getHomeDataContinue" -> kotlinx.coroutines.flow.flow {
                    contGate.await()
                    emit(Resource.Success(Triple(null, listOf(testShelf("Quick picks")), null)))
                }
                "getMoodAndMomentsData", "getChartData", "getNewRelease" -> flowOf(Resource.Error<Any>("skip"))
                else -> emptyFlow<Any>()
            }
        } as HomeRepository

        try {
            val vm = HomeViewModel(
                dataStoreManager = testDataStore(),
                homeRepository = repo,
                homeBrain = FakeHomeBrain(),
                workScope = workScope,
                autoInit = false,
            )

            vm.getHomeItemList(params = null, refreshBrain = false)
            val pageZero = withTimeout(5_000L) {
                vm.homeItemList.first { it.isNotEmpty() }
            }
            assertEquals(listOf("Listen again"), pageZero.map { it.title })

            contGate.complete(Unit)
            val updated = withTimeout(5_000L) {
                vm.homeItemList.first { list -> list.any { it.title == "Quick picks" } }
            }
            assertEquals(listOf("Quick picks", "Listen again"), updated.map { it.title })
        } finally {
            workScope.cancel()
        }
    }
}
