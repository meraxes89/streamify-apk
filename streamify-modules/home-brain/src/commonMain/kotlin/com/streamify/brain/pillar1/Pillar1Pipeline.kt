package com.streamify.brain.pillar1

import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.ContextReadContract
import com.streamify.brain.api.DeviceFormFactor
import com.streamify.brain.api.InterpretedSignal
import com.streamify.brain.api.LinguisticDomain
import com.streamify.brain.api.LyricsSemanticClass
import com.streamify.brain.api.QuarantineTier
import com.streamify.brain.api.RouteTransitionKind
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SignalEnvelope
import com.streamify.brain.api.SkipSemanticClass
import com.streamify.brain.api.UserLinguisticProfile
import com.streamify.brain.api.UtilityScope
import com.streamify.brain.config.Pillar1Config
import com.streamify.brain.config.WeightPolicy
import kotlinx.serialization.Serializable
import kotlin.math.max

@Serializable
data class Pillar1PersistedState(
    val baselines: PersonalBaselineState = PersonalBaselineState(),
    val artistLanguageTable: ArtistLanguageTable = ArtistLanguageTable(),
    val userLinguisticProfile: UserLinguisticProfile = UserLinguisticProfile(),
    val sharedSpacePartitions: Map<AcousticSpace, ScopedAffinityPartition> = emptyMap(),
    val utilityScopePartitions: Map<UtilityScope, ScopedAffinityPartition> = emptyMap(),
    val socialCollisionBlocklist: List<SocialCollisionEntry> = emptyList(),
    val privateTrackStats: Map<String, PrivateTrackStats> = emptyMap(),
    val lyricsViewHistory: LyricsViewRingBuffer = LyricsViewRingBuffer(),
    val lastCursorSeq: Long = 0L,
    val lastEventEpochMs: Long = 0L,
    val clockSkewResets: Int = 0,
    val totalPlayIndex: Long = 0L,
) {
    companion object {
        const val MAX_PRIVATE_TRACK_STATS = 600
    }
}

data class Pillar1DiagnosticEntry(
    val seq: Long,
    val acousticSpace: AcousticSpace,
    val skipClass: SkipSemanticClass?,
    val lyricsClass: LyricsSemanticClass,
    val utilityScope: UtilityScope,
    val quarantineTier: QuarantineTier,
    val eudaimonicImmunity: Boolean,
    val domain: LinguisticDomain,
    val verbalLoad: Float,
    val privateWeight: Float,
    val scopedWeight: Float,
    val diagnosticsCode: String,
)

data class Pillar1DiagnosticsDump(
    val recentEvents: List<Pillar1DiagnosticEntry>,
    val clockSkewResets: Int,
    val stagingForceFlushes: Int,
    val socialBlocklistSize: Int,
    val artistLanguageTableSize: Int,
    val activeSpace: AcousticSpace,
    val activeUtilityScope: UtilityScope,
)

/**
 * Pure-KMP Pillar 1 orchestrator sitting between `SignalLogPort` and `TasteReducer`.
 * Never mutates `TasteModel` directly; produces [InterpretedSignal]s and updated
 * [Pillar1PersistedState] on session commit boundaries.
 */
class Pillar1Pipeline {
    private val stagingBuffer = ActiveSessionStagingBuffer()
    private val diagnosticRing = ArrayDeque<Pillar1DiagnosticEntry>(MAX_DIAG_RING)
    private val recentDomains = ArrayDeque<LinguisticDomain>(5)

    var activeSpace: AcousticSpace = AcousticSpace.PRIVATE_BUBBLE
        private set
    var activeUtilityScope: UtilityScope = UtilityScope.NONE
        private set
    var activeFormFactor: DeviceFormFactor = DeviceFormFactor.PHONE
        private set
    var sleepTimerActive: Boolean = false
        private set
    var preferredVocalShield: Boolean = false
        private set
    private val shieldedDomains = LinkedHashSet<LinguisticDomain>()
    private var stagingForceFlushes: Int = 0
    private var sessionStartEpochMs: Long = 0L
    private var lastSignalEpochMs: Long = 0L

