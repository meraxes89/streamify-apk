package com.streamify.brain.engine

import com.streamify.brain.affect.AffectDiagnosticsSnapshot
import com.streamify.brain.affect.AffectEngine
import com.streamify.brain.api.AnchorArtist
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.AudioRouteClass
import com.streamify.brain.api.BrainDiagnosticsSnapshot
import com.streamify.brain.api.ContextReadContract
import com.streamify.brain.api.DayType
import com.streamify.brain.api.FeedPhase
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.HomeBrain
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.HomeFeedSnapshot
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.OutputRoute
import com.streamify.brain.api.PlaylistId
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SignalEnvelope
import com.streamify.brain.api.SubjectRef
import com.streamify.brain.api.TasteCore
import com.streamify.brain.api.TrackKey
import com.streamify.brain.candidate.CandidateHarvester
import com.streamify.brain.candidate.DefaultIdentityResolver
import com.streamify.brain.candidate.DiscoveryRingBuffer
import com.streamify.brain.candidate.HarvestedPool
import com.streamify.brain.candidate.ResolveAndVetoKernel
import com.streamify.brain.candidate.ThumbnailColorimetry
import com.streamify.brain.candidate.VibePropagationKernel
import com.streamify.brain.composer.ShelfComposer
import com.streamify.brain.composer.ViewportLockMerger
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.fatigue.FatigueEngine
import com.streamify.brain.ope.CanonicalHash
import com.streamify.brain.ope.OffPolicyEvaluator
import com.streamify.brain.affect.AffectAdminSnapshot
import com.streamify.brain.affect.MemoryMuteEntry
import com.streamify.brain.affect.MemoryMuteScope
import com.streamify.brain.affect.Pillar3AffectHooks
import com.streamify.brain.api.Pillar2DecisionContext
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.TrustRepairDirective
import com.streamify.brain.pillar1.Pillar1DiagnosticsDump
import com.streamify.brain.pillar1.Pillar1PersistedState
import com.streamify.brain.pillar1.Pillar1Pipeline
import com.streamify.brain.pillar2.Pillar2DiagnosticSnapshot
import com.streamify.brain.pillar2.Pillar2PersistedState
import com.streamify.brain.pillar2.Pillar2Pipeline
import com.streamify.brain.pillar2.PredictiveComplexityEstimator
import com.streamify.brain.pillar2.genreStrings
import com.streamify.brain.pillar4.FeedDensityPolicy
import com.streamify.brain.pillar4.SessionSteeringController
import com.streamify.brain.pillar4.TrustRepairEngine
import com.streamify.brain.policy.AttributionLedger
import com.streamify.brain.policy.AttributionToken
import com.streamify.brain.policy.BanditPolicyExplorer
import com.streamify.brain.policy.DefaultPolicyResolver
import com.streamify.brain.policy.PropensityRecord
import com.streamify.brain.policy.RankSource
import com.streamify.brain.policy.RewardOutcomeKind
import com.streamify.brain.policy.SessionModeDistribution
import com.streamify.brain.prior.PublicPriorAsset
import com.streamify.brain.prior.SpraReader
import com.streamify.brain.ranking.ArtistIdentityIndex
import com.streamify.brain.ranking.ScoringContext
import com.streamify.brain.ranking.ScoringKernel
import com.streamify.brain.spi.AffectStorePort
import com.streamify.brain.spi.BrainClock
import com.streamify.brain.spi.CandidateCachePort
import com.streamify.brain.spi.CatalogPort
import com.streamify.brain.spi.ExposureKind
import com.streamify.brain.spi.ExposureRecord
import com.streamify.brain.spi.ExposureStorePort
import com.streamify.brain.spi.IdentityResolver
import com.streamify.brain.spi.LibraryPort
import com.streamify.brain.spi.PriorAssetPort
import com.streamify.brain.spi.PropensityLedgerPort
import com.streamify.brain.spi.PropensityLedgerQuery
import com.streamify.brain.spi.SignalLogPort
import com.streamify.brain.spi.TasteStorePort
import com.streamify.brain.taste.DefaultTasteCore
import com.streamify.brain.taste.SessionContext
import com.streamify.brain.taste.SessionContextAnalyzer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlin.concurrent.Volatile
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.max

