package com.maxrave.simpmusic.viewModel

import androidx.lifecycle.viewModelScope
import com.maxrave.common.Config
import com.maxrave.common.SELECTED_LANGUAGE
import com.maxrave.common.SUPPORTED_LANGUAGE
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.home.HomeDataCombine
import com.maxrave.domain.data.model.home.HomeItem
import com.maxrave.domain.data.model.home.chart.Chart
import com.maxrave.domain.data.model.mood.Mood
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.manager.DataStoreManager.Values.TRUE
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.repository.HomeRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.simpmusic.utils.appendDeduplicated
import com.maxrave.simpmusic.utils.isExactQuickPicksShelf
import com.maxrave.simpmusic.utils.pinQuickPicksToTop
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.startup.BootStage
import com.maxrave.simpmusic.startup.ColdStartGate
import com.maxrave.simpmusic.viewModel.base.BaseViewModel
import com.streamify.brain.adapter.HomeBrainPreferenceKeys
import com.streamify.brain.adapter.HomeSingleFlightCache
import com.streamify.brain.adapter.PlaybackBrainObserver
import com.streamify.brain.adapter.toDomainTrack
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.HomeBrain
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.HomeFeedSnapshot
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.TrackKey
import com.streamify.brain.spi.ExposureStorePort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.music_video
import simpmusic.composeapp.generated.resources.new_release
import simpmusic.composeapp.generated.resources.quick_picks
import simpmusic.composeapp.generated.resources.song
import simpmusic.composeapp.generated.resources.view_count