    fun onDeviceEnvironmentUpdated(
        formFactor: DeviceFormFactor,
        deviceLocalesIso: List<String>,
        state: Pillar1PersistedState,
    ): Pillar1PersistedState {
        activeFormFactor = formFactor
        return state.copy(
            userLinguisticProfile = LinguisticDomainResolver.seedFromLocales(
                state.userLinguisticProfile,
                deviceLocalesIso,
            ),
        )
    }

    fun currentBaselinesSnapshot(state: Pillar1PersistedState): UserBaselineSnapshot =
        PersonalBaselineTracker.snapshot(state.baselines, activeFormFactor)

    fun onSleepTimerChanged(
        active: Boolean,
        state: Pillar1PersistedState,
        config: Pillar1Config = Pillar1Config(),
        weights: WeightPolicy = WeightPolicy(),
    ): Pair<Pillar1PersistedState, List<InterpretedSignal>> {
        sleepTimerActive = active
        return if (!active && !stagingBuffer.isEmpty()) {
            flushSession(state, config = config, weights = weights, isBootReplay = false)
        } else {
            state to emptyList()
        }
    }

    fun onAcousticSpaceChanged(
        currentSpace: AcousticSpace,
        state: Pillar1PersistedState,
        config: Pillar1Config = Pillar1Config(),
        weights: WeightPolicy = WeightPolicy(),
    ): Pair<Pillar1PersistedState, List<InterpretedSignal>> {
        val spaceChanged = activeSpace != currentSpace
        val flushed = if (spaceChanged && !stagingBuffer.isEmpty()) {
            flushSession(state, config = config, weights = weights, isBootReplay = false)
        } else {
            state to emptyList()
        }
        activeSpace = currentSpace
        preferredVocalShield = false
        shieldedDomains.clear()
        return flushed
    }

    fun onSessionBoundary(
        state: Pillar1PersistedState,
        config: Pillar1Config = Pillar1Config(),
        weights: WeightPolicy = WeightPolicy(),
    ): Pair<Pillar1PersistedState, List<InterpretedSignal>> =
        if (stagingBuffer.isEmpty()) {
            state to emptyList()
        } else {
            flushSession(state, config = config, weights = weights, isBootReplay = false)
        }