class DefaultHomeBrain(
    private val signalLog: SignalLogPort,
    private val library: LibraryPort,
    private val catalog: CatalogPort,
    private val exposureStore: ExposureStorePort,
    private val candidateCache: CandidateCachePort,
    private val tasteStore: TasteStorePort,
    private val clock: BrainClock,
    private val identityResolver: IdentityResolver = DefaultIdentityResolver(),
    initialConfig: HomeBrainConfig = HomeBrainConfig(),
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val seedSalt: Long = 0L,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val configLoader: (suspend () -> HomeBrainConfig)? = null,
    private val configSaver: (suspend (HomeBrainConfig) -> Unit)? = null,
    private val affectStore: AffectStorePort? = null,
    private val propensityLedger: PropensityLedgerPort? = null,
    private val priorAssetPort: PriorAssetPort? = null,
) : HomeBrain {

    private val initialValidatedConfig = initialConfig.validated()
    private val configState = MutableStateFlow(initialValidatedConfig)
    private val config: HomeBrainConfig get() = configState.value
    private val configSaveMutex = Mutex()
    @Volatile
    private var configLoaded: Boolean = configLoader == null
    @Volatile
    private var closed = false
    private val brainJob = SupervisorJob(scope.coroutineContext[Job])
    private val brainScope = CoroutineScope(scope.coroutineContext + brainJob)

    private val defaultTasteCore = DefaultTasteCore(
        signalLog = signalLog,
        tasteStore = tasteStore,
        clock = clock,
        configProvider = { config },
    )
    override val tasteCore: TasteCore get() = defaultTasteCore

    private val harvester = CandidateHarvester(
        library = library,
        catalog = catalog,
        candidateCache = candidateCache,
        clock = clock,
    )
    private val resolveAndVeto = ResolveAndVetoKernel(identityResolver)
    private val fatigueEngine = FatigueEngine()
    private val scoringKernel = ScoringKernel(fatigueEngine)
    private val affectEngine = AffectEngine(
        configProvider = { config },
        nowProvider = { clock.nowEpochMs() },
        store = affectStore,
    )
    private val affectFeatureCacheState = MutableStateFlow<Map<TrackKey, AudioFeatures>>(emptyMap())
    private val thumbnailColorimetryCacheState = MutableStateFlow<Map<TrackKey, ThumbnailColorimetry>>(emptyMap())
    @Volatile
    private var loadedPriorAsset: PublicPriorAsset? = null
    @Volatile
    private var priorLoadAttempted: Boolean = false
    @Volatile
    private var priorLoadDurationMs: Long = 0L

    fun currentPriorVersion(): Long = loadedPriorAsset?.priorVersion ?: 0L

    fun currentPriorRamBytes(): Long = loadedPriorAsset?.estimatedRamBytes() ?: 0L

    fun currentPriorLoadMs(): Long = priorLoadDurationMs
    private val shelfComposer = ShelfComposer()
    private val viewportMerger = ViewportLockMerger()
    private val attributionLedger = AttributionLedger()
    @Volatile
    private var lastComposedModes: SessionModeDistribution? = null

    private data class SequencedHomeEvent(
        val seq: Long,
        val event: HomeEvent,
    )

    private val refreshMutex = Mutex()
    private val eventMutex = Mutex()
    private val priorLoadMutex = Mutex()
    private val walChannel = Channel<SequencedHomeEvent>(capacity = WAL_CHANNEL_CAPACITY)
    private val walOverflowChannel = Channel<SequencedHomeEvent>(capacity = Channel.UNLIMITED)
    private val walSeq = MutableStateFlow(0L)
    private val activeDrainJob = MutableStateFlow<Job?>(null)
    private val _droppedSignalCount = MutableStateFlow(0L)
    val droppedSignalCount: StateFlow<Long> = _droppedSignalCount.asStateFlow()
    private val pillar1Pipeline = Pillar1Pipeline()
    private var pillar1State = Pillar1PersistedState()
    private val pillar2Pipeline = Pillar2Pipeline()
    private var pillar2State = Pillar2PersistedState()
    private val sessionSteering = SessionSteeringController()
    private val trustRepair = TrustRepairEngine(sessionSteering)
    internal val discoveryRingBuffer = DiscoveryRingBuffer()
    @Volatile
    private var lastPositiveHarvestMs: Long = 0L
    @Volatile
    private var lastFinishedArtistPair: Pair<TrackKey, ArtistId>? = null
    @Volatile
    private var coOccurrenceHarvestedInSession: Boolean = false
    private val _trustRepairDirective = MutableStateFlow<TrustRepairDirective?>(null)
    val trustRepairDirective: StateFlow<TrustRepairDirective?> = _trustRepairDirective.asStateFlow()
    private var browsingStalled = false
    private var lastRankedForRepair: List<RankedTrackItem> = emptyList()

    private fun nextWalSeq(): Long = walSeq.updateAndGet { it + 1L }

    private fun triggerWalDrain(): Job? {
        if (closed) return null
        val existing = activeDrainJob.value
        if (existing != null && existing.isActive) return existing
        val candidate = brainScope.launch(start = CoroutineStart.LAZY) {
            try {
                eventMutex.withLock {
                    drainAllQueuedEventsLocked()
                }
            } finally {
                activeDrainJob.compareAndSet(currentCoroutineContext()[Job], null)
                if (!closed && (!walChannel.isEmpty || !walOverflowChannel.isEmpty)) {
                    triggerWalDrain()
                }
            }
        }
        if (activeDrainJob.compareAndSet(existing, candidate)) {
            candidate.start()
            return candidate
        }
        candidate.cancel()
        return activeDrainJob.value
    }

    private suspend fun drainAllQueuedEventsLocked() {
        var headMain: SequencedHomeEvent? = walChannel.tryReceive().getOrNull()
        var headOverflow: SequencedHomeEvent? = walOverflowChannel.tryReceive().getOrNull()
        while (!closed) {
            val next = when {
                headMain != null && headOverflow != null -> {
                    if (headMain.seq <= headOverflow.seq) {
                        val picked = headMain
                        headMain = walChannel.tryReceive().getOrNull()
                        picked
                    } else {
                        val picked = headOverflow
                        headOverflow = walOverflowChannel.tryReceive().getOrNull()
                        picked
                    }
                }
                headMain != null -> {
                    val picked = headMain
                    headMain = walChannel.tryReceive().getOrNull()
                    picked
                }
                headOverflow != null -> {
                    val picked = headOverflow
                    headOverflow = walOverflowChannel.tryReceive().getOrNull()
                    picked
                }
                else -> break
            }
            runCatching { handleEventAsync(next.event) }
                .onFailure { if (it is CancellationException) throw it }
            if (headMain == null) headMain = walChannel.tryReceive().getOrNull()
            if (headOverflow == null) headOverflow = walOverflowChannel.tryReceive().getOrNull()
        }
    }

    private fun enqueueOverflow(entry: SequencedHomeEvent) {
        // Lock-free UNLIMITED channel fallback; never spins or suspends Main (safe on WasmJS/iOS/Android)
        if (!walOverflowChannel.trySend(entry).isSuccess && !closed) {
            _droppedSignalCount.update { it + 1L }
        }
    }

    private val sessionImpressions = HashSet<String>()
    private val seenDecisionIds = LinkedHashSet<String>()

    private val sessionId = "hb_${clock.nowEpochMs()}"
    private val revisionCounter = MutableStateFlow(0L)
    private var calibrationCounter = 0
    private var manualRefreshCounter = 0L
    private val signalSeq = MutableStateFlow(0L)
    private val inFlightVetoedTracks = MutableStateFlow<Set<TrackKey>>(emptySet())
    private val inFlightVetoedArtists = MutableStateFlow<Map<ArtistId, String?>>(emptyMap())

    @Volatile
    private var activeMoodParams: String? = null
    @Volatile
    private var activeMoodLabel: String? = null
    @Volatile
    private var activeMoodKey: String? = null
    @Volatile
    private var activeRegionOverride: String? = null
    @Volatile
    private var loggedInOverride: Boolean? = null
    @Volatile
    private var activeOutputRoute: OutputRoute? = null
    @Volatile
    private var lastHarvestedPool: HarvestedPool? = null
    @Volatile
    private var lastSessionContext: SessionContext? = null
    @Volatile
    private var lastRegionCode: String = "US"
    @Volatile
    private var lastLoggedIn: Boolean = false
    @Volatile
    private var isOfflineOverride: Boolean = false

    private val _feed = MutableStateFlow(HomeFeedSnapshot.Empty.copy(sessionId = sessionId))
    override val feed: StateFlow<HomeFeedSnapshot> = _feed.asStateFlow()

    override fun currentConfig(): HomeBrainConfig = config

    override fun onEvent(event: HomeEvent) {
        if (closed) return
        when (event) {
            is HomeEvent.ViewportLocked -> {
                viewportMerger.setLockedSlots(event.shelfId, event.lockedTrackKeys)
                return
            }
            is HomeEvent.ViewportLockedSlots -> {
                viewportMerger.setLockedSlotKeys(event.shelfId, event.lockedSlotKeys)
                return
            }
            is HomeEvent.TrackVetoed -> {
                inFlightVetoedTracks.update { it + event.trackKey }
                _feed.update { cur ->
                    val stripped = viewportMerger.stripVetoedTrack(cur, event.trackKey)
                    if (stripped.shelves != cur.shelves) stripped.copy(revision = nextRevision()) else stripped
                }
            }
            is HomeEvent.ArtistVetoed -> {
                inFlightVetoedArtists.update { it + (event.artistId to event.artistName) }
                _feed.update { cur ->
                    val stripped = viewportMerger.stripVetoedArtist(
                        current = cur,
                        artistId = event.artistId,
                        artistName = event.artistName,
                        identityResolver = identityResolver,
                    )
                    if (stripped.shelves != cur.shelves) stripped.copy(revision = nextRevision()) else stripped
                }
            }
            is HomeEvent.UnvetoTrack -> {
                inFlightVetoedTracks.update { it - event.trackKey }
            }
            is HomeEvent.UnvetoArtist -> {
                inFlightVetoedArtists.update { it - event.artistId }
            }
            is HomeEvent.MoodFilterChanged -> {
                activeMoodParams = event.moodParams
                activeMoodLabel = event.moodLabel
                activeMoodKey = event.moodKey
            }
            is HomeEvent.RegionChanged -> {
                activeRegionOverride = event.regionCode
            }
            is HomeEvent.YouTubeLoginChanged -> {
                loggedInOverride = event.isLoggedIn
            }
            is HomeEvent.OutputRouteChanged -> {
                activeOutputRoute = event.outputRoute
            }
            is HomeEvent.ConnectivityChanged -> {
                isOfflineOverride = event.isOffline
            }
            is HomeEvent.TrackImpression,
            is HomeEvent.PlayFinished,
            is HomeEvent.TrackSkipped,
            is HomeEvent.QueuePromoted,
            is HomeEvent.QueueEvicted,
            is HomeEvent.ShelfSkipped,
            is HomeEvent.TrackLiked,
            is HomeEvent.PlaylistAdded,
            is HomeEvent.PlaylistRemoved,
            is HomeEvent.SearchResultSelected,
            is HomeEvent.GenreVetoed,
            is HomeEvent.SleepTimerStateChanged,
            is HomeEvent.AcousticSpaceChanged,
            is HomeEvent.SessionBoundaryHint,
            is HomeEvent.DeviceEnvironmentUpdated,
            is HomeEvent.SessionSteeringChanged,
            is HomeEvent.RoomDjToggled,
            is HomeEvent.ResetSessionSteering,
            is HomeEvent.HomeBrowsingStalled,
            is HomeEvent.TrackDeferredForNow,
            -> Unit
        }

        if (closed) return
        val entry = SequencedHomeEvent(seq = nextWalSeq(), event = event)
        val sendResult = walChannel.trySend(entry)
        if (!sendResult.isSuccess && !closed) {
            enqueueOverflow(entry)
        }
        triggerWalDrain()
    }

    override suspend fun refresh(forceRemote: Boolean) = withContext(computeDispatcher) {
        ensureActive()
        if (closed) return@withContext
        drainPendingEvents()
        refreshMutex.withLock {
            ensureActive()
            if (closed) return@withLock
            if (forceRemote) {
                manualRefreshCounter++
            }
            val localSpeedDialSeed = manualRefreshCounter * 2L
            val hydratedSpeedDialSeed = manualRefreshCounter * 2L + 1L
            if (!configLoaded) {
                val loader = configLoader
                if (loader != null) {
                    val loaded = runCatching { loader.invoke() }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
                    if (loaded != null && loaded.schemaVersion == HomeBrainConfig.CURRENT_SCHEMA_VERSION) {
                        configState.compareAndSet(initialValidatedConfig, loaded.validated())
                    }
                }
                configLoaded = true
            }
            affectEngine.flush()
            ensurePriorLoaded()
            val ctx = currentCoroutineContext()
            val now = clock.nowEpochMs()
            val hour = clock.localHourOfDay()
            val region = activeRegionOverride ?: clock.regionCode()
            val isLoggedIn = loggedInOverride ?: runCatching { catalog.isYouTubeLoggedIn() }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(false)

            runCatching { defaultTasteCore.syncFromLog() }
                .onFailure { if (it is CancellationException) throw it }
            runCatching { affectEngine.ensureLoaded() }
                .onFailure { if (it is CancellationException) throw it }
            var taste = defaultTasteCore.snapshot.value
            inFlightVetoedTracks.update { it - taste.vetoedTracks }
            inFlightVetoedArtists.update { it - taste.vetoedArtists }

            val lookbackDays = max(
                config.fatigue.explicitDismissDays.toLong(),
                4L,
            )
            val cutoffMs = now - lookbackDays * MS_PER_DAY
            val recentExposures = runCatching {
                exposureStore.readRecent(cutoffMs)
            }.onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())

            // Prune stale exposures opportunistically
            runCatching {
                exposureStore.pruneBefore(now - (lookbackDays + 1L) * MS_PER_DAY)
            }.onFailure { if (it is CancellationException) throw it }

            // Phase 0: LOCAL_READY (fast local library + warm remote CandidateCache)
            val localPool = harvester.harvestLocal(
                taste = taste,
                config = config,
                includeCachedRemote = !forceRemote,
                ringBuffer = discoveryRingBuffer,
            )
            if (localPool.audioFeatures.isNotEmpty()) {
                defaultTasteCore.enrichAcousticsAndGraph(localPool.audioFeatures, emptyMap())
                taste = defaultTasteCore.snapshot.value
            }
            val tailSignals = readRecentSignalsTail()
            val shelfAffinityScores = computeShelfAffinityScores(recentExposures, now)
            val familiarTracks = taste.trackScores.filterValues { it > 0.5 }.keys
            val sessionContext = SessionContextAnalyzer.analyze(
                tailSignals = tailSignals,
                trackFeatures = localPool.audioFeatures,
                nowEpochMs = now,
                config = config,
                familiarTracks = familiarTracks,
            )
            val dayOfWeek = clock.localDayOfWeek()
            lastHarvestedPool = localPool
            lastSessionContext = sessionContext
            lastRegionCode = region
            lastLoggedIn = isLoggedIn

            ensureActive()
            val localSnapshot = buildSnapshot(
                phase = FeedPhase.LOCAL_READY,
                pool = localPool,
                taste = taste,
                exposures = recentExposures,
                now = now,
                hour = hour,
                region = region,
                isLoggedIn = isLoggedIn,
                dayOfWeek = dayOfWeek,
                sessionContext = sessionContext,
                shelfAffinityScores = shelfAffinityScores,
                speedDialRotationSeed = localSpeedDialSeed,
                coroutineContext = ctx,
            )
            ensureActive()
            if (closed) return@withLock
            publishMergedSnapshot(localSnapshot, bypassLock = forceRemote)

            // Phase 1: HYDRATED (parallel remote providers + cache persistence)
            val remotePool = harvester.harvestRemote(
                localPool = localPool,
                taste = taste,
                moodParams = activeMoodParams,
                regionCode = region,
                isYouTubeLoggedIn = isLoggedIn,
                config = config,
                sessionContext = sessionContext,
                ringBuffer = discoveryRingBuffer,
                localHourOfDay = hour,
            )
            if (closed) return@withLock
            val newRemoteFeatures = remotePool.audioFeatures - localPool.audioFeatures.keys
            if (newRemoteFeatures.isNotEmpty() || remotePool.discoveredRelatedEdges.isNotEmpty()) {
                defaultTasteCore.enrichAcousticsAndGraph(
                    features = newRemoteFeatures,
                    relatedByArtist = remotePool.discoveredRelatedEdges,
                )
                taste = defaultTasteCore.snapshot.value
            }

            val phase1Exposures = runCatching {
                exposureStore.readRecent(cutoffMs)
            }.onFailure { if (it is CancellationException) throw it }
                .getOrDefault(recentExposures)

            val hydratedSessionContext = SessionContextAnalyzer.analyze(
                tailSignals = tailSignals,
                trackFeatures = remotePool.audioFeatures,
                nowEpochMs = clock.nowEpochMs(),
                config = config,
                familiarTracks = taste.trackScores.filterValues { it > 0.5 }.keys,
                previousModes = lastComposedModes,
            )
            lastHarvestedPool = remotePool
            lastSessionContext = hydratedSessionContext

            ensureActive()
            val hydratedSnapshot = buildSnapshot(
                phase = FeedPhase.HYDRATED,
                pool = remotePool,
                taste = taste,
                exposures = phase1Exposures,
                now = clock.nowEpochMs(),
                hour = clock.localHourOfDay(),
                region = region,
                isLoggedIn = isLoggedIn,
                dayOfWeek = clock.localDayOfWeek(),
                sessionContext = hydratedSessionContext,
                shelfAffinityScores = computeShelfAffinityScores(phase1Exposures, clock.nowEpochMs()),
                speedDialRotationSeed = hydratedSpeedDialSeed,
                coroutineContext = ctx,
            )
            ensureActive()
            if (closed) return@withLock
            publishMergedSnapshot(hydratedSnapshot, bypassLock = forceRemote)
        }
    }

    override suspend fun applyStagedRefresh() {
        currentCoroutineContext().ensureActive()
        if (closed) return
        refreshMutex.withLock {
            currentCoroutineContext().ensureActive()
            if (closed) return
            val staged = viewportMerger.consumeStagedRefresh() ?: return
            _feed.update { applyPendingVetoes(staged) }
        }
    }

    override suspend fun saveCalibration(
        artists: List<AnchorArtist>,
        genres: List<GenreId>,
    ) {
        currentCoroutineContext().ensureActive()
        if (closed) return
        drainPendingEvents()
        refreshMutex.withLock {
            currentCoroutineContext().ensureActive()
            if (closed) return
            val now = clock.nowEpochMs()
            val hour = clock.localHourOfDay()
            calibrationCounter++
            ingestSignal(
                Signal.Anchor(
                    id = nextSignalId("anchor", now),
                    atEpochMs = now,
                    localHourOfDay = hour,
                    artists = artists,
                    genres = genres,
                    calibrationRevision = calibrationCounter,
                ),
            )
            viewportMerger.clearAllLocks()
            _feed.update { cur ->
                cur.copy(
                    needsCalibration = false,
                    hasStagedRefresh = false,
                    revision = nextRevision(),
                )
            }
        }
    }

    override fun affectDiagnostics(): AffectDiagnosticsSnapshot? =
        affectEngine.diagnostics(clock.nowEpochMs())

    override suspend fun brainDiagnostics(): BrainDiagnosticsSnapshot {
        val now = clock.nowEpochMs()
        val thirtyDaysAgo = now - 30L * MS_PER_DAY
        val records = runCatching {
            propensityLedger?.window(PropensityLedgerQuery(sinceEpochMs = thirtyDaysAgo))
        }.onFailure { if (it is CancellationException) throw it }
            .getOrNull()
            .orEmpty()
        val examinedCount = records.count { it.examined }
        val examinedRate = if (records.isNotEmpty()) examinedCount.toDouble() / records.size else 0.0
        val ope = OffPolicyEvaluator.evaluate(
            records = records,
            targetProbProvider = { BanditPolicyExplorer.targetArmProbability(it.token.policyArmId) },
            targetDirectReward = { it.token.predictedReward },
        )
        val activeArm = if (config.adaptation.forceStaticPolicyV1 || !ope.passedGuardrail) {
            "static-v1"
        } else {
            records.lastOrNull()?.token?.policyArmId ?: "static-v1"
        }
        return BrainDiagnosticsSnapshot(
            priorVersion = currentPriorVersion(),
            priorLoadMs = currentPriorLoadMs(),
            priorRamBytes = currentPriorRamBytes(),
            droppedSignalCount = droppedSignalCount.value,
            examinedImpressionRate = examinedRate,
            activePolicyArm = activeArm,
            rollingEss30d = ope.effectiveSampleSize,
            drEstimateVsBaseline = ope.drEstimate - ope.baselineEstimate,
            forceStaticPolicyV1 = config.adaptation.forceStaticPolicyV1,
        )
    }

    override fun updateConfig(transform: (HomeBrainConfig) -> HomeBrainConfig) {
        configState.updateAndGet { current -> transform(current).validated() }
        affectEngine.trim()
        configLoaded = true
        val saver = configSaver ?: return
        if (!closed) {
            brainScope.launch(computeDispatcher) {
                configSaveMutex.withLock {
                    val latest = configState.value
                    runCatching { saver.invoke(latest) }
                        .onFailure { if (it is CancellationException) throw it }
                }
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        walChannel.close()
        walOverflowChannel.close()
        activeDrainJob.value?.cancel()
        var abandoned = 0L
        while (walChannel.tryReceive().isSuccess) abandoned++
        while (walOverflowChannel.tryReceive().isSuccess) abandoned++
        if (abandoned > 0L) {
            _droppedSignalCount.update { it + abandoned }
        }
        brainJob.cancel()
    }

    private suspend fun handleEventAsync(event: HomeEvent) {
        val now = clock.nowEpochMs()
        val hour = clock.localHourOfDay()
        val dayOfWeek = clock.localDayOfWeek()
        val currentRoute = activeOutputRoute ?: clock.outputRoute()

        when (event) {
            is HomeEvent.TrackImpression -> {
                if (event.visibleFraction < 0.5f) return
                val isExamined = event.visibleFraction >= EXAMINED_MIN_VISIBLE_FRACTION &&
                    event.dwellMs >= EXAMINED_MIN_DWELL_MS
                val resolvedToken = findTrackAttribution(event.shelfId, event.trackKey)
                    ?: AttributionToken(
                        shelfId = event.shelfId,
                        rankPosition = event.slotIndex,
                        poolBucket = com.streamify.brain.api.SlotPool.FAMILIAR,
                        primaryRankSource = RankSource.UNKNOWN,
                        policyHash = "static-v1",
                        decisionId = "imp_${event.shelfId}_${event.trackKey.value}_${now}_${nextWalSeq()}",
                        canonicalItemId = event.trackKey.value,
                        emittedEpochMs = now,
                    )
                attributionLedger.recordImpression(event.trackKey, resolvedToken, now)
                if (isExamined) {
                    if (event.shelfId == config.quickPicksShelf.id) {
                        discoveryRingBuffer.recordImpression(event.trackKey, now)
                    }
                    recordPropensityIdempotent(
                        PropensityRecord(
                            token = resolvedToken,
                            examined = true,
                            dwellMs = event.dwellMs,
                            observedReward = null,
                            rewardKind = RewardOutcomeKind.NONE,
                            recordedEpochMs = now,
                        ),
                    )
                }
                val dedupKey = "${_feed.value.revision}|${event.shelfId}|${event.trackKey.value}"
                if (!sessionImpressions.add(dedupKey)) return
                if (!isExamined && event.dwellMs > 0L) return
                exposureStore.append(
                    ExposureRecord(
                        trackKey = event.trackKey,
                        artistIds = event.artistIds,
                        shelfId = event.shelfId,
                        slotIndex = event.slotIndex,
                        atEpochMs = now,
                        kind = ExposureKind.IMPRESSED,
                        visibleFraction = event.visibleFraction,
                        dwellMs = event.dwellMs,
                    ),
                )
                if (event.dwellMs >= config.weights.impressionDwellMinMs) {
                    ingestSignal(
                        Signal.Impressed(
                            id = nextSignalId("imp", now),
                            atEpochMs = now,
                            localHourOfDay = hour,
                            trackKey = event.trackKey,
                            artistIds = event.artistIds,
                            shelfId = event.shelfId,
                            slotIndex = event.slotIndex,
                            visibleFraction = event.visibleFraction,
                            dwellMs = event.dwellMs,
                            attribution = resolvedToken,
                        ),
                    )
                }
            }

            is HomeEvent.PlayFinished -> {
                val playToken = attributionLedger.resolve(event.trackKey, event.shelfId, now)
                if (playToken != null) {
                    val ratio = if (event.durationMs > 0L) {
                        (event.playedMs.toDouble() / event.durationMs.toDouble()).coerceIn(0.0, 1.0)
                    } else {
                        1.0
                    }
                    val rewardKind = if (event.seekBackCount > 0 || event.engagedLyrics) {
                        RewardOutcomeKind.SAVE_REPLAY
                    } else {
                        RewardOutcomeKind.COMPLETE
                    }
                    recordPropensityIdempotent(
                        PropensityRecord(
                            token = playToken.copy(decisionId = "play:${playToken.decisionId}"),
                            examined = true,
                            dwellMs = event.playedMs,
                            observedReward = ratio,
                            rewardKind = rewardKind,
                            recordedEpochMs = now,
                        ),
                    )
                }
                exposureStore.append(
                    ExposureRecord(
                        trackKey = event.trackKey,
                        artistIds = event.artistIds,
                        shelfId = event.shelfId ?: "playback",
                        slotIndex = event.slotIndex ?: 0,
                        atEpochMs = now,
                        kind = ExposureKind.PLAYED,
                    ),
                )
                ingestSignal(
                    Signal.Played(
                        id = nextSignalId("play", now),
                        atEpochMs = now,
                        localHourOfDay = hour,
                        trackKey = event.trackKey,
                        artistIds = event.artistIds,
                        genres = event.genres,
                        albumId = event.albumId,
                        playedMs = event.playedMs,
                        durationMs = event.durationMs,
                        sourceOrigin = event.sourceOrigin,
                        shelfId = event.shelfId,
                        slotIndex = event.slotIndex,
                        initiationSource = event.initiationSource,
                        outputRoute = event.outputRoute.takeIf { it != OutputRoute.UNKNOWN } ?: currentRoute,
                        dayOfWeek = dayOfWeek,
                        seekBackCount = event.seekBackCount,
                        exitReason = event.exitReason,
                        engagedLyrics = event.engagedLyrics,
                        isExplicitReplay = event.isExplicitReplay,
                        savedOrQueued = event.savedOrQueued,
                        lyricsEngagedSec = event.lyricsEngagedSec,
                        seekBackTargetFraction = event.seekBackTargetFraction,
                        stableRouteVolumeDeltaDb = event.stableRouteVolumeDeltaDb,
                        audioRouteClass = event.audioRouteClass,
                        isPrivateSession = event.isPrivateSession,
                        attribution = playToken,
                        playbackContext = event.playbackContext,
                        lyricsInteraction = event.lyricsInteraction,
                        surfaceFacts = event.surfaceFacts,
                        wasAutoResumedOnRouteConnect = event.wasAutoResumedOnRouteConnect,
                        consecutiveSameTrackLoopIndex = event.consecutiveSameTrackLoopIndex,
                        origin = event.origin,
                    ),
                )
                if (!event.isPrivateSession && event.origin.kind != com.streamify.brain.api.PlaybackOriginKind.BLEND) {
                    val completion = if (event.durationMs > 0L) {
                        event.playedMs.toDouble() / event.durationMs.toDouble()
                    } else {
                        1.0
                    }
                    if (completion >= 0.85 || event.seekBackCount > 0) {
                        maybeTriggerBackgroundHarvest(
                            trackKey = event.trackKey,
                            artistId = event.artistIds.firstOrNull(),
                            nowEpochMs = now,
                            isPlaybackFinish = true,
                        )
                    }
                }
            }

            is HomeEvent.TrackSkipped -> {
                val skipToken = attributionLedger.resolve(event.trackKey, null, now)
                val ratio = if (event.durationMs > 0L) {
                    (event.playedMs.toDouble() / event.durationMs.toDouble()).coerceIn(0.0, 1.0)
                } else {
                    0.0
                }
                if (skipToken != null) {
                    val skipReward = if (ratio < config.weights.earlySkipMaxRatio) 0.0 else ratio
                    recordPropensityIdempotent(
                        PropensityRecord(
                            token = skipToken.copy(decisionId = "skip:${skipToken.decisionId}"),
                            examined = true,
                            dwellMs = event.playedMs,
                            observedReward = skipReward,
                            rewardKind = RewardOutcomeKind.CLICK_SKIP,
                            recordedEpochMs = now,
                        ),
                    )
                }
                if (ratio >= config.weights.outroSkipMinRatio) {
                    exposureStore.append(
                        ExposureRecord(
                            trackKey = event.trackKey,
                            artistIds = event.artistIds,
                            shelfId = "playback",
                            atEpochMs = now,
                            kind = ExposureKind.PLAYED,
                        ),
                    )
                }
                ingestSignal(
                    Signal.Skipped(
                        id = nextSignalId("skip", now),
                        atEpochMs = now,
                        localHourOfDay = hour,
                        trackKey = event.trackKey,
                        artistIds = event.artistIds,
                        genres = event.genres,
                        playedMs = event.playedMs,
                        durationMs = event.durationMs,
                        sourceOrigin = event.sourceOrigin,
                        initiationSource = event.initiationSource,
                        outputRoute = event.outputRoute.takeIf { it != OutputRoute.UNKNOWN } ?: currentRoute,
                        dayOfWeek = dayOfWeek,
                        seekBackCount = event.seekBackCount,
                        exitReason = event.exitReason,
                        engagedLyrics = event.engagedLyrics,
                        isExplicitReplay = event.isExplicitReplay,
                        savedOrQueued = event.savedOrQueued,
                        lyricsEngagedSec = event.lyricsEngagedSec,
                        seekBackTargetFraction = event.seekBackTargetFraction,
                        stableRouteVolumeDeltaDb = event.stableRouteVolumeDeltaDb,
                        audioRouteClass = event.audioRouteClass,
                        isPrivateSession = event.isPrivateSession,
                        attribution = skipToken,
                        playbackContext = event.playbackContext,
                        lyricsInteraction = event.lyricsInteraction,
                        surfaceFacts = event.surfaceFacts,
                        wasAutoResumedOnRouteConnect = event.wasAutoResumedOnRouteConnect,
                        consecutiveSameTrackLoopIndex = event.consecutiveSameTrackLoopIndex,
                        origin = event.origin,
                    ),
                )
                if (!event.isPrivateSession && event.origin.kind != com.streamify.brain.api.PlaybackOriginKind.BLEND) {
                    val completion = if (event.durationMs > 0L) {
                        event.playedMs.toDouble() / event.durationMs.toDouble()
                    } else {
                        1.0
                    }
                    if (completion >= 0.85 || event.seekBackCount > 0) {
                        maybeTriggerBackgroundHarvest(
                            trackKey = event.trackKey,
                            artistId = event.artistIds.firstOrNull(),
                            nowEpochMs = now,
                            isPlaybackFinish = true,
                        )
                    }
                }
            }

            is HomeEvent.QueuePromoted -> {
                ingestSignal(
                    Signal.QueuePromoted(
                        id = nextSignalId("q_prom", now),
                        atEpochMs = now,
                        localHourOfDay = hour,
                        trackKey = event.trackKey,
                        artistIds = event.artistIds,
                        genres = event.genres,
                        isPlayNext = event.isPlayNext,
                        dayOfWeek = dayOfWeek,
                    ),
                )
            }

            is HomeEvent.QueueEvicted -> {
                ingestSignal(
                    Signal.QueueEvicted(
                        id = nextSignalId("q_evict", now),
                        atEpochMs = now,
                        localHourOfDay = hour,
                        trackKey = event.trackKey,
                        artistIds = event.artistIds,
                        genres = event.genres,
                        dayOfWeek = dayOfWeek,
                    ),
                )
            }

            is HomeEvent.ShelfSkipped -> {
                exposureStore.append(
                    ExposureRecord(
                        trackKey = TrackKey(""),
                        shelfId = event.shelfId,
                        atEpochMs = now,
                        kind = ExposureKind.SHELF_SKIPPED,
                    ),
                )
            }

            is HomeEvent.TrackLiked -> {
                ingestSignal(
                    Signal.Liked(
                        id = nextSignalId("like", now),
                        atEpochMs = now,
                        localHourOfDay = hour,
                        trackKey = event.trackKey,
                        artistIds = event.artistIds,
                        genres = event.genres,
                        isLiked = event.isLiked,
                    ),
                )
                if (event.isLiked) {
                    maybeTriggerBackgroundHarvest(
                        trackKey = event.trackKey,
                        artistId = event.artistIds.firstOrNull(),
                        nowEpochMs = now,
                        isPlaybackFinish = false,
                    )
                }
            }

            is HomeEvent.PlaylistAdded -> {
                ingestSignal(
                    Signal.PlaylistAdded(
                        id = nextSignalId("pl_add", now),
                        atEpochMs = now,
                        localHourOfDay = hour,
                        trackKey = event.trackKey,
                        artistIds = event.artistIds,
                        genres = event.genres,
                        playlistId = event.playlistId,
                    ),
                )
            }

            is HomeEvent.PlaylistRemoved -> {
                ingestSignal(
                    Signal.PlaylistRemoved(
                        id = nextSignalId("pl_rem", now),
                        atEpochMs = now,
                        localHourOfDay = hour,
                        trackKey = event.trackKey,
                        artistIds = event.artistIds,
                        genres = event.genres,
                        playlistId = event.playlistId,
                    ),
                )
            }

            is HomeEvent.GenreVetoed -> {
                ingestSignal(
                    Signal.Vetoed(
                        id = nextSignalId("veto_genre", now),
                        atEpochMs = now,
                        localHourOfDay = hour,
                        subject = SubjectRef.Genre(event.genreId),
                        reason = event.reason,
                        label = event.genreId.value,
                    ),
                )
            }

            is HomeEvent.SearchResultSelected -> {
                if (event.trackKey != null || event.artistIds.isNotEmpty() || event.genres.isNotEmpty()) {
                    ingestSignal(
                        Signal.SearchIntent(
                            id = nextSignalId("search", now),
                            atEpochMs = now,
                            localHourOfDay = hour,
                            trackKey = event.trackKey,
                            artistIds = event.artistIds,
                            genres = event.genres,
                        ),
                    )
                }
            }

            is HomeEvent.TrackVetoed -> {
                runCatching {
                    exposureStore.append(
                        ExposureRecord(
                            trackKey = event.trackKey,
                            artistIds = event.artistIds,
                            shelfId = "veto",
                            atEpochMs = now,
                            kind = ExposureKind.DISMISSED,
                        ),
                    )
                }.onFailure { if (it is CancellationException) throw it }
                ingestSignal(
                    Signal.Vetoed(
                        id = nextSignalId("veto_track", now),
                        atEpochMs = now,
                        localHourOfDay = hour,
                        subject = SubjectRef.Track(event.trackKey),
                        reason = event.reason,
                        label = event.trackTitle,
                    ),
                )
            }

            is HomeEvent.ArtistVetoed -> {
                runCatching {
                    exposureStore.append(
                        ExposureRecord(
                            trackKey = TrackKey(""),
                            // Carry the vetoed artist's normalized name as a pseudo id ("nm:<norm>")
                            // alongside the real channel id, so "Hide Artist" issued on an official
                            // channel also suppresses Topic-channel and bare-name items of the same
                            // human artist. See DefaultIdentityResolver.NAME_KEY_PREFIX.
                            artistIds = buildList {
                                add(event.artistId)
                                val norm = identityResolver.normalizeArtist(event.artistName.orEmpty())
                                if (norm.isNotEmpty()) add(ArtistId(DefaultIdentityResolver.NAME_KEY_PREFIX + norm))
                            },
                            shelfId = "veto",
                            atEpochMs = now,
                            kind = ExposureKind.DISMISSED,
                        ),
                    )
                }.onFailure { if (it is CancellationException) throw it }
                ingestSignal(
                    Signal.Vetoed(
                        id = nextSignalId("veto_artist", now),
                        atEpochMs = now,
                        localHourOfDay = hour,
                        subject = SubjectRef.Artist(event.artistId),
                        reason = event.reason,
                        label = event.artistName,
                    ),
                )
            }

            is HomeEvent.UnvetoTrack -> {
                runCatching {
                    exposureStore.clearDismissed(trackKey = event.trackKey)
                }.onFailure { if (it is CancellationException) throw it }
                ingestSignal(
                    Signal.Unvetoed(
                        id = nextSignalId("unveto_track", now),
                        atEpochMs = now,
                        localHourOfDay = hour,
                        subject = SubjectRef.Track(event.trackKey),
                    ),
                )
            }

            is HomeEvent.UnvetoArtist -> {
                val restoredIds = buildList {
                    add(event.artistId)
                    val label = event.artistName
                        ?: defaultTasteCore.snapshot.value.vetoedArtistLabels[event.artistId]
                    val norm = identityResolver.normalizeArtist(label.orEmpty())
                    if (norm.isNotEmpty()) add(ArtistId(DefaultIdentityResolver.NAME_KEY_PREFIX + norm))
                }
                runCatching {
                    exposureStore.clearDismissed(artistIds = restoredIds)
                }.onFailure { if (it is CancellationException) throw it }
                ingestSignal(
                    Signal.Unvetoed(
                        id = nextSignalId("unveto_artist", now),
                        atEpochMs = now,
                        localHourOfDay = hour,
                        subject = SubjectRef.Artist(event.artistId),
                    ),
                )
            }

            is HomeEvent.ViewportLocked,
            is HomeEvent.ViewportLockedSlots,
            is HomeEvent.MoodFilterChanged,
            is HomeEvent.RegionChanged,
            is HomeEvent.YouTubeLoginChanged,
            is HomeEvent.OutputRouteChanged,
            is HomeEvent.ConnectivityChanged,
            -> Unit

            is HomeEvent.DeviceEnvironmentUpdated -> {
                pillar1State = pillar1Pipeline.onDeviceEnvironmentUpdated(
                    formFactor = event.formFactor,
                    deviceLocalesIso = event.deviceLocalesIso,
                    state = pillar1State,
                )
            }

            is HomeEvent.SleepTimerStateChanged -> {
                val (next, _) = pillar1Pipeline.onSleepTimerChanged(
                    active = event.active,
                    state = pillar1State,
                    config = config.pillar1,
                    weights = config.weights,
                )
                pillar1State = next
                triggerPillar2FastTransition(sleepTimerActive = event.active)
            }

            is HomeEvent.AcousticSpaceChanged -> {
                val (next, _) = pillar1Pipeline.onAcousticSpaceChanged(
                    currentSpace = event.currentSpace,
                    state = pillar1State,
                    config = config.pillar1,
                    weights = config.weights,
                )
                pillar1State = next
                triggerPillar2FastTransition(sleepTimerActive = pillar1Pipeline.sleepTimerActive)
            }

            is HomeEvent.SessionBoundaryHint -> {
                val (next, _) = pillar1Pipeline.onSessionBoundary(
                    state = pillar1State,
                    config = config.pillar1,
                    weights = config.weights,
                )
                pillar1State = next
                if (config.pillar2.enabled) {
                    val famTracks = defaultTasteCore.snapshot.value.trackScores.filterValues { it > 0.0 }.keys
                    pillar2State = pillar2Pipeline.flushSession(
                        state = pillar2State,
                        familiarTracks = famTracks,
                        allFeatures = affectFeatureCacheState.value.mapKeys { it.key.value },
                        config = config.pillar2,
                    )
                }
                sessionSteering.onSessionBoundary(event.timestampMs)
                browsingStalled = false
            }

            is HomeEvent.SessionSteeringChanged -> {
                if (config.pillar4.enabled && config.pillar4.enableSessionSteering) {
                    sessionSteering.updateSteering(
                        familiarity = event.familiarity,
                        arousal = event.arousal,
                        vocal = event.vocal,
                        nowEpochMs = event.timestampMs,
                    )
                }
            }

            is HomeEvent.RoomDjToggled -> {
                if (config.pillar4.enabled && config.pillar4.enableSessionSteering) {
                    sessionSteering.setRoomDj(event.enabled, event.timestampMs)
                }
            }

            is HomeEvent.ResetSessionSteering -> {
                sessionSteering.reset(clock.nowEpochMs())
            }

            is HomeEvent.HomeBrowsingStalled -> {
                if (config.pillar4.enabled && config.pillar4.enableAdaptiveDensity && event.dwellMs >= 12_000L) {
                    browsingStalled = true
                }
            }

            is HomeEvent.TrackDeferredForNow -> {
                if (config.pillar4.enabled && config.pillar4.enableTrustRepair) {
                    val contract = currentContextReadContract()
                    val famIds = defaultTasteCore.snapshot.value.trackScores.filterValues { it > 0.0 }.keys.mapTo(HashSet()) { it.value }
                    val dir = trustRepair.evaluateSkipOrDefer(
                        trackId = event.trackId,
                        skipClass = null,
                        playedMs = 0L,
                        explicitDefer = event.scope,
                        candidates = lastRankedForRepair,
                        familiarTrackIds = famIds,
                        contextContract = contract,
                        isOffline = isOfflineOverride,
                        nowEpochMs = event.timestampMs,
                    )
                    if (dir != null) _trustRepairDirective.value = dir
                    _feed.update { cur -> viewportMerger.stripTrackFromSnapshot(cur, TrackKey(event.trackId)) }
                }
            }
        }

        maybeRescoreOnInflection(event)
    }

    private suspend fun maybeRescoreOnInflection(event: HomeEvent) {
        val pool = lastHarvestedPool ?: return
        val shouldCheck = event is HomeEvent.PlayFinished ||
            event is HomeEvent.TrackSkipped ||
            event is HomeEvent.QueuePromoted ||
            event is HomeEvent.QueueEvicted ||
            event is HomeEvent.OutputRouteChanged ||
            event is HomeEvent.ConnectivityChanged ||
            event is HomeEvent.AcousticSpaceChanged ||
            event is HomeEvent.SleepTimerStateChanged ||
            event is HomeEvent.SessionSteeringChanged ||
            event is HomeEvent.RoomDjToggled ||
            event is HomeEvent.ResetSessionSteering ||
            event is HomeEvent.HomeBrowsingStalled ||
            event is HomeEvent.TrackDeferredForNow
        if (!shouldCheck) return

        val now = clock.nowEpochMs()
        val taste = defaultTasteCore.snapshot.value
        val tailSignals = readRecentSignalsTail()
        val nextSession = SessionContextAnalyzer.analyze(
            tailSignals = tailSignals,
            trackFeatures = pool.audioFeatures,
            nowEpochMs = now,
            config = config,
            familiarTracks = taste.trackScores.filterValues { it > 0.5 }.keys,
            previousModes = lastComposedModes,
        )
        val prevSession = lastSessionContext
        val modeShift = lastComposedModes?.let { prev ->
            SessionContextAnalyzer.l1Distance(nextSession.modeDistribution, prev)
        } ?: 0.0
        val isPillar4Action = event is HomeEvent.SessionSteeringChanged ||
            event is HomeEvent.RoomDjToggled ||
            event is HomeEvent.ResetSessionSteering ||
            event is HomeEvent.HomeBrowsingStalled ||
            event is HomeEvent.TrackDeferredForNow ||
            (event is HomeEvent.TrackSkipped && _trustRepairDirective.value != null)
        val isInflection = isPillar4Action ||
            event is HomeEvent.OutputRouteChanged ||
            event is HomeEvent.ConnectivityChanged ||
            modeShift >= 0.25 ||
            (nextSession.skipStreakCount >= 3 && (prevSession?.skipStreakCount ?: 0) < 3) ||
            nextSession.obsessionProtectedTracks != prevSession?.obsessionProtectedTracks ||
            (nextSession.activeAnchorTracks.firstOrNull() != prevSession?.activeAnchorTracks?.firstOrNull() &&
                nextSession.activeAnchorTracks.isNotEmpty()) ||
            (event is HomeEvent.QueueEvicted && feedContainsTrack(event.trackKey))
        if (!isInflection) return

        lastSessionContext = nextSession
        val cutoffMs = now - max(config.fatigue.explicitDismissDays.toLong(), 4L) * MS_PER_DAY
        val exposures = runCatching { exposureStore.readRecent(cutoffMs) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptyList())

        val snapshot = buildSnapshot(
            phase = _feed.value.phase,
            pool = pool,
            taste = taste,
            exposures = exposures,
            now = now,
            hour = clock.localHourOfDay(),
            region = activeRegionOverride ?: lastRegionCode,
            isLoggedIn = loggedInOverride ?: lastLoggedIn,
            dayOfWeek = clock.localDayOfWeek(),
            sessionContext = nextSession,
            shelfAffinityScores = computeShelfAffinityScores(exposures, now),
        )
        publishMergedSnapshot(snapshot, bypassLock = false)
    }

    private fun feedContainsTrack(trackKey: TrackKey): Boolean =
        _feed.value.shelves.any { shelf ->
            when (shelf) {
                is com.streamify.brain.api.HomeShelf.QuickPicksShelf ->
                    shelf.items.any { it.candidate.trackKey == trackKey }
                is com.streamify.brain.api.HomeShelf.NewReleasesShelf ->
                    shelf.items.any { it.candidate.trackKey == trackKey }
                else -> false
            }
        }

    private suspend fun readRecentSignalsTail(limit: Int = 120): List<Signal> = runCatching {
        val latest = signalLog.latestCursor()
        if (latest <= 0L) return emptyList()
        val after = (latest - limit.toLong()).coerceAtLeast(0L)
        signalLog.readAfter(after, limit).map { it.signal }
    }.onFailure { if (it is CancellationException) throw it }
        .getOrDefault(emptyList())

    private fun computeShelfAffinityScores(
        exposures: List<ExposureRecord>,
        nowEpochMs: Long,
    ): Map<String, Double> {
        if (exposures.isEmpty()) return emptyMap()
        val halfLifeMs = (config.fatigue.shelfSkipDecayDays.coerceAtLeast(1.0) * MS_PER_DAY)
        val scores = HashMap<String, Double>()
        for (rec in exposures) {
            val ageMs = max(0L, nowEpochMs - rec.atEpochMs).toDouble()
            val decay = 1.0 / (1.0 + ageMs / halfLifeMs)
            when (rec.kind) {
                ExposureKind.PLAYED -> if (rec.shelfId.isNotBlank() && rec.shelfId != "playback") {
                    scores[rec.shelfId] = (scores[rec.shelfId] ?: 0.0) + 1.0 * decay
                }
                ExposureKind.SHELF_SKIPPED -> if (rec.shelfId.isNotBlank()) {
                    scores[rec.shelfId] = (scores[rec.shelfId] ?: 0.0) - 0.6 * decay
                }
                else -> Unit
            }
        }
        return scores
    }

    private fun buildSnapshot(
        phase: FeedPhase,
        pool: HarvestedPool,
        taste: com.streamify.brain.api.TasteSnapshot,
        exposures: List<ExposureRecord>,
        now: Long,
        hour: Int,
        region: String,
        isLoggedIn: Boolean,
        dayOfWeek: Int = 1,
        sessionContext: SessionContext? = null,
        shelfAffinityScores: Map<String, Double> = emptyMap(),
        speedDialRotationSeed: Long = 0L,
        coroutineContext: CoroutineContext = EmptyCoroutineContext,
    ): HomeFeedSnapshot {
        val sessionModes = if (config.pillar2.enabled && config.pillar2.enableSevenModes) {
            pillar2Pipeline.currentModes().toLegacy4ModeDistribution()
        } else {
            sessionContext?.modeDistribution ?: SessionModeDistribution()
        }
        val p2Context = if (config.pillar2.enabled) {
            pillar2Pipeline.buildDecisionContext(pillar2State, config.pillar2)
        } else {
            null
        }
        val effectivePolicy = DefaultPolicyResolver.resolveWithPillar2(
            config = config,
            learned = taste.learnedPolicy,
            sessionModes = sessionModes,
            pillar2Context = p2Context,
            diversityHealth = pillar2State.diversityHealth,
            seed = now,
        )
        lastComposedModes = sessionModes
        val effectiveConfig = config.copy(
            ranking = effectivePolicy.rankingWeights,
            fatigue = effectivePolicy.fatiguePolicy,
            quickPicksShelf = effectivePolicy.quickPicksShelf,
        )

        val rawMergedTracks = resolveAndVeto.resolveAndFilterTracks(
            pool = pool,
            taste = taste,
            recentExposures = exposures,
            nowEpochMs = now,
            fatiguePolicy = effectiveConfig.fatigue,
            priorAsset = loadedPriorAsset,
        )
        val updatedFeatureCache = affectFeatureCacheState.updateAndGet { current ->
            val next = LinkedHashMap(current)
            for (merged in rawMergedTracks) {
                val features = merged.primary.audioFeatures ?: continue
                next.remove(features.trackKey)
                next[features.trackKey] = features
            }
            while (next.size > AFFECT_FEATURE_CACHE_SIZE) {
                val eldest = next.keys.firstOrNull() ?: break
                next.remove(eldest)
            }
            next
        }

        val seedFeaturesByTrackId = HashMap<String, AudioFeatures>(updatedFeatureCache.size + pool.audioFeatures.size)
        for ((k, v) in updatedFeatureCache) seedFeaturesByTrackId[k.value] = v
        for ((k, v) in pool.audioFeatures) seedFeaturesByTrackId[k.value] = v
        val colorimetrySnapshot = thumbnailColorimetryCacheState.value
        val mergedTracks = rawMergedTracks.map { merged ->
            val track = merged.primary
            val buffered = discoveryRingBuffer.get(track.trackKey)
            val colorimetry = colorimetrySnapshot[track.trackKey]
            if (buffered != null || (track.audioFeatures == null && (colorimetry != null || track.durationSeconds != null))) {
                val synthesized = VibePropagationKernel.synthesize(
                    candidate = track,
                    buffered = buffered,
                    seedFeaturesByTrackId = seedFeaturesByTrackId,
                    thumbnailColorimetry = colorimetry,
                )
                if (synthesized != null && synthesized != track.audioFeatures) {
                    merged.copy(primary = track.copy(audioFeatures = synthesized))
                } else {
                    merged
                }
            } else {
                merged
            }
        }
        val filteredArtists = resolveAndVeto.filterArtists(
            artists = pool.artists,
            taste = taste,
            recentExposures = exposures,
            nowEpochMs = now,
            fatiguePolicy = effectiveConfig.fatigue,
        )
        val filteredYtm = resolveAndVeto.filterYtmSections(
            sections = pool.ytmSections,
            taste = taste,
            recentExposures = exposures,
            nowEpochMs = now,
            fatiguePolicy = effectiveConfig.fatigue,
        )

        val dayBucket = now / MS_PER_DAY
        val dailySeed = dayBucket * 6364136223846793005L + seedSalt
        val artistIdentity = ArtistIdentityIndex(
            resolver = identityResolver,
            taste = taste,
            knownPairs = buildList {
                for (c in pool.candidates) {
                    val nameCount = c.artistNames.size
                    val idCount = c.artistIds.size
                    // Pair positionally only when both parallel lists match in length; mismatched
                    // lists (e.g. a collaborator omitted from artistIds) would mis-pair ids.
                    if (idCount > 0 && idCount == nameCount) {
                        for (i in 0 until idCount) {
                            val id = c.artistIds[i]
                            val name = c.artistNames[i]
                            if (id.value.isNotBlank() && name.isNotBlank()) add(id to name)
                        }
                    }
                }
                for (a in pool.artists) {
                    if (a.artistId.value.isNotBlank() && a.name.isNotBlank()) add(a.artistId to a.name)
                }
            },
        )
        val rawContextContract = if (config.pillar1.enabled) {
            pillar1Pipeline.currentReadContract(pillar1State, now)
        } else {
            null
        }
        val contextContract = if (rawContextContract != null && config.pillar4.enabled && config.pillar4.enableSessionSteering) {
            sessionSteering.applyToContextContract(rawContextContract, now)
        } else {
            rawContextContract
        }
        val effectiveP2Context = if (p2Context != null && config.pillar4.enabled && config.pillar4.enableSessionSteering) {
            p2Context.copy(
                policyVector = sessionSteering.applyToPolicy(p2Context.policyVector, now),
            )
        } else {
            p2Context
        }
        val steeringSnapshot = sessionSteering.currentDecayedState(now)
        val activeReAnchorLock = trustRepair.currentLock(now).takeIf { config.pillar4.enabled && config.pillar4.enableTrustRepair && it.active }
        val deferredIds = if (config.pillar4.enabled) {
            sessionSteering.sessionMutes.activeDeferredTrackIds(
                now,
                contextContract?.activeSpace ?: com.streamify.brain.api.AcousticSpace.PRIVATE_BUBBLE,
            )
        } else {
            emptySet()
        }
        val activeTrackFeat = sessionContext?.activeAnchorTracks?.firstOrNull()?.let { affectFeatureCacheState.value[it] }
        val meamMults = if (mergedTracks.isNotEmpty()) {
            val map = HashMap<String, Double>()
            for (m in mergedTracks) {
                val id = m.primary.trackKey.value
                val mult = affectEngine.meamResurfacingMultiplier(
                    trackId = id,
                    albumId = m.primary.albumId,
                    nowEpochMs = now,
                    localHourOfDay = hour,
                    acousticSpace = contextContract?.activeSpace ?: com.streamify.brain.api.AcousticSpace.PRIVATE_BUBBLE,
                    pillar2Context = p2Context,
                )
                if (mult < 1.0f) map[id] = mult.toDouble()
            }
            map
        } else {
            emptyMap()
        }
        val scoringCtx = ScoringContext(
            taste = taste,
            tasteCore = defaultTasteCore,
            config = effectiveConfig,
            exposures = exposures,
            nowEpochMs = now,
            localHourOfDay = hour,
            regionCode = region,
            isYouTubeLoggedIn = isLoggedIn,
            dailySeed = dailySeed,
            moodLabel = activeMoodLabel,
            moodParams = activeMoodParams,
            moodKey = activeMoodKey,
            artistIdentity = artistIdentity,
            dayOfWeek = dayOfWeek,
            sessionContext = sessionContext,
            isOffline = isOfflineOverride,
            affect = affectEngine.scoringView(now, affectContextKey()),
            priorAsset = loadedPriorAsset,
            contextContract = contextContract,
            pillar2State = if (config.pillar2.enabled) pillar2State else null,
            pillar2Context = effectiveP2Context,
            linguisticProfile = pillar1State.userLinguisticProfile,
            activeTrackFeatures = activeTrackFeat,
            mutedTrackIds = affectEngine.mutedTrackIdsSnapshot(),
            mutedAlbumIds = affectEngine.mutedAlbumIdsSnapshot(),
            meamMultipliers = meamMults,
            sessionSteering = steeringSnapshot,
            sessionDeferredTrackIds = deferredIds,
            familiarReAnchorLock = activeReAnchorLock,
        )
        val rawRankedTracks = scoringKernel.score(scoringCtx, mergedTracks, coroutineContext)
        lastRankedForRepair = rawRankedTracks
        affectEngine.recordShadowPass(rawRankedTracks, now, isPrivateSession = false)
        val rankedTracks = affectEngine.antiRumination(rawRankedTracks, now, isPrivateSession = false)

        val affectHooks = affectEngine.pillar3AffectHooks(now)
        val choiceBudget = if (config.pillar4.enabled) {
            FeedDensityPolicy.resolveBudget(
                cognitiveBandwidth = effectiveP2Context?.modeDistribution?.cognitiveBandwidth ?: 0.50f,
                affectHooks = affectHooks,
                contextContract = contextContract ?: com.streamify.brain.api.ContextReadContract(),
                browsingStalled = browsingStalled,
                config = config.pillar4,
            )
        } else {
            null
        }
        val framingKey = if (config.pillar4.enabled && config.pillar4.enableNonCreepyFraming && choiceBudget != null) {
            sessionSteering.resolveFramingKey(
                tier = choiceBudget.tier,
                contextContract = contextContract ?: com.streamify.brain.api.ContextReadContract(),
                pillar2Context = effectiveP2Context,
                localHourOfDay = hour,
                trustRepairActive = activeReAnchorLock != null,
                nowEpochMs = now,
            )
        } else {
            null
        }

        val unclickedImpressions = HashMap<TrackKey, Int>()
        for (entry in discoveryRingBuffer.entries()) {
            val lastImpressed = entry.lastImpressedMs ?: continue
            if (entry.impressionCount > 0 && (now - lastImpressed) >= 600_000L) {
                unclickedImpressions[entry.track.trackKey] = entry.impressionCount
            }
        }
        val shelves = shelfComposer.compose(
            rankedTracks = rankedTracks,
            artists = filteredArtists,
            mixes = pool.mixes,
            chart = pool.chart,
            playlists = pool.playlists,
            ytmSections = filteredYtm,
            taste = taste,
            tasteCore = defaultTasteCore,
            localHourOfDay = hour,
            regionCode = region,
            isYouTubeLoggedIn = isLoggedIn,
            config = effectiveConfig,
            identityResolver = identityResolver,
            sessionContext = sessionContext,
            outputRoute = activeOutputRoute ?: clock.outputRoute(),
            dayType = DayType.fromDayOfWeek(dayOfWeek),
            shelfAffinityScores = shelfAffinityScores,
            quickPicksSpec = effectivePolicy.quickPicksShelf,
            history = pool.historyRecords,
            followedArtists = pool.followedArtists,
            speedDialSpec = effectiveConfig.speedDialShelf,
            nowEpochMs = now,
            speedDialRotationSeed = speedDialRotationSeed,
            feedChoiceBudget = choiceBudget,
            framingKey = framingKey,
            exposures = exposures,
            nowPlayingTrackKey = null,
            unclickedImpressionsByTrack = unclickedImpressions,
        )

        val guardedShelves = if (
            config.affect.enabled &&
            config.affect.moodAwareRankingEnabled &&
            config.affect.psychologyWeight > 0.0
        ) {
            shelves.map { shelf ->
                if (shelf is HomeShelf.QuickPicksShelf) {
                    shelf.copy(items = affectEngine.antiRumination(shelf.items, now))
                } else {
                    shelf
                }
            }
        } else {
            shelves
        }
        val attributedShelves = attachAttribution(guardedShelves, effectivePolicy.policyHash, now)

        return HomeFeedSnapshot(
            sessionId = sessionId,
            revision = nextRevision(),
            phase = phase,
            needsCalibration = !taste.hasCalibration,
            shelves = attributedShelves,
            hasStagedRefresh = false,
            degradedProviders = pool.degradedProviders,
            generatedAtEpochMs = now,
            feedChoiceBudget = choiceBudget,
            sessionSteeringState = steeringSnapshot,
            trustRepairDirective = _trustRepairDirective.value,
        )
    }

    private fun attachAttribution(
        shelves: List<HomeShelf>,
        policyHash: String,
        emittedEpochMs: Long,
    ): List<HomeShelf> = shelves.map { shelf ->
        when (shelf) {
            is HomeShelf.QuickPicksShelf -> {
                val setHash = CanonicalHash.candidateSetHash(shelf.items.map { it.candidate.trackKey.value })
                val forceStatic = !config.adaptation.banditExplorationEnabled || config.adaptation.forceStaticPolicyV1
                val armSelection = BanditPolicyExplorer.selectArm(
                    seed = emittedEpochMs xor shelf.id.hashCode().toLong(),
                    forceStatic = forceStatic,
                )
                val itemScores = DoubleArray(shelf.items.size) { i -> shelf.items[i].score }
                val slotSelection = if (!forceStatic && shelf.items.size > 1) {
                    BanditPolicyExplorer.selectSlotItem(
                        scores = itemScores,
                        seed = emittedEpochMs xor setHash,
                    )
                } else {
                    null
                }
                shelf.copy(
                    items = shelf.items.mapIndexed { idx, item ->
                        val itemId = item.candidate.trackKey.value
                        val pItem = if (slotSelection != null && slotSelection.index == idx) {
                            slotSelection.pItemGivenArm
                        } else if (!forceStatic && shelf.items.size > 1) {
                            (1.0 / shelf.items.size.toDouble()).coerceAtLeast(BanditPolicyExplorer.MIN_ITEM_PROBABILITY)
                        } else {
                            1.0
                        }
                        item.copy(
                            attribution = AttributionToken(
                                shelfId = shelf.id,
                                rankPosition = idx,
                                poolBucket = item.candidate.sourcePool,
                                primaryRankSource = RankSource.fromOriginTag(item.candidate.originTag),
                                policyHash = policyHash,
                                decisionId = "${sessionId}_${shelf.id}_${idx}_${itemId}_${emittedEpochMs}_${nextWalSeq()}",
                                canonicalItemId = itemId,
                                policyArmId = armSelection.armId,
                                policyVersion = policyHash,
                                priorVersion = loadedPriorAsset?.priorVersion ?: 0L,
                                experimentId = if (forceStatic) "static_v1" else "bandit_ope_v1",
                                pArm = armSelection.pArm,
                                pItemGivenArm = pItem,
                                candidateSetHash = setHash,
                                predictedReward = (item.score / 5.0).coerceIn(0.0, 1.0),
                                contextBucketHash = 0L,
                                emittedEpochMs = emittedEpochMs,
                            ),
                        )
                    },
                )
            }
            else -> shelf
        }
    }

    private fun findTrackAttribution(shelfId: String, trackKey: TrackKey): AttributionToken? {
        for (shelf in _feed.value.shelves) {
            if (shelf.id == shelfId && shelf is HomeShelf.QuickPicksShelf) {
                val match = shelf.items.firstOrNull { it.candidate.trackKey == trackKey }
                if (match?.attribution != null) return match.attribution
            }
        }
        return null
    }

    private fun publishMergedSnapshot(incoming: HomeFeedSnapshot, bypassLock: Boolean) {
        val sanitized = applyPendingVetoes(incoming)
        _feed.update { current ->
            val merged = viewportMerger.merge(
                current = current,
                incoming = sanitized,
                quickPicksShelfId = config.quickPicksShelf.id,
                speedDialShelfId = config.speedDialShelf.id.takeIf { config.speedDialShelf.enabled },
                bypassLock = bypassLock,
            )
            applyPendingVetoes(merged)
        }
    }

    private fun applyPendingVetoes(snapshot: HomeFeedSnapshot): HomeFeedSnapshot {
        var out = snapshot
        for (trackKey in inFlightVetoedTracks.value) {
            out = viewportMerger.stripTrackFromSnapshot(out, trackKey)
        }
        for ((artistId, artistName) in inFlightVetoedArtists.value) {
            out = viewportMerger.stripVetoedArtist(
                current = out,
                artistId = artistId,
                artistName = artistName,
                identityResolver = identityResolver,
            )
        }
        return out
    }

    internal suspend fun awaitPendingEvents() {
        drainPendingEvents()
    }

    private suspend fun ensurePriorLoaded() {
        if (loadedPriorAsset != null) return
        val port = priorAssetPort ?: return
        priorLoadMutex.withLock {
            if (loadedPriorAsset != null) return
            val startMs = clock.nowEpochMs()
            val bytes = runCatching { port.loadVerifiedBundle() }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull() ?: return
            val parsed = SpraReader.parse(bytes) ?: return
            loadedPriorAsset = parsed
            priorLoadAttempted = true
            priorLoadDurationMs = (clock.nowEpochMs() - startMs).coerceAtLeast(0L)
        }
    }

    private suspend fun drainPendingEvents() {
        while (!closed) {
            val active = activeDrainJob.value
            if (active != null && active.isActive) {
                active.join()
            } else if (!walChannel.isEmpty || !walOverflowChannel.isEmpty) {
                triggerWalDrain()?.join()
            } else {
                break
            }
            if (!closed && (!walChannel.isEmpty || !walOverflowChannel.isEmpty)) {
                yield()
            }
        }
    }

    private suspend fun recordPropensityIdempotent(record: PropensityRecord) {
        val ledger = propensityLedger ?: return
        val decisionId = record.token.decisionId
        if (decisionId.isNotEmpty() && decisionId in seenDecisionIds) return
        runCatching { ledger.record(record) }
            .onSuccess {
                if (decisionId.isNotEmpty()) {
                    seenDecisionIds.add(decisionId)
                    while (seenDecisionIds.size > MAX_SEEN_DECISION_IDS) {
                        val oldest = seenDecisionIds.firstOrNull() ?: break
                        seenDecisionIds.remove(oldest)
                    }
                }
            }
            .onFailure { if (it is CancellationException) throw it }
    }

    fun dumpPillar1Diagnostics(): Pillar1DiagnosticsDump =
        pillar1Pipeline.dumpDiagnostics(pillar1State)

    fun dumpPillar2Diagnostics(): Pillar2DiagnosticSnapshot =
        pillar2Pipeline.dumpDiagnostics(pillar2State, config.pillar2)

    fun currentPillar2DecisionContext(): Pillar2DecisionContext =
        pillar2Pipeline.buildDecisionContext(pillar2State, config.pillar2)

    suspend fun muteMemory(scope: MemoryMuteScope): MemoryMuteEntry =
        affectEngine.muteMemory(scope, clock.nowEpochMs())

    suspend fun unmuteMemory(id: String): Boolean =
        affectEngine.unmuteMemory(id)

    fun pillar3AffectHooks(): Pillar3AffectHooks =
        affectEngine.pillar3AffectHooks(clock.nowEpochMs())

    fun affectAdminSnapshot(): AffectAdminSnapshot =
        affectEngine.adminSnapshot(clock.nowEpochMs())

    override fun undoTrustRepair(): Set<String> {
        val restored = trustRepair.undoLastRepair()
        _trustRepairDirective.value = null
        _feed.update { it.copy(trustRepairDirective = null) }
        return restored
    }

    fun currentContextReadContract(): ContextReadContract {
        val now = clock.nowEpochMs()
        val raw = pillar1Pipeline.currentReadContract(pillar1State, now)
        val steered = if (config.pillar4.enabled && config.pillar4.enableSessionSteering) {
            sessionSteering.applyToContextContract(raw, now)
        } else {
            raw
        }
        val activeLock = trustRepair.currentLock(now).takeIf { config.pillar4.enabled && config.pillar4.enableTrustRepair && it.active }
        return if (activeLock != null) {
            steered.copy(
                preferredVocalShield = steered.preferredVocalShield || activeLock.enforcedVocalShield,
                blockPrivateOnlyTracks = steered.blockPrivateOnlyTracks || activeLock.enforcedSharedSafe,
            )
        } else {
            steered
        }
    }

    private fun triggerPillar2FastTransition(sleepTimerActive: Boolean) {
        if (!config.pillar2.enabled) return
        val snap = defaultTasteCore.snapshot.value
        val famKeys = snap.trackScores.filterValues { it > 0.0 }.keys
        val dow = clock.localDayOfWeek()
        val hour = clock.localHourOfDay()
        pillar2Pipeline.onFastContextTransition(
            state = pillar2State,
            contextContract = currentContextReadContract(),
            linguisticProfile = pillar1State.userLinguisticProfile,
            familiarTracks = famKeys,
            allFeatures = affectFeatureCacheState.value.mapKeys { it.key.value },
            circadianMeanBpm = snap.globalAcousticProfile.preferredBpmCenter?.toFloat(),
            circadianMeanLoudnessDb = snap.globalAcousticProfile.preferredLoudnessDb?.toFloat(),
            localHourOfDay = hour,
            isWeekend = dow == 6 || dow == 7,
            sleepTimerActive = sleepTimerActive,
            config = config.pillar2,
        )
    }

    private suspend fun ingestSignal(signal: Signal) {
        val isPrivate = (signal is Signal.Played && signal.isPrivateSession) ||
            (signal is Signal.Skipped && signal.isPrivateSession)
        var latestInterpreted: com.streamify.brain.api.InterpretedSignal? = null
        if (!isPrivate && config.pillar1.enabled) {
            val env = SignalEnvelope(cursor = walSeq.value, signal = signal)
            val (nextP1, interpretedBatch) = pillar1Pipeline.stageSignal(env, pillar1State, config.pillar1, config.weights)
            pillar1State = nextP1
            latestInterpreted = interpretedBatch.lastOrNull()
            if (config.pillar2.enabled) {
                val snap = defaultTasteCore.snapshot.value
                val famKeys = snap.trackScores.filterValues { it > 0.0 }.keys
                val featMap = affectFeatureCacheState.value.mapKeys { it.key.value }
                if (signal is Signal.Impressed) {
                    pillar2State = pillar2State.copy(
                        lifecycleLedger = pillar2State.lifecycleLedger.recordImpression(
                            trackId = signal.trackKey.value,
                            nowEpochMs = signal.atEpochMs,
                            modes = pillar2Pipeline.currentModes(),
                            maxTracks = config.pillar2.maxLedgerTracks,
                        ),
                    )
                } else {
                    val baselines = pillar1Pipeline.currentBaselinesSnapshot(nextP1)
                    val dow = clock.localDayOfWeek()
                    val isWeekend = dow == 6 || dow == 7
                    for (interpreted in interpretedBatch) {
                        val s = interpreted.rawSignal
                        val tid = when (s) {
                            is Signal.Played -> s.trackKey.value
                            is Signal.Skipped -> s.trackKey.value
                            else -> null
                        }
                        val feat = tid?.let { featMap[it] }
                        val durMs = when (s) {
                            is Signal.Played -> s.durationMs
                            is Signal.Skipped -> s.durationMs
                            else -> 0L
                        }
                        val diffusion = if (tid != null) {
                            val sc = snap.trackScores[TrackKey(tid)] ?: 0.0
                            (sc / (sc + 2.0)).toFloat().coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        val h = PredictiveComplexityEstimator.priorComplexity(
                            graphDiffusionScore = diffusion,
                            audioFeatures = feat,
                            targetBpm = snap.globalAcousticProfile.preferredBpmCenter?.toFloat(),
                            targetLoudnessDb = snap.globalAcousticProfile.preferredLoudnessDb?.toFloat(),
                            durationMs = if (durMs > 0L) durMs else null,
                            vocalMode = interpreted.trackLinguistic.vocalMode,
                            firstLyricCueMs = null,
                            trackDomain = interpreted.trackLinguistic.domain,
                            linguisticProfile = nextP1.userLinguisticProfile,
                            dominantMode = pillar2Pipeline.currentModes().dominantMode,
                        )
                        pillar2State = pillar2Pipeline.ingestSignal(
                            state = pillar2State,
                            signal = interpreted,
                            complexityH = h,
                            baselineSkipP25Ms = baselines.skipLatencyP25Ms.toLong(),
                            baselineSkipP55Ms = baselines.skipLatencyP55Ms.toLong(),
                            genres = interpreted.genreStrings(),
                            trackFeatures = feat,
                            familiarTracks = famKeys,
                            contextContract = pillar1Pipeline.currentReadContract(nextP1, s.atEpochMs),
                            linguisticProfile = nextP1.userLinguisticProfile,
                            allFeatures = featMap,
                            circadianMeanBpm = snap.globalAcousticProfile.preferredBpmCenter?.toFloat(),
                            circadianMeanLoudnessDb = snap.globalAcousticProfile.preferredLoudnessDb?.toFloat(),
                            localHourOfDay = s.localHourOfDay,
                            isWeekend = isWeekend,
                            sleepTimerActive = pillar1Pipeline.sleepTimerActive,
                            config = config.pillar2,
                        )
                    }
                }
            }
        }
        defaultTasteCore.ingest(signal)
        val trackKey = when (signal) {
            is Signal.Played -> signal.trackKey
            is Signal.Skipped -> signal.trackKey
            is Signal.QueuePromoted -> signal.trackKey
            is Signal.QueueEvicted -> signal.trackKey
            is Signal.Liked -> signal.trackKey
            is Signal.PlaylistAdded -> signal.trackKey
            is Signal.PlaylistRemoved -> signal.trackKey
            else -> null
        }
        val baselinesNow = pillar1Pipeline.currentBaselinesSnapshot(pillar1State)
        val prevAmbush = affectEngine.pillar3AffectHooks(signal.atEpochMs).recentMeamAmbushTrackId
        affectEngine.ingest(
            signal = signal,
            features = trackKey?.let { affectFeatureCacheState.value[it] },
            contextKey = affectContextKey(),
            sessionContext = lastSessionContext,
            interpreted = latestInterpreted,
            pillar2Context = if (config.pillar2.enabled) currentPillar2DecisionContext() else null,
            skipLatencyP25Ms = baselinesNow.skipLatencyP25Ms.toLong(),
        )
        val newAmbush = affectEngine.pillar3AffectHooks(signal.atEpochMs).recentMeamAmbushTrackId
        if (!isPrivate && config.pillar4.enabled && config.pillar4.enableTrustRepair) {
            val snap = defaultTasteCore.snapshot.value
            val famIds = snap.trackScores.filterValues { it > 0.0 }.keys.mapTo(HashSet()) { it.value }
            val contract = currentContextReadContract()
            if (newAmbush != null && newAmbush != prevAmbush) {
                val dir = trustRepair.triggerMemoryAmbushRepair(
                    trackId = newAmbush,
                    candidates = lastRankedForRepair,
                    familiarTrackIds = famIds,
                    contextContract = contract,
                    isOffline = isOfflineOverride,
                    nowEpochMs = signal.atEpochMs,
                )
                _trustRepairDirective.value = dir
            } else {
                when (signal) {
                    is Signal.Played -> {
                        browsingStalled = false
                        trustRepair.observeCompletedTrack(
                            trackId = signal.trackKey.value,
                            isFamiliar = (snap.trackScores[signal.trackKey] ?: 0.0) > 0.0,
                            nowEpochMs = signal.atEpochMs,
                        )
                    }
                    is Signal.Skipped -> {
                        val dir = trustRepair.evaluateSkipOrDefer(
                            trackId = signal.trackKey.value,
                            skipClass = latestInterpreted?.skipClass,
                            playedMs = signal.playedMs,
                            explicitDefer = null,
                            candidates = lastRankedForRepair,
                            familiarTrackIds = famIds,
                            contextContract = contract,
                            isOffline = isOfflineOverride,
                            nowEpochMs = signal.atEpochMs,
                        )
                        if (dir != null) _trustRepairDirective.value = dir
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun maybeTriggerBackgroundHarvest(
        trackKey: TrackKey,
        artistId: ArtistId?,
        nowEpochMs: Long,
        isPlaybackFinish: Boolean,
    ) {
        if (closed) return
        val prevPair = if (isPlaybackFinish) lastFinishedArtistPair else null
        if (isPlaybackFinish && artistId != null) {
            lastFinishedArtistPair = trackKey to artistId
        }
        val shouldCoOccur = isPlaybackFinish &&
            !coOccurrenceHarvestedInSession &&
            prevPair != null &&
            artistId != null &&
            prevPair.second != artistId &&
            prevPair.first != trackKey
        val debounceElapsed = (nowEpochMs - lastPositiveHarvestMs) >= 180_000L
        if (!debounceElapsed && !shouldCoOccur) return
        val taste = defaultTasteCore.snapshot.value
        val localKeys = taste.trackScores.keys
        val triggerHop2 = ((nowEpochMs xor trackKey.value.hashCode().toLong()) and 3L) == 0L
        brainScope.launch(computeDispatcher) {
            runCatching {
                val metaByKey = HashMap<TrackKey, Pair<String, String>>()
                lastHarvestedPool?.let { pool ->
                    for (c in pool.candidates) {
                        val a = c.artistNames.firstOrNull().orEmpty()
                        if (c.title.isNotBlank()) metaByKey[c.trackKey] = c.title to a
                    }
                    for (h in pool.historyRecords) {
                        val a = h.artistNames.firstOrNull().orEmpty()
                        if (h.title.isNotBlank()) metaByKey[h.trackKey] = h.title to a
                    }
                }
                if (trackKey !in metaByKey || (prevPair != null && prevPair.first !in metaByKey)) {
                    val recentHist = runCatching { library.history(50) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrDefault(emptyList())
                    for (h in recentHist) {
                        val a = h.artistNames.firstOrNull().orEmpty()
                        if (h.title.isNotBlank() && h.trackKey !in metaByKey) metaByKey[h.trackKey] = h.title to a
                    }
                }

                var updatedBuffer = false
                if (debounceElapsed) {
                    val seedTitle = metaByKey[trackKey]?.first.orEmpty()
                    val added = harvester.harvestPositiveSignal(
                        seedTrackId = trackKey,
                        seedTitle = seedTitle,
                        clusterId = 1,
                        ringBuffer = discoveryRingBuffer,
                        localHistoryKeys = localKeys,
                        vetoedKeys = taste.vetoedTracks,
                        config = config,
                        triggerHop2 = triggerHop2,
                    )
                    if (added) {
                        lastPositiveHarvestMs = clock.nowEpochMs()
                        updatedBuffer = true
                    }
                }
                if (shouldCoOccur && prevPair != null) {
                    val metaA = metaByKey[prevPair.first]
                    val metaB = metaByKey[trackKey]
                    if (metaA != null && metaB != null && metaA.first.isNotBlank() && metaB.first.isNotBlank()) {
                        val added = harvester.harvestCoOccurrencePair(
                            trackATitle = metaA.first,
                            artistA = metaA.second,
                            trackBTitle = metaB.first,
                            artistB = metaB.second,
                            trackAKey = prevPair.first,
                            trackBKey = trackKey,
                            clusterId = 1,
                            ringBuffer = discoveryRingBuffer,
                            localHistoryKeys = localKeys,
                            vetoedKeys = taste.vetoedTracks,
                            config = config,
                        )
                        if (added) {
                            coOccurrenceHarvestedInSession = true
                            updatedBuffer = true
                        }
                    }
                }
                if (updatedBuffer) {
                    val now = clock.nowEpochMs()
                    val existingCache = candidateCache.read(config.remoteCandidateCacheTtlMs, now)
                    candidateCache.write(
                        (existingCache ?: com.streamify.brain.spi.CachedCandidatePool(
                            cachedAtEpochMs = now,
                            regionCode = lastRegionCode,
                        )).copy(
                            cachedAtEpochMs = now,
                            discoveryRingBuffer = discoveryRingBuffer.snapshot(now),
                        ),
                    )
                }
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    fun recordThumbnailColorimetry(trackKey: TrackKey, luma: Float, warmthSat: Float) {
        thumbnailColorimetryCacheState.update { current ->
            val next = LinkedHashMap(current)
            next.remove(trackKey)
            next[trackKey] = ThumbnailColorimetry(luma.coerceIn(0f, 1f), warmthSat.coerceIn(0f, 1f))
            while (next.size > AFFECT_FEATURE_CACHE_SIZE) {
                val eldest = next.keys.firstOrNull() ?: break
                next.remove(eldest)
            }
            next
        }
    }

    private fun affectContextKey(): String {
        val dayType = DayType.fromDayOfWeek(clock.localDayOfWeek())
        val route = AudioRouteClass.fromOutputRoute(activeOutputRoute ?: clock.outputRoute())
        return affectEngine.contextKey(dayType, clock.localHourOfDay(), route)
    }

    private fun nextRevision(): Long = revisionCounter.updateAndGet { it + 1L }

    private fun nextSignalId(prefix: String, nowMs: Long): String {
        val seq = signalSeq.updateAndGet { it + 1L }
        return "${prefix}_${nowMs}_$seq"
    }

    companion object {
        private const val MS_PER_DAY = 86_400_000L
        private const val WAL_CHANNEL_CAPACITY = 512
        private const val AFFECT_FEATURE_CACHE_SIZE = 512
        private const val EXAMINED_MIN_VISIBLE_FRACTION = 0.50f
        private const val EXAMINED_MIN_DWELL_MS = 600L
        private const val MAX_SEEN_DECISION_IDS = 2_048
    }
}