class HomeViewModel(
    private val dataStoreManager: DataStoreManager,
    private val homeRepository: HomeRepository,
    private val homeBrain: HomeBrain,
    private val exposureStore: ExposureStorePort? = null,
    private val flushScope: CoroutineScope? = null,
    private val brainComputeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val workScope: CoroutineScope? = null,
    private val homeSingleFlight: HomeSingleFlightCache? = null,
    autoInit: Boolean = true,
) : BaseViewModel() {
    private val brainScope: CoroutineScope
        get() = workScope ?: viewModelScope

    val homeFeed: StateFlow<HomeFeedSnapshot> = homeBrain.feed

    val showDebugScores: StateFlow<Boolean> =
        dataStoreManager
            .getString(HomeBrainPreferenceKeys.DEBUG_SCORE_INSPECTOR)
            .map { it == TRUE }
            .stateIn(brainScope, SharingStarted.WhileSubscribed(5_000), false)

    private var brainRefreshJob: Job? = null
    private var chartJob: Job? = null
    private val _homeItemList: MutableStateFlow<List<HomeItem>> =
        MutableStateFlow(arrayListOf())
    val homeItemList: StateFlow<List<HomeItem>> = _homeItemList

    private var _homeListState = MutableStateFlow<ListState>(ListState.IDLE)
    val homeListState: StateFlow<ListState> = _homeListState

    private var _continuation = MutableStateFlow<String?>(null)
    val continuation: StateFlow<String?> = _continuation

    private val _exploreMoodItem: MutableStateFlow<Mood?> = MutableStateFlow(null)
    val exploreMoodItem: StateFlow<Mood?> = _exploreMoodItem
    private val _accountInfo: MutableStateFlow<Pair<String?, String?>?> = MutableStateFlow(null)
    val accountInfo: StateFlow<Pair<String?, String?>?> = _accountInfo

    private var homeJob: Job? = null
    private var preloadJob: Job? = null
    private var paginationJob: Job? = null
    private val paginationInProgress = MutableStateFlow(false)
    private val requestedContinuations = HashSet<String>()
    private val chipFeedPager = HomeChipFeedPager()

    private val _showSnackBarErrorState =
        MutableSharedFlow<String>(
            replay = 0,
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    val showSnackBarErrorState: SharedFlow<String> = _showSnackBarErrorState.asSharedFlow()

    private val _chart: MutableStateFlow<Chart?> = MutableStateFlow(null)
    val chart: StateFlow<Chart?> = _chart
    private val _newRelease: MutableStateFlow<List<HomeItem>> = MutableStateFlow(arrayListOf())
    val newRelease: StateFlow<List<HomeItem>> = _newRelease
    private val _regionCodeChart: MutableStateFlow<String?> = MutableStateFlow(null)
    val regionCodeChart: StateFlow<String?> = _regionCodeChart.asStateFlow()

    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()
    private val _loadingChart = MutableStateFlow(true)
    val loadingChart: StateFlow<Boolean> = _loadingChart.asStateFlow()
    private var regionCode: String = ""
    private var language: String = ""

    private val _songEntity: MutableStateFlow<SongEntity?> = MutableStateFlow(null)
    val songEntity: StateFlow<SongEntity?> = _songEntity

    private var _params: MutableStateFlow<String?> = MutableStateFlow(null)
    val params: StateFlow<String?> = _params

    val dataSyncId =
        dataStoreManager
            .dataSyncId
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    private val _mainHomeThumbnail: MutableStateFlow<String?> = MutableStateFlow(null)
    val mainHomeThumbnail: StateFlow<String?> = _mainHomeThumbnail

    // The page background image YouTube sends with Home, null when it sends none.
    private val _homeBackground: MutableStateFlow<String?> = MutableStateFlow(null)
    val homeBackground: StateFlow<String?> = _homeBackground

    init {
        if (autoInit) {
            homeJob = Job()
            brainScope.launch {
                val locDeferred = async { dataStoreManager.location.first() }
                val chartDeferred = async { dataStoreManager.chartKey.first() }
                val loggedInDeferred = async { dataStoreManager.loggedIn.first() }
                val langDeferred = async { dataStoreManager.getString(SELECTED_LANGUAGE).first() }

                val currentLoc = locDeferred.await()
                if (currentLoc.isEmpty() || currentLoc == "VN") {
                    dataStoreManager.setLocation("IN")
                }
                val currentChart = chartDeferred.await()
                val resolvedChart =
                    if (currentChart == null || currentChart == "ZZ" || currentChart == "VN") {
                        dataStoreManager.setChartKey("IN")
                        "IN"
                    } else {
                        currentChart
                    }
                _regionCodeChart.value = resolvedChart
                homeBrain.onEvent(HomeEvent.RegionChanged(resolvedChart))
                homeBrain.onEvent(HomeEvent.YouTubeLoginChanged(loggedInDeferred.await() == TRUE))
                refreshHomeBrain(forceRemote = false)
                if (ColdStartGate.stage.value != BootStage.PRE_COMPOSE &&
                    ColdStartGate.stage.value != BootStage.INTERACTIVE_READY
                ) {
                    ColdStartGate.stage.first { it == BootStage.INTERACTIVE_READY }
                }
                language = langDeferred.await()
                    ?: SUPPORTED_LANGUAGE.codes.first()
                val loginSyncJob =
                    launch {
                        dataStoreManager.loggedIn.distinctUntilChanged().drop(1).collect { status ->
                            homeBrain.onEvent(HomeEvent.YouTubeLoginChanged(status == TRUE))
                            refreshHomeBrain(forceRemote = true)
                        }
                    }
                //  refresh when region change
                val job1 =
                    launch {
                        dataStoreManager.location.distinctUntilChanged().drop(1).collect {
                            regionCode = it
                            getHomeItemList(params.value, refreshBrain = true)
                        }
                    }
                //  refresh when language change
                val job2 =
                    launch {
                        dataStoreManager.language.distinctUntilChanged().drop(1).collect {
                            language = it
                            getHomeItemList(params.value, refreshBrain = true)
                        }
                    }
                val job3 =
                    launch {
                        dataStoreManager.cookie.distinctUntilChanged().collect {
                            _accountInfo.emit(
                                Pair(
                                    dataStoreManager.getString("AccountName").first(),
                                    dataStoreManager.getString("AccountThumbUrl").first(),
                                ),
                            )
                        }
                    }
                var initialParamsEmission = true
                val job4 =
                    launch {
                        params.collectLatest { moodParam ->
                            val refreshBrain = !initialParamsEmission
                            initialParamsEmission = false
                            getHomeItemList(moodParam, refreshBrain = refreshBrain)
                        }
                    }
                val job6 =
                    launch {
                        homeItemList.collectLatest { list ->
                            _mainHomeThumbnail.value =
                                list
                                    .firstOrNull()
                                    ?.contents
                                    ?.firstOrNull()
                                    ?.thumbnails
                                    ?.lastOrNull()
                                    ?.url
                        }
                    }
                job1.join()
                job2.join()
                job3.join()
                job4.join()
                job6.join()
                loginSyncJob.join()
            }
        }
    }

    fun getHomeItemList(
        params: String? = null,
        refreshBrain: Boolean = true,
    ) {
        if (refreshBrain) {
            refreshHomeBrain(forceRemote = true)
        }
        _loading.value = true
        _homeListState.value = ListState.LOADING
        homeJob?.cancel()
        preloadJob?.cancel()
        paginationJob?.cancel()
        requestedContinuations.clear()
        chipFeedPager.reset()
        paginationInProgress.value = false
        homeJob =
            brainScope.launch {
                if (refreshBrain) {
                    homeSingleFlight?.invalidateAll()
                }
                val langDeferred = async { dataStoreManager.getString(SELECTED_LANGUAGE).first() }
                val locDeferred = async { dataStoreManager.location.first() }
                val chartDeferred = async { dataStoreManager.chartKey.first() }
                language = langDeferred.await() ?: SUPPORTED_LANGUAGE.codes.first()
                regionCode = locDeferred.await()
                val chartKeyVal = chartDeferred.await()
                val viewStr = resolveStringOrDefault(Res.string.view_count, "views")
                val songStr = resolveStringOrDefault(Res.string.song, "song")
                val quickPicksTitle = resolveStringOrDefault(Res.string.quick_picks, "Quick picks")
                val newReleaseStr = resolveStringOrDefault(Res.string.new_release, "New release")
                val musicVideoStr = resolveStringOrDefault(Res.string.music_video, "Music video")
                val homeFlow = homeSingleFlight?.homeData(params, viewStr, songStr) {
                    homeRepository.getHomeData(params, viewStr, songStr)
                } ?: homeRepository.getHomeData(params, viewStr, songStr)
                val moodFlow = homeSingleFlight?.moodAndMoments {
                    homeRepository.getMoodAndMomentsData()
                } ?: homeRepository.getMoodAndMomentsData()
                val chartFlow = homeSingleFlight?.chartData(chartKeyVal) {
                    homeRepository.getChartData(chartKeyVal)
                } ?: homeRepository.getChartData(chartKeyVal)
                val newReleaseFlow = homeSingleFlight?.newRelease(newReleaseStr, musicVideoStr) {
                    homeRepository.getNewRelease(newReleaseStr, musicVideoStr)
                } ?: homeRepository.getNewRelease(newReleaseStr, musicVideoStr)
                combine(
                    homeFlow,
                    moodFlow,
                    chartFlow,
                    newReleaseFlow,
                ) { home, exploreMood, exploreChart, newRelease ->
                    HomeDataCombine(home, exploreMood, exploreChart, newRelease)
                }.collect { result ->
                    val home = result.home
                    Logger.d("home size", "${home.data?.second?.size}")
                    val exploreMoodItem = result.mood
                    val chart = result.chart
                    val newRelease = result.newRelease
                    when (home) {
                        is Resource.Success -> {
                            var nextCont = home.data?.first
                            val items = (home.data?.second ?: listOf()).toMutableList()
                            // Publish page-0 immediately so Home paints on the first frame instead of
                            // blocking on sequential continuation fetches.
                            _continuation.value = nextCont
                            _homeItemList.value = items.pinQuickPicksToTop(quickPicksTitle)
                            _homeBackground.value = home.data?.third
                            // YouTube Music often places Quick picks on continuation page 1+ for
                            // logged-in / dynamic feeds; pull up to 3 continuation pages after
                            // page-0 publish until Quick picks is found so it is pinned.
                            var contPages = 0
                            var foundLateQuickPicks = false
                            while (items.none { it.isExactQuickPicksShelf(quickPicksTitle) } &&
                                !nextCont.isNullOrEmpty() &&
                                contPages < MAX_QUICK_PICKS_CONTINUATION_PAGES &&
                                requestedContinuations.add(nextCont)
                            ) {
                                val contRes = homeRepository
                                    .getHomeDataContinue(nextCont, viewStr, songStr)
                                    .firstOrNull()
                                if (contRes is Resource.Success) {
                                    nextCont = contRes.data?.first?.takeUnless { it.isEmpty() || it in requestedContinuations }
                                    contRes.data?.second?.let {
                                        items.addAll(it)
                                        foundLateQuickPicks = true
                                    }
                                } else {
                                    break
                                }
                                contPages++
                            }
                            if (foundLateQuickPicks) {
                                _continuation.value = nextCont
                                _homeItemList.value = items.pinQuickPicksToTop(quickPicksTitle)
                            }
                            if (!nextCont.isNullOrEmpty()) {
                                preloadJob?.cancel()
                                preloadJob = brainScope.launch {
                                    loadContinuationPage(
                                        token = nextCont,
                                        viewStr = viewStr,
                                        songStr = songStr,
                                        quickPicksTitle = quickPicksTitle,
                                        isPreload = true,
                                    )
                                }
                            }
                        }

                        else -> {
                            _continuation.value = null
                            _homeItemList.value = listOf()
                        }
                    }
                    _homeListState.value = idleOrExhaustState(isFiltered = params != null)
                    when (chart) {
                        is Resource.Success -> {
                            _chart.value = chart.data
                        }

                        else -> {
                            _chart.value = null
                        }
                    }
                    when (newRelease) {
                        is Resource.Success -> {
                            _newRelease.value = newRelease.data ?: arrayListOf()
                        }

                        else -> {
                            _newRelease.value = arrayListOf()
                        }
                    }
                    when (exploreMoodItem) {
                        is Resource.Success -> {
                            _exploreMoodItem.value = exploreMoodItem.data
                        }

                        else -> {
                            _exploreMoodItem.value = null
                        }
                    }
                    _regionCodeChart.value = chartKeyVal
                    Logger.d("HomeViewModel", "getHomeItemList: shelves=${home.data?.second?.size}, chart=${chart is Resource.Success}, newRelease=${newRelease is Resource.Success}")
                    when {
                        home is Resource.Error -> home.message
                        exploreMoodItem is Resource.Error -> exploreMoodItem.message
                        chart is Resource.Error -> chart.message
                        else -> null
                    }?.let { errorMsg ->
                        _showSnackBarErrorState.tryEmit(errorMsg)
                        makeToast(errorMsg)
                        Logger.w("Error", "getHomeItemList: ${home.message}")
                        Logger.w("Error", "getHomeItemList: ${exploreMoodItem.message}")
                        Logger.w("Error", "getHomeItemList: ${chart.message}")
                    }
                    _loading.value = false
                }
            }
    }

    /** A shelf's "Play all": YouTube's own finite queue of that shelf's songs. */
    fun playAll(item: HomeItem) {
        item.playAllEndpoint?.let { playFromEndpoint(it, item.title) }
    }

    private fun idleOrExhaustState(isFiltered: Boolean = _params.value != null): ListState =
        if (!_continuation.value.isNullOrEmpty() || chipFeedPager.hasMore(isFiltered)) {
            ListState.IDLE
        } else {
            ListState.PAGINATION_EXHAUST
        }

    fun getContinueHomeItem(continuation: String?) {
        val isFiltered = _params.value != null
        if (continuation.isNullOrEmpty() && !chipFeedPager.hasMore(isFiltered)) {
            _homeListState.value = ListState.PAGINATION_EXHAUST
            return
        }
        paginationJob = brainScope.launch {
            val viewStr = resolveStringOrDefault(Res.string.view_count, "views")
            val songStr = resolveStringOrDefault(Res.string.song, "song")
            val quickPicksTitle = resolveStringOrDefault(Res.string.quick_picks, "Quick picks")
            if (!continuation.isNullOrEmpty()) {
                loadContinuationPage(
                    token = continuation,
                    viewStr = viewStr,
                    songStr = songStr,
                    quickPicksTitle = quickPicksTitle,
                    isPreload = false,
                )
            } else {
                loadNextChipFeedPage(
                    viewStr = viewStr,
                    songStr = songStr,
                    quickPicksTitle = quickPicksTitle,
                )
            }
        }
    }

    private suspend fun loadContinuationPage(
        token: String,
        viewStr: String,
        songStr: String,
        quickPicksTitle: String,
        isPreload: Boolean,
    ) {
        if (!paginationInProgress.compareAndSet(false, true)) return
        try {
            if (!requestedContinuations.add(token)) {
                if (_continuation.value == token) {
                    _continuation.value = null
                    _homeListState.value = idleOrExhaustState()
                }
                return
            }
            log("Get more home item with continuation: $token (preload=$isPreload)")
            if (!isPreload) {
                _homeListState.value = ListState.PAGINATING
            }
            homeRepository
                .getHomeDataContinue(
                    token,
                    viewStr,
                    songStr,
                ).collect { home ->
                    when (home) {
                        is Resource.Success -> {
                            val nextToken = home.data?.first?.takeUnless { it.isEmpty() || it in requestedContinuations }
                            _continuation.value = nextToken
                            val newItems = home.data?.second ?: emptyList()
                            _homeItemList.update { it.appendDeduplicated(newItems, quickPicksTitle) }
                            _homeListState.value = idleOrExhaustState()
                        }

                        is Resource.Error -> {
                            _continuation.value = null
                            val errorMsg = home.message ?: "Unknown error"
                            Logger.w(tag, "getContinueHomeItem: $errorMsg")
                            if (!isPreload) {
                                _showSnackBarErrorState.tryEmit(errorMsg)
                                makeToast(errorMsg)
                            }
                            _homeListState.value = idleOrExhaustState()
                        }
                    }
                }
        } finally {
            paginationInProgress.value = false
        }
    }

    private suspend fun loadNextChipFeedPage(
        viewStr: String,
        songStr: String,
        quickPicksTitle: String,
    ) {
        if (!paginationInProgress.compareAndSet(false, true)) return
        try {
            _homeListState.value = ListState.PAGINATING
            var attempts = 0
            while (attempts < 2) {
                val request = chipFeedPager.nextRequest(isFiltered = _params.value != null) ?: break
                val previousSize = _homeItemList.value.size
                when (request) {
                    is ChipFeedRequest.Initial -> {
                        homeRepository.getHomeData(request.params, viewStr, songStr).collect { res ->
                            when (res) {
                                is Resource.Success -> {
                                    chipFeedPager.onPageLoaded(res.data?.first)
                                    val newItems = res.data?.second ?: emptyList()
                                    _homeItemList.update { it.appendDeduplicated(newItems, quickPicksTitle) }
                                }
                                is Resource.Error -> {
                                    chipFeedPager.onPageFailed()
                                }
                            }
                        }
                    }
                    is ChipFeedRequest.Continue -> {
                        homeRepository.getHomeDataContinue(request.token, viewStr, songStr).collect { res ->
                            when (res) {
                                is Resource.Success -> {
                                    chipFeedPager.onPageLoaded(res.data?.first)
                                    val newItems = res.data?.second ?: emptyList()
                                    _homeItemList.update { it.appendDeduplicated(newItems, quickPicksTitle) }
                                }
                                is Resource.Error -> {
                                    chipFeedPager.onPageFailed()
                                }
                            }
                        }
                    }
                }
                if (_homeItemList.value.size > previousSize) break
                attempts++
            }
            _homeListState.value = idleOrExhaustState()
        } finally {
            paginationInProgress.value = false
        }
    }

    private suspend fun resolveStringOrDefault(
        resId: org.jetbrains.compose.resources.StringResource,
        fallback: String,
    ): String =
        try {
            resolveString(resId)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            fallback
        }

    fun exploreChart(
        region: String,
        refreshBrain: Boolean = true,
    ) {
        homeBrain.onEvent(HomeEvent.RegionChanged(region))
        if (refreshBrain) {
            refreshHomeBrain(forceRemote = true)
        }
        chartJob?.cancel()
        chartJob = brainScope.launch {
            _loadingChart.value = true
            homeRepository
                .getChartData(
                    region,
                ).collect { values ->
                    _regionCodeChart.value = region
                    dataStoreManager.setChartKey(region)
                    when (values) {
                        is Resource.Success -> {
                            _chart.value = values.data
                        }

                        else -> {
                            _chart.value = null
                        }
                    }
                    _loadingChart.value = false
                }
        }
    }

    fun setParams(
        params: String?,
        moodLabel: String? = null,
    ) {
        val changed = _params.value != params
        _params.value = params
        val canonicalKey = moodLabelForParams(params)
        homeBrain.onEvent(
            HomeEvent.MoodFilterChanged(
                moodParams = params,
                moodLabel = moodLabel ?: canonicalKey,
                moodKey = canonicalKey,
            ),
        )
        // If params value changed, `params.collectLatest` triggers `getHomeItemList(..., refreshBrain = true)`.
        if (!changed) {
            refreshHomeBrain(forceRemote = true)
        }
    }

    private fun moodLabelForParams(params: String?): String? = when (params) {
        HOME_PARAMS_RELAX -> "relax"
        HOME_PARAMS_SLEEP -> "sleep"
        HOME_PARAMS_ENERGIZE -> "energize"
        HOME_PARAMS_SAD -> "sad"
        HOME_PARAMS_ROMANCE -> "romance"
        HOME_PARAMS_FEEL_GOOD -> "feel good"
        HOME_PARAMS_WORKOUT -> "workout"
        HOME_PARAMS_PARTY -> "party"
        HOME_PARAMS_COMMUTE -> "commute"
        HOME_PARAMS_FOCUS -> "focus"
        else -> null
    }

    fun refreshHomeBrain(forceRemote: Boolean = false) {
        brainRefreshJob?.cancel()
        brainRefreshJob = brainScope.launch(brainComputeDispatcher) {
            homeBrain.refresh(forceRemote = forceRemote)
        }
    }

    fun onTrackImpression(
        trackKey: TrackKey,
        artistIds: List<ArtistId>,
        shelfId: String,
        slotIndex: Int,
        visibleFraction: Float,
        dwellMs: Long = 600L,
    ) {
        homeBrain.onEvent(
            HomeEvent.TrackImpression(
                trackKey = trackKey,
                artistIds = artistIds,
                shelfId = shelfId,
                slotIndex = slotIndex,
                visibleFraction = visibleFraction,
                dwellMs = dwellMs,
            ),
        )
    }

    fun onViewportLocked(shelfId: String, lockedKeys: List<TrackKey>) {
        homeBrain.onEvent(
            HomeEvent.ViewportLocked(
                shelfId = shelfId,
                lockedTrackKeys = lockedKeys,
            ),
        )
    }

    /** K6 lock for container shelves (Speed Dial), keyed by `SpeedDialItem.slotKey`. */
    fun onViewportLockedSlots(shelfId: String, lockedSlotKeys: List<String>) {
        homeBrain.onEvent(
            HomeEvent.ViewportLockedSlots(
                shelfId = shelfId,
                lockedSlotKeys = lockedSlotKeys,
            ),
        )
    }

    fun onShelfSkipped(shelfId: String) {
        homeBrain.onEvent(HomeEvent.ShelfSkipped(shelfId = shelfId))
    }

    fun onApplyStagedRefresh() {
        viewModelScope.launch {
            homeBrain.applyStagedRefresh()
        }
    }

    private val playbackBrainObserver: PlaybackBrainObserver? by lazy {
        runCatching { getKoin().getOrNull<PlaybackBrainObserver>() }.getOrNull()
    }

    fun playBrainTracks(
        items: List<RankedTrackItem>,
        startIndex: Int = 0,
        playlistName: String = "Quick picks",
        startRadioFromSingle: Boolean = false,
    ) {
        if (items.isEmpty()) return
        playbackBrainObserver?.rememberTrackContexts(items)
        val (queueData, clamped) = buildBrainQueueData(
            items = items,
            startIndex = startIndex,
            playlistName = playlistName,
            startRadioFromSingle = startRadioFromSingle,
        )
        setQueueData(queueData)
        val chosen = queueData.firstPlayedTrack ?: return
        playbackBrainObserver?.rememberTrackInitiation(chosen.videoId, InitiationSource.USER_TAP_SHELF)
        if (startRadioFromSingle) {
            loadMediaItem(chosen, type = Config.SONG_CLICK)
        } else {
            loadMediaItem(chosen, type = Config.PLAYLIST_CLICK, index = clamped)
        }
    }

    internal fun buildBrainQueueData(
        items: List<RankedTrackItem>,
        startIndex: Int = 0,
        playlistName: String = "Quick picks",
        startRadioFromSingle: Boolean = false,
    ): Pair<QueueData.Data, Int> {
        val clamped = startIndex.coerceIn(0, items.lastIndex)
        val tracks = items.map { it.toDomainTrack() }.toCollection(arrayListOf<Track>())
        val chosen = tracks[clamped]
        val queueData = if (startRadioFromSingle) {
            QueueData.Data(
                listTracks = arrayListOf(chosen),
                firstPlayedTrack = chosen,
                playlistId = "RDAMVM${chosen.videoId}",
                playlistName = "\"${chosen.title}\" Radio",
                playlistType = PlaylistType.RADIO,
                continuation = null,
            )
        } else {
            QueueData.Data(
                listTracks = tracks,
                firstPlayedTrack = chosen,
                playlistId = null,
                playlistName = playlistName,
                playlistType = PlaylistType.PLAYLIST,
                continuation = null,
            )
        }
        return queueData to clamped
    }

    private var activeFlushJob: Job? = null

    fun flushBrainExposures(): Job? {
        val store = exposureStore ?: return null
        val existing = activeFlushJob
        if (existing != null && existing.isActive) return existing
        val job = (flushScope ?: brainScope).launch(brainComputeDispatcher) {
            withContext(kotlinx.coroutines.NonCancellable) {
                runCatching { store.flush() }
                    .onFailure { if (it is CancellationException) throw it }
            }
        }
        activeFlushJob = job
        return job
    }

    override fun onCleared() {
        flushBrainExposures()
        homeJob?.cancel()
        preloadJob?.cancel()
        paginationJob?.cancel()
        chartJob?.cancel()
        brainRefreshJob?.cancel()
        super.onCleared()
    }

    companion object {
        private const val MAX_QUICK_PICKS_CONTINUATION_PAGES = 3

        // Home params
        const val HOME_PARAMS_RELAX = "ggM8SgQIBxADSgQIBRABSgQICRABSgQIChABSgQIDRABSgQICBABSgQIBBABSgQIDhABSgQIAxABSgQIBhAB"
        const val HOME_PARAMS_SLEEP = "ggM8SgQIBxABSgQIBRADSgQICRABSgQIChABSgQIDRABSgQICBABSgQIBBABSgQIDhABSgQIAxABSgQIBhAB"
        const val HOME_PARAMS_ENERGIZE = "ggM8SgQIBxABSgQIBRABSgQICRADSgQIChABSgQIDRABSgQICBABSgQIBBABSgQIDhABSgQIAxABSgQIBhAB"
        const val HOME_PARAMS_SAD = "ggM8SgQIBxABSgQIBRABSgQICRABSgQIChADSgQIDRABSgQICBABSgQIBBABSgQIDhABSgQIAxABSgQIBhAB"
        const val HOME_PARAMS_ROMANCE = "ggM8SgQIBxABSgQIBRABSgQICRABSgQIChABSgQIDRADSgQICBABSgQIBBABSgQIDhABSgQIAxABSgQIBhAB"
        const val HOME_PARAMS_FEEL_GOOD = "ggM8SgQIBxABSgQIBRABSgQICRABSgQIChABSgQIDRABSgQICBADSgQIBBABSgQIDhABSgQIAxABSgQIBhAB"
        const val HOME_PARAMS_WORKOUT = "ggM8SgQIBxABSgQIBRABSgQICRABSgQIChABSgQIDRABSgQICBABSgQIBBADSgQIDhABSgQIAxABSgQIBhAB"
        const val HOME_PARAMS_PARTY = "ggM8SgQIBxABSgQIBRABSgQICRABSgQIChABSgQIDRABSgQICBABSgQIBBABSgQIDhADSgQIAxABSgQIBhAB"
        const val HOME_PARAMS_COMMUTE = "ggM8SgQIBxABSgQIBRABSgQICRABSgQIChABSgQIDRABSgQICBABSgQIBBABSgQIDhABSgQIAxADSgQIBhAB"
        const val HOME_PARAMS_FOCUS = "ggM8SgQIBxABSgQIBRABSgQICRABSgQIChABSgQIDRABSgQICBABSgQIBBABSgQIDhABSgQIAxABSgQIBhAD"
    }
}