    /**
     * Stages an incoming playback/skip signal and returns any overflow-committed [InterpretedSignal]s.
     * Negative wall-clock jumps trigger a clean session boundary without corrupting durations.
     */
    fun stageSignal(
        envelope: SignalEnvelope,
        state: Pillar1PersistedState,
        config: Pillar1Config,
        weights: WeightPolicy,
    ): Pair<Pillar1PersistedState, List<InterpretedSignal>> {
        if (!config.enabled) return state to emptyList()
        val signal = envelope.signal
        if (signal !is Signal.Played && signal !is Signal.Skipped) {
            return state to emptyList()
        }

        var nextState = state
        val committed = ArrayList<InterpretedSignal>()

        // Clock-skew / session-gap boundary guard
        if (lastSignalEpochMs > 0L) {
            val rawDelta = signal.atEpochMs - lastSignalEpochMs
            if (rawDelta < 0L) {
                nextState = nextState.copy(clockSkewResets = nextState.clockSkewResets + 1)
                if (!stagingBuffer.isEmpty()) {
                    val (flushedState, batch) = flushSession(nextState, config = config, weights = weights, isBootReplay = false)
                    nextState = flushedState
                    committed.addAll(batch)
                }
                sessionStartEpochMs = signal.atEpochMs
            } else if (rawDelta > SESSION_GAP_MS && !stagingBuffer.isEmpty()) {
                val (flushedState, batch) = flushSession(nextState, config = config, weights = weights, isBootReplay = false)
                nextState = flushedState
                committed.addAll(batch)
                sessionStartEpochMs = signal.atEpochMs
            }
        } else {
            sessionStartEpochMs = signal.atEpochMs
        }
        lastSignalEpochMs = signal.atEpochMs

        val playbackCtx = when (signal) {
            is Signal.Played -> signal.playbackContext
            is Signal.Skipped -> signal.playbackContext
            else -> null
        }
        val legacyRoute = when (signal) {
            is Signal.Played -> signal.outputRoute
            is Signal.Skipped -> signal.outputRoute
            else -> com.streamify.brain.api.OutputRoute.UNKNOWN
        }
        val explicitSpace = playbackCtx?.acousticSpaceAtEnd
        val space = if (
            (explicitSpace == null || explicitSpace == AcousticSpace.UNKNOWN) &&
            legacyRoute == com.streamify.brain.api.OutputRoute.UNKNOWN &&
            activeSpace != AcousticSpace.UNKNOWN
        ) {
            activeSpace
        } else {
            AcousticSpaceIsolator.resolveSpace(
                explicitSpace = explicitSpace,
                legacyRoute = legacyRoute,
            )
        }
        activeSpace = space
        if (playbackCtx != null && playbackCtx.formFactor != DeviceFormFactor.UNKNOWN) {
            activeFormFactor = playbackCtx.formFactor
        }

        val surfaceFacts = when (signal) {
            is Signal.Played -> signal.surfaceFacts
            is Signal.Skipped -> signal.surfaceFacts
            else -> null
        }
        val artistIds = when (signal) {
            is Signal.Played -> signal.artistIds
            is Signal.Skipped -> signal.artistIds
            else -> emptyList()
        }

        val linguistic = if (config.enableLinguisticDomainModel) {
            LinguisticDomainResolver.resolve(
                surfaceFacts = surfaceFacts,
                artistIds = artistIds,
                artistTable = nextState.artistLanguageTable,
                sessionRecentDomains = recentDomains.toList(),
                userProfile = nextState.userLinguisticProfile,
            )
        } else {
            com.streamify.brain.api.TrackLinguisticDescriptor()
        }

        if (linguistic.domain != LinguisticDomain.INSTRUMENTAL &&
            linguistic.domain != LinguisticDomain.UNKNOWN
        ) {
            if (recentDomains.size >= 5) recentDomains.removeFirst()
            recentDomains.addLast(linguistic.domain)
            if (linguistic.domainConfidence >= 0.85f) {
                var table = nextState.artistLanguageTable
                for (aid in artistIds) {
                    table = table.record(aid.value, linguistic.domain, envelope.cursor)
                }
                nextState = nextState.copy(artistLanguageTable = table)
            }
        }

        val playedMs = when (signal) {
            is Signal.Played -> max(0L, signal.playedMs)
            is Signal.Skipped -> max(0L, signal.playedMs)
            else -> 0L
        }
        val seekBack = when (signal) {
            is Signal.Played -> signal.seekBackCount
            is Signal.Skipped -> signal.seekBackCount
            else -> 0
        }
        val lyricsOpen = when (signal) {
            is Signal.Played -> signal.lyricsInteraction?.openCount ?: if (signal.engagedLyrics) 1 else 0
            is Signal.Skipped -> signal.lyricsInteraction?.openCount ?: if (signal.engagedLyrics) 1 else 0
            else -> 0
        }
        val uiTouchRecent = playbackCtx?.msSinceLastUserUiTouch?.let { it <= 30_000L } ?: false
        val hasUi = seekBack > 0 || lyricsOpen > 0 || uiTouchRecent

        val stagedTrack = StagedSessionTrack(
            envelopeSeq = envelope.cursor,
            signal = signal,
            acousticSpace = space,
            trackLinguistic = linguistic,
            lyricsClass = LyricsSemanticClass.NONE,
            isSkip = signal is Signal.Skipped,
            hasUiInteraction = hasUi,
            playedMs = playedMs,
        )
        val overflow = stagingBuffer.add(stagedTrack)
        if (overflow.isNotEmpty()) {
            stagingForceFlushes++
            val (flushedState, batch) = classifyAndApplyBatch(
                batch = overflow,
                initialState = nextState,
                config = config,
                weights = weights,
            )
            nextState = flushedState
            committed.addAll(batch)
        }
        return nextState to committed
    }

    fun flushSession(
        state: Pillar1PersistedState,
        config: Pillar1Config = Pillar1Config(),
        weights: WeightPolicy = WeightPolicy(),
        isBootReplay: Boolean = false,
    ): Pair<Pillar1PersistedState, List<InterpretedSignal>> {
        val batch = stagingBuffer.drain()
        if (batch.isEmpty()) return state to emptyList()
        return classifyAndApplyBatch(batch, state, config, weights, isBootReplay)
    }

    fun reconcileOnBoot(
        tailEnvelopes: List<SignalEnvelope>,
        state: Pillar1PersistedState,
        config: Pillar1Config = Pillar1Config(),
        weights: WeightPolicy = WeightPolicy(),
    ): Pair<Pillar1PersistedState, List<InterpretedSignal>> {
        val uncommitted = tailEnvelopes.filter { it.cursor > state.lastCursorSeq }
        if (uncommitted.isEmpty()) return state to emptyList()
        var curState = state
        val allInterpreted = ArrayList<InterpretedSignal>(uncommitted.size)
        for (env in uncommitted) {
            val (s, batch) = stageSignal(env, curState, config, weights)
            curState = s
            allInterpreted.addAll(batch)
        }
        val (finalState, tailBatch) = flushSession(curState, config, weights, isBootReplay = true)
        allInterpreted.addAll(tailBatch)
        return finalState to allInterpreted
    }

    private fun classifyAndApplyBatch(
        batch: List<StagedSessionTrack>,
        initialState: Pillar1PersistedState,
        config: Pillar1Config,
        weights: WeightPolicy,
        @Suppress("UNUSED_PARAMETER") isBootReplay: Boolean = false,
    ): Pair<Pillar1PersistedState, List<InterpretedSignal>> {
        var state = initialState
        val utilityDecision = if (config.enableUtilityQuarantine) {
            UtilityQuarantineClassifier.classify(
                batch = batch,
                userLinguistic = state.userLinguisticProfile,
                privateBubbleKnownArtists = state.sharedSpacePartitions[AcousticSpace.PRIVATE_BUBBLE]?.artistWeights?.keys ?: emptySet(),
            )
        } else {
            SessionUtilityDecision(UtilityScope.NONE, QuarantineTier.NONE, 0f, 0f, 0f)
        }
        activeUtilityScope = utilityDecision.utilityScope
        val isQuarantined = utilityDecision.quarantineTier == QuarantineTier.HARD_QUARANTINE

        val interpretedList = ArrayList<InterpretedSignal>(batch.size)
        var sessionDurationMs = 0L

        for (item in batch) {
            sessionDurationMs += max(0L, item.playedMs)
            val baseline = PersonalBaselineTracker.snapshot(state.baselines, activeFormFactor)
            val s = item.signal
            val playIdx = state.totalPlayIndex + 1L
            state = state.copy(totalPlayIndex = playIdx)

            val disambig = when (s) {
                is Signal.Skipped -> if (config.enableSignalDisambiguation) {
                    val priorTrack = state.privateTrackStats[s.trackKey.value]
                    val priorPlays = (priorTrack?.privateBubblePlays ?: 0) + (priorTrack?.sharedCompletions ?: 0)
                    SignalDisambiguator.disambiguateSkip(
                        signal = s,
                        baseline = baseline,
                        isCognitiveShieldActive = activeUtilityScope == UtilityScope.FOCUS_WALLPAPER ||
                            preferredVocalShield,
                        trackPriorAffinity = priorPlays.toFloat().coerceAtMost(3.0f),
                        trackLifetimeCompletions = priorPlays,
                        isExplicitlySaved = s.savedOrQueued,
                        recentBurstCount72h = 0,
                        trackLinguistic = item.trackLinguistic,
                        userLinguistic = state.userLinguisticProfile,
                        acousticSpace = item.acousticSpace,
                        weights = weights,
                    )
                } else {
                    DisambiguationResult(SkipSemanticClass.GENUINE_AVERSION, LyricsSemanticClass.NONE, -0.7f, 0f, null)
                }
                is Signal.Played -> if (config.enableSignalDisambiguation) {
                    val priorViews = state.lyricsViewHistory.recentFor(s.trackKey.value, s.atEpochMs)
                    SignalDisambiguator.disambiguatePlay(
                        signal = s,
                        baseline = baseline,
                        trackLinguistic = item.trackLinguistic,
                        userLinguistic = state.userLinguisticProfile,
                        acousticSpace = item.acousticSpace,
                        priorLyricsViews = priorViews,
                        currentPlayIndex = playIdx,
                        weights = weights,
                    )
                } else {
                    DisambiguationResult(null, LyricsSemanticClass.NONE, 1.0f, 0f, null)
                }
                else -> continue
            }

            if (disambig.skipClass == SkipSemanticClass.VOCAL_ENTRY_SHIELD) {
                preferredVocalShield = true
                if (item.trackLinguistic.domain != LinguisticDomain.UNKNOWN) {
                    shieldedDomains.add(item.trackLinguistic.domain)
                }
            }

            val trackId = when (s) {
                is Signal.Played -> s.trackKey.value
                is Signal.Skipped -> s.trackKey.value
                else -> ""
            }
            val artistIds = when (s) {
                is Signal.Played -> s.artistIds.map { it.value }
                is Signal.Skipped -> s.artistIds.map { it.value }
                else -> emptyList()
            }
            val loopIndex = when (s) {
                is Signal.Played -> s.consecutiveSameTrackLoopIndex
                is Signal.Skipped -> s.consecutiveSameTrackLoopIndex
                else -> 0
            }
            val savedOrReplay = when (s) {
                is Signal.Played -> s.savedOrQueued || s.isExplicitReplay
                is Signal.Skipped -> s.savedOrQueued
                else -> false
            }

            if (disambig.skipClass == SkipSemanticClass.SOCIAL_MISMATCH) {
                state = state.copy(
                    socialCollisionBlocklist = AcousticSpaceIsolator.recordSocialMismatch(
                        state.socialCollisionBlocklist,
                        trackId,
                        item.acousticSpace,
                        s.atEpochMs,
                    ),
                )
            } else if (s is Signal.Played && (item.acousticSpace == AcousticSpace.SHARED_ROOM || item.acousticSpace == AcousticSpace.VEHICLE)) {
                state = state.copy(
                    socialCollisionBlocklist = AcousticSpaceIsolator.clearSocialMismatch(
                        state.socialCollisionBlocklist,
                        trackId,
                        item.acousticSpace,
                    ),
                )
            }

            val eudaimonic = utilityDecision.trackImmunity[item.envelopeSeq] == true ||
                disambig.lyricsClass == LyricsSemanticClass.DEEP_RESONANCE

            val leakage = if (config.enableAcousticSpaceIsolation) {
                AcousticSpaceIsolator.computeLeakageWeights(
                    rawWeight = disambig.baseTasteDelta,
                    acousticSpace = item.acousticSpace,
                    utilityScope = utilityDecision.utilityScope,
                    quarantineTier = utilityDecision.quarantineTier,
                    eudaimonicImmunity = eudaimonic,
                    loopIndex = loopIndex,
                    isAlreadyInPrivateOrSaved = savedOrReplay,
                )
            } else {
                IsolationWeights(disambig.baseTasteDelta, 0f, 0f, null, null)
            }

            if (leakage.sharedTargetSpace != null && leakage.sharedSpaceWeight != 0f) {
                val map = HashMap(state.sharedSpacePartitions)
                val existing = map[leakage.sharedTargetSpace] ?: ScopedAffinityPartition()
                map[leakage.sharedTargetSpace] = existing.addWeight(trackId, artistIds, leakage.sharedSpaceWeight)
                state = state.copy(sharedSpacePartitions = map)
            }
            if (leakage.utilityTargetScope != null && leakage.utilityScopeWeight != 0f) {
                val map = HashMap(state.utilityScopePartitions)
                val existing = map[leakage.utilityTargetScope] ?: ScopedAffinityPartition()
                map[leakage.utilityTargetScope] = existing.addWeight(trackId, artistIds, leakage.utilityScopeWeight)
                state = state.copy(utilityScopePartitions = map)
            }

            // Track privateOnly stats
            state = updatePrivateTrackStats(state, trackId, item.acousticSpace, s, disambig.lyricsClass)

            // Update lyrics history ring
            val lyricsDwell = when (s) {
                is Signal.Played -> s.lyricsInteraction?.totalDwellMs
                is Signal.Skipped -> s.lyricsInteraction?.totalDwellMs
                else -> null
            }
            if (lyricsDwell != null && lyricsDwell > 0L) {
                state = state.copy(
                    lyricsViewHistory = state.lyricsViewHistory.record(trackId, playIdx, lyricsDwell, s.atEpochMs),
                )
            }

            // Update personal baselines (self-contamination guard inside tracker)
            if (config.enablePersonalBaselines) {
                val durationMs = when (s) {
                    is Signal.Played -> s.durationMs
                    is Signal.Skipped -> s.durationMs
                    else -> 0L
                }
                val isSocialOrOffline = disambig.skipClass == SkipSemanticClass.SOCIAL_MISMATCH ||
                    disambig.skipClass == SkipSemanticClass.OFFLINE_INTERRUPTION
                val isOutro = disambig.skipClass == SkipSemanticClass.OUTRO_IMPATIENCE
                state = state.copy(
                    baselines = PersonalBaselineTracker.updateOnPlay(
                        state = state.baselines,
                        formFactor = activeFormFactor,
                        isQuarantined = isQuarantined,
                        isSkip = s is Signal.Skipped && !isOutro,
                        playedMs = item.playedMs,
                        durationMs = durationMs,
                        isOutroImpatience = isOutro,
                        isSocialOrOfflineSkip = isSocialOrOffline,
                        lyricsDwellMs = lyricsDwell,
                        isRepeat = loopIndex > 0,
                    ),
                )
            }

            // Update UserLinguisticProfile
            if (config.enableLinguisticDomainModel) {
                val isFocusCompleted = s is Signal.Played &&
                    utilityDecision.utilityScope == UtilityScope.FOCUS_WALLPAPER
                state = state.copy(
                    userLinguisticProfile = LinguisticDomainResolver.updateProfile(
                        profile = state.userLinguisticProfile,
                        domain = item.trackLinguistic.domain,
                        lyricsClass = disambig.lyricsClass,
                        skipClass = disambig.skipClass,
                        isFocusCompleted = isFocusCompleted,
                        localHourOfDay = s.localHourOfDay,
                    ),
                )
            }

            val diagCode = buildString {
                append(item.acousticSpace.name.take(4))
                append(':')
                append(disambig.skipClass?.name?.take(6) ?: "PLAY")
                append(':')
                append(utilityDecision.utilityScope.name.take(4))
            }

            val interpreted = InterpretedSignal(
                envelopeSeq = item.envelopeSeq,
                rawSignal = s,
                acousticSpace = item.acousticSpace,
                skipClass = disambig.skipClass,
                lyricsClass = disambig.lyricsClass,
                utilityScope = utilityDecision.utilityScope,
                quarantineTier = utilityDecision.quarantineTier,
                trackLinguistic = item.trackLinguistic,
                withinPersonSkipZ = disambig.withinPersonSkipZ,
                effectivePrivateTasteWeight = leakage.privateLeisureWeight,
                effectiveScopedWeight = if (leakage.utilityScopeWeight != 0f) {
                    leakage.utilityScopeWeight
                } else {
                    leakage.sharedSpaceWeight
                },
                eudaimonicImmunityApplied = eudaimonic,
                diagnosticsCode = diagCode,
                boredomHint = disambig.boredomHint,
                satiationExpansionHint = disambig.satiationExpansionHint,
            )
            interpretedList.add(interpreted)

            if (diagnosticRing.size >= MAX_DIAG_RING) diagnosticRing.removeFirst()
            diagnosticRing.addLast(
                Pillar1DiagnosticEntry(
                    seq = item.envelopeSeq,
                    acousticSpace = item.acousticSpace,
                    skipClass = disambig.skipClass,
                    lyricsClass = disambig.lyricsClass,
                    utilityScope = utilityDecision.utilityScope,
                    quarantineTier = utilityDecision.quarantineTier,
                    eudaimonicImmunity = eudaimonic,
                    domain = item.trackLinguistic.domain,
                    verbalLoad = item.trackLinguistic.estimatedVerbalLoad,
                    privateWeight = leakage.privateLeisureWeight,
                    scopedWeight = interpreted.effectiveScopedWeight,
                    diagnosticsCode = diagCode,
                ),
            )

            state = state.copy(
                lastCursorSeq = max(state.lastCursorSeq, item.envelopeSeq),
                lastEventEpochMs = max(state.lastEventEpochMs, s.atEpochMs),
            )
        }

        if (config.enablePersonalBaselines && sessionDurationMs > 0L) {
            state = state.copy(
                baselines = PersonalBaselineTracker.updateSessionDuration(
                    state.baselines,
                    activeFormFactor,
                    isQuarantined,
                    sessionDurationMs,
                ),
            )
        }

        return state to interpretedList
    }

    private fun updatePrivateTrackStats(
        state: Pillar1PersistedState,
        trackId: String,
        space: AcousticSpace,
        signal: Signal,
        lyricsClass: LyricsSemanticClass,
    ): Pillar1PersistedState {
        if (trackId.isBlank()) return state
        val map = LinkedHashMap<String, PrivateTrackStats>(state.privateTrackStats.size + 1)
        map.putAll(state.privateTrackStats)
        val prev = map.remove(trackId) ?: PrivateTrackStats()
        val isNocturnal = signal.localHourOfDay in 22..23 || signal.localHourOfDay in 0..5
        val updated = when {
            space == AcousticSpace.PRIVATE_BUBBLE && signal is Signal.Played -> prev.copy(
                privateBubblePlays = prev.privateBubblePlays + 1,
                nocturnalPlays = prev.nocturnalPlays + if (isNocturnal) 1 else 0,
                highDwellOrSolitary = prev.highDwellOrSolitary ||
                    lyricsClass == LyricsSemanticClass.DEEP_RESONANCE,
            )
            (space == AcousticSpace.SHARED_ROOM || space == AcousticSpace.VEHICLE) && signal is Signal.Played ->
                prev.copy(sharedCompletions = prev.sharedCompletions + 1)
            else -> prev
        }
        map[trackId] = updated
        while (map.size > Pillar1PersistedState.MAX_PRIVATE_TRACK_STATS) {
            val oldest = map.keys.firstOrNull() ?: break
            map.remove(oldest)
        }
        return state.copy(privateTrackStats = map)
    }

    fun currentReadContract(
        state: Pillar1PersistedState,
        nowEpochMs: Long,
    ): ContextReadContract {
        val coherence = if (recentDomains.size >= 3) {
            recentDomains.groupingBy { it }.eachCount().maxByOrNull { it.value }
                ?.takeIf { it.value >= 3 }?.key
        } else {
            null
        }
        return AcousticSpaceIsolator.buildReadContract(
            activeSpace = activeSpace,
            activeUtilityScope = activeUtilityScope,
            blocklist = state.socialCollisionBlocklist,
            privateTrackStats = state.privateTrackStats,
            preferredVocalShield = preferredVocalShield,
            shieldedDomains = shieldedDomains.toSet(),
            activeLinguisticCoherence = coherence,
            nowEpochMs = nowEpochMs,
        )
    }

    fun dumpDiagnostics(state: Pillar1PersistedState): Pillar1DiagnosticsDump = Pillar1DiagnosticsDump(
        recentEvents = diagnosticRing.toList(),
        clockSkewResets = state.clockSkewResets,
        stagingForceFlushes = stagingForceFlushes,
        socialBlocklistSize = state.socialCollisionBlocklist.size,
        artistLanguageTableSize = state.artistLanguageTable.entries.size,
        activeSpace = activeSpace,
        activeUtilityScope = activeUtilityScope,
    )

    companion object {
        private const val MAX_DIAG_RING = 50
        private const val SESSION_GAP_MS = 35L * 60_000L
    }
}
