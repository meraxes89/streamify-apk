package com.streamify.brain.affect

import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.AudioRouteClass
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.DayType
import com.streamify.brain.api.ExposureLifecycleState
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.InterpretedSignal
import com.streamify.brain.api.Pillar2DecisionContext
import com.streamify.brain.api.QuarantineTier
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.Reason
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SituationalMode
import com.streamify.brain.api.SkipSemanticClass
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.UtilityScope
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.spi.AffectStorePort
import com.streamify.brain.taste.SessionContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Facade for the affect layer (upgraded for Pillar 3).
 *
 * Enforces the `isPrivateSession == true` hard stop on line 1 of all read/update/eval/persist
 * methods, separates hard safety invariants (`MemoryMuteRegistry`, `MeamSafetyGate`,
 * `RuminationLockInDetector`) from shadow-gated `psychologyWeight`, and tracks counterfactual
 * regret via [AffectShadowEvaluator].
 */
internal class AffectEngine(
    private val configProvider: () -> HomeBrainConfig,
    private val nowProvider: () -> Long,
    private val store: AffectStorePort? = null,
) {
    private val mutex = Mutex()
    private var loaded = false
    private var dirty = false
    private var signalsSincePersist = 0
    private var totalSignals = 0L
    private var currentContextKey = "WEEKDAY|0|UNKNOWN"
    private var currentGoal = RegulationGoal.COMFORT

    private val likingWanting = LikingWantingStore()
    private val goals = GoalPosteriorEngine(
        priorAlpha = configProvider().affect.goalPriorAlpha,
        minPosterior = configProvider().affect.minPosteriorProb,
    )
    private val sessions = SessionAppraiser(
        idleGapMs = configProvider().affect.sessionIdleGapMinutes * 60_000L,
        maxHistory = configProvider().affect.maxSessionHistory,
    )
    private val iso = IsoTrajectoryController()
    private val trajectoryController = RegulationTrajectoryController()
    private val ruminationDetector = RuminationLockInDetector()
    private val memoryMuteRegistry = MemoryMuteRegistry()
    private val meamGate = MeamSafetyGate(memoryMuteRegistry)
    private val griefDetector = GriefSpaceDetector()
    private val shadowEvaluator = AffectShadowEvaluator()

    private var lastAcousticSpace: AcousticSpace = AcousticSpace.PRIVATE_BUBBLE
    private var lastUtilityScope: UtilityScope = UtilityScope.NONE
    private var lastRuminationAssessment: RuminationAssessment = RuminationAssessment()
    private var lastValenceTier: ValenceAvailabilityTier = ValenceAvailabilityTier.METADATA_ABSENT
    private var lastPillar2Context: Pillar2DecisionContext? = null
    private var lastFeatures: AudioFeatures? = null
    private var activeSessionLockIds = LinkedHashSet<String>()
    private var lastAutoMeamPlayedTrackId: String? = null

    suspend fun ensureLoaded() {
        if (loaded) return
        mutex.withLock {
            if (loaded) return
            val persisted = store?.read()
            if (persisted != null) {
                likingWanting.load(persisted.entities)
                goals.load(persisted.goalEvidence)
                sessions.load(persisted.sessionHistory)
                iso.load(
                    accepted = persisted.isoProbeAccepted,
                    rejected = persisted.isoProbeRejected,
                    catharsisConfirmed = persisted.catharsisChoiceConfirmed,
                )
                trajectoryController.load(persisted.trajectoryDirichlet)
                memoryMuteRegistry.load(persisted.memoryMutes)
                meamGate.loadQuarantines(persisted.softMemoryQuarantines)
                meamGate.loadSelfPacedClusters(persisted.selfPacedClusters)
                shadowEvaluator.load(
                    persisted = persisted.shadowStats,
                    breakerTripped = persisted.circuitBreakerTripped,
                    breakerReason = persisted.circuitBreakerReason,
                )
                totalSignals = persisted.totalSignals
            }
            loaded = true
        }
    }

    /**
     * Ingests one signal. Private-session signals are a hard stop: nothing is read, updated or
     * written for them.
     */
    suspend fun ingest(
        signal: Signal,
        features: AudioFeatures?,
        contextKey: String,
        sessionContext: SessionContext?,
        interpreted: InterpretedSignal? = null,
        pillar2Context: Pillar2DecisionContext? = null,
        skipLatencyP25Ms: Long = 10_000L,
    ) {
        if (isPrivate(signal)) return
        ensureLoaded()
        currentContextKey = contextKey
        val now = signal.atEpochMs
        val config = configProvider()
        lastPillar2Context = pillar2Context
        if (features != null) {
            lastFeatures = features
            lastValenceTier = ruminationDetector.availabilityTier(features)
        }
        val skipClass = interpreted?.skipClass
        val quarantineTier = interpreted?.quarantineTier ?: QuarantineTier.NONE
        val acousticSpace = interpreted?.acousticSpace ?: AcousticSpace.PRIVATE_BUBBLE
        val utilityScope = interpreted?.utilityScope ?: UtilityScope.NONE
        lastAcousticSpace = acousticSpace
        lastUtilityScope = utilityScope

        val trackKey = trackKeyOf(signal)
        val priorEntity = if (trackKey != null) likingWanting.effective(trackKey, now) else null
        val isAmbushSkip = trackKey != null &&
            priorEntity != null &&
            priorEntity.lifetimeLiking >= 0.75 &&
            signal is Signal.Skipped &&
            signal.initiationSource == InitiationSource.AUTOPLAY &&
            signal.playedMs < maxOf(6_000L, skipLatencyP25Ms) &&
            skipClass != SkipSemanticClass.SOCIAL_MISMATCH

        val clusterKey = when (signal) {
            is Signal.Played -> signal.albumId?.let { "alb_$it" }
                ?: signal.artistIds.firstOrNull()?.let { "art_${it.value}" }
            is Signal.Skipped -> signal.artistIds.firstOrNull()?.let { "art_${it.value}" }
            else -> null
        } ?: trackKey?.let { "cluster_${it.value}" }
        if (isAmbushSkip && trackKey != null) {
            griefDetector.recordAmbushSkip(clusterKey, trackKey.value, now, meamGate)
        } else {
            when (signal) {
                is Signal.Played -> {
                    likingWanting.recordPlayed(signal, now, config.affect)
                    if (signal.playedMs >= 150_000L) {
                        griefDetector.recordHeavyPlay(clusterKey, signal.trackKey.value, now)
                    }
                    if (signal.initiationSource == InitiationSource.AUTOPLAY &&
                        (priorEntity?.lifetimeLiking ?: 0.0) >= 0.75
                    ) {
                        lastAutoMeamPlayedTrackId = signal.trackKey.value
                        meamGate.recordAutoMeamPlayed(now)
                    }
                }
                is Signal.Skipped -> likingWanting.recordSkipped(signal, now)
                is Signal.QueuePromoted -> likingWanting.recordWanting(signal.trackKey, 0.30, now)
                is Signal.QueueEvicted -> likingWanting.recordWanting(signal.trackKey, -0.10, now)
                is Signal.Liked -> likingWanting.recordLiked(signal.trackKey, signal.isLiked, now)
                is Signal.PlaylistAdded -> likingWanting.recordWanting(signal.trackKey, 0.30, now)
                is Signal.PlaylistRemoved -> likingWanting.recordWanting(signal.trackKey, -0.30, now)
                else -> Unit
            }
        }

        val entity = if (trackKey != null) likingWanting.effective(trackKey, now) else null
        currentGoal = goals.observe(
            signal = signal,
            features = features,
            familiarity = entity?.longTermFamiliarity ?: 0.0,
            sessionMode = sessionContext?.modeDistribution,
            contextKey = contextKey,
            situationalModes = pillar2Context?.modeDistribution,
        )
        val posterior = goals.posterior(contextKey, goals.catharsisAllowed())
        if (posterior.confidence > 0.0) currentGoal = posterior.dominant()

        if (signal is Signal.Played || signal is Signal.Skipped) {
            if (trackKey != null) {
                activeSessionLockIds.add(trackKey.value)
                while (activeSessionLockIds.size > 12) {
                    val eldest = activeSessionLockIds.firstOrNull() ?: break
                    activeSessionLockIds.remove(eldest)
                }
                val verbalLoad = interpreted?.trackLinguistic?.estimatedVerbalLoad ?: 0.45f
                val isAbrupt = signal is Signal.Skipped && skipClass == SkipSemanticClass.GENUINE_AVERSION
                ruminationDetector.record(
                    RuminationTrackSample(
                        trackId = trackKey.value,
                        artistId = when (signal) {
                            is Signal.Played -> signal.artistIds.firstOrNull()?.value ?: ""
                            is Signal.Skipped -> signal.artistIds.firstOrNull()?.value ?: ""
                            else -> ""
                        },
                        verbalLoad = verbalLoad,
                        valence = features?.valence,
                        affectiveConfidence = features?.affectiveConfidence ?: 0.3f,
                        atEpochMs = now,
                        isAbruptSkipOrRestart = isAbrupt,
                    ),
                )
            }

            val reward = when (signal) {
                is Signal.Played -> {
                    val ratio = ratio(signal.playedMs, signal.durationMs)
                    ((entity?.liking ?: 0.0).coerceAtLeast(0.0) * (0.5 + 0.5 * ratio)).coerceIn(0.0, 1.0)
                }
                else -> 0.0
            }
            val closed = sessions.ingest(
                signal = signal,
                goal = currentGoal,
                reward = reward,
                nowEpochMs = now,
                skipClass = skipClass,
                quarantineTier = quarantineTier,
            )
            if (closed != null) {
                iso.onSessionClosed()
                trajectoryController.onSessionReset()
                ruminationDetector.clear()
                activeSessionLockIds.clear()
                shadowEvaluator.recordSessionClosed(
                    isPrivateSession = false,
                    isHardQuarantined = quarantineTier == QuarantineTier.HARD_QUARANTINE,
                    probeTriggeredStorm = closed.endedInSkipStorm,
                    nowEpochMs = now,
                )
            }

            lastRuminationAssessment = ruminationDetector.assess(
                acousticSpace = acousticSpace,
                utilityScope = utilityScope,
                modes = pillar2Context?.modeDistribution,
                localHourOfDay = signal.localHourOfDay,
                nowEpochMs = now,
                stormCount = sessions.currentStormCount(),
                enableCeiling = config.affect.enableRuminationSafetyCeiling,
            )
            if (lastRuminationAssessment.tier == RuminationTier.PROTECTIVE_CEILING) {
                sessions.markProtectiveCeiling(now)
            }

            trajectoryController.onSignal(
                signal = signal,
                goal = currentGoal,
                situationalModes = pillar2Context?.modeDistribution,
                energy = features?.energy?.toDouble(),
                skipClass = skipClass,
                ruminationRisk = lastRuminationAssessment.risk,
            )

            iso.onSignal(
                signal = signal,
                valence = features?.valence?.toDouble(),
                valenceConfident = (features?.affectiveConfidence ?: 0f) >= GoalPosteriorEngine.CATHARSIS_MIN_CONFIDENCE,
                contextKey = contextKey,
                goals = goals,
            )

            if (trackKey != null) {
                val isPositive = signal is Signal.Played && ratio(signal.playedMs, signal.durationMs) >= 0.72
                val isRegret = isAmbushSkip || skipClass == SkipSemanticClass.GENUINE_AVERSION ||
                    skipClass == SkipSemanticClass.WRONG_MOMENT_FAVORITE
                shadowEvaluator.recordOutcome(
                    trackId = trackKey.value,
                    isPositiveCompletion = isPositive,
                    isRegretSkip = isRegret,
                    isMeamAmbush = isAmbushSkip,
                    skipClass = skipClass,
                    nowEpochMs = now,
                    liveWeightActive = shadowEvaluator.effectiveWeight(config.affect.psychologyWeight.toFloat()) > 0.0f,
                )
            }
        }

        totalSignals++
        dirty = true
        signalsSincePersist++
        maybePersist()
    }

    /** Instantaneous, artist-neutral user memory mute (works even during private mode). */
    suspend fun muteMemory(scope: MemoryMuteScope, nowEpochMs: Long = nowProvider()): MemoryMuteEntry {
        ensureLoaded()
        val entry = memoryMuteRegistry.mute(scope, nowEpochMs)
        dirty = true
        maybePersist(force = true)
        return entry
    }

    suspend fun unmuteMemory(id: String): Boolean {
        ensureLoaded()
        val removed = memoryMuteRegistry.unmute(id)
        if (removed) {
            dirty = true
            maybePersist(force = true)
        }
        return removed
    }

    fun isMemoryMuted(trackId: String, albumId: String? = null): Boolean =
        memoryMuteRegistry.isMuted(trackId, albumId)

    fun mutedTrackIdsSnapshot(): Set<String> =
        memoryMuteRegistry.toPersisted()
            .flatMap { e ->
                when (val s = e.scope) {
                    is MemoryMuteScope.Track -> listOf(s.trackId)
                    is MemoryMuteScope.Album -> emptyList()
                    is MemoryMuteScope.TrackWithEpisodicNeighbors -> listOf(s.trackId) + s.coPlayTrackIds.take(5)
                }
            }.toHashSet()

    fun mutedAlbumIdsSnapshot(): Set<String> =
        memoryMuteRegistry.toPersisted()
            .mapNotNull { (it.scope as? MemoryMuteScope.Album)?.albumId }
            .toHashSet()

    fun meamResurfacingMultiplier(
        trackId: String,
        albumId: String? = null,
        clusterKey: String? = null,
        isPrivateOnlyTrack: Boolean = false,
        nowEpochMs: Long = nowProvider(),
        localHourOfDay: Int = 14,
        acousticSpace: AcousticSpace = lastAcousticSpace,
        pillar2Context: Pillar2DecisionContext? = lastPillar2Context,
    ): Float {
        val config = configProvider()
        val domMode = pillar2Context?.modeDistribution?.dominantMode
        val explicitNostalgia = domMode == SituationalMode.AUTOBIOGRAPHICAL_TIME_TRAVEL
        val lastAppraisal = (sessions.lastAppraisal()?.peakEndScore ?: 0.80).toFloat()
        return meamGate.resurfacingMultiplier(
            trackId = trackId,
            albumId = albumId,
            clusterKey = clusterKey,
            isPrivateOnlyTrack = isPrivateOnlyTrack,
            nowEpochMs = nowEpochMs,
            localHourOfDay = localHourOfDay,
            acousticSpace = acousticSpace,
            dominantMode = domMode,
            userExplicitlyInitiatedNostalgia = explicitNostalgia,
            ruminationTier = lastRuminationAssessment.tier,
            lastSessionAppraisal = lastAppraisal,
            stormCount = sessions.currentStormCount(),
            safetyGuardrailsEnabled = config.affect.enableSafetyGuardrails,
        )
    }

    suspend fun maybePersist(force: Boolean = false) {
        val config = configProvider()
        val target = store ?: return
        if (!dirty) return
        if (!force && signalsSincePersist < config.affect.persistEveryNSignals) return
        mutex.withLock {
            if (!dirty) return
            target.write(snapshot())
            dirty = false
            signalsSincePersist = 0
        }
    }

    suspend fun flush() {
        ensureLoaded()
        val now = nowProvider()
        val closed = sessions.flush(now)
        if (closed != null) {
            iso.onSessionClosed()
            trajectoryController.onSessionReset()
            ruminationDetector.clear()
            activeSessionLockIds.clear()
        }
        maybePersist(force = true)
    }

    fun scoringView(
        nowEpochMs: Long,
        contextKey: String,
        isPrivateSession: Boolean = false,
        localHourOfDay: Int = 14,
    ): AffectScoringView? {
        if (isPrivateSession) return null
        val config = configProvider()
        if (!config.affect.enabled) return null
        currentContextKey = contextKey
        lastScoredHourOfDay = localHourOfDay
        val effWeight = shadowEvaluator.effectiveWeight(config.affect.psychologyWeight.toFloat()).toDouble()
        return AffectScoringView(this, effWeight, nowEpochMs)
    }

    private var lastScoredHourOfDay: Int = 14

    fun psychologyScore(
        item: CandidateItem,
        shortTermSatiation: Double,
        nowEpochMs: Long,
    ): Double {
        if (memoryMuteRegistry.isMuted(item.trackKey.value, item.albumId)) {
            shadowEvaluator.recordSafetyViolation("muted_track_reached_scoring")
            return -1.0
        }
        val config = configProvider()
        val entity = likingWanting.effective(item.trackKey, nowEpochMs)
        val posterior = goals.posterior(currentContextKey, goals.catharsisAllowed())
        val goal = posterior.dominant()
        val nostalgia = likingWanting.nostalgiaBoost(item.trackKey, nowEpochMs, config.affect.nostalgiaMinDays)
        val clusterKey = item.albumId?.let { "alb_$it" } ?: item.artistIds.firstOrNull()?.let { "art_${it.value}" }
        val meamMult = meamResurfacingMultiplier(
            trackId = item.trackKey.value,
            albumId = item.albumId,
            clusterKey = clusterKey,
            nowEpochMs = nowEpochMs,
            localHourOfDay = lastScoredHourOfDay,
        ).toDouble()
        val utility = OptimalArousalUtility.utility(
            longTermFamiliarity = entity.longTermFamiliarity,
            shortTermSatiation = shortTermSatiation,
            goal = goal,
            nostalgiaBoost = nostalgia,
            meamResurfacingMultiplier = meamMult,
        )
        val goalMatch = goals.goalMatch(item.audioFeatures, goal)
        val quadrant = when {
            entity.wanting > 0.5 && entity.liking > 0.5 -> 1.0
            entity.wanting > 0.5 && entity.liking <= 0.5 ->
                -config.affect.cravingDampening * (entity.wanting - entity.liking)
            entity.liking > 0.5 && entity.wanting <= 0.5 -> 1.0
            nostalgia > 0.5 && meamMult > 0.0 -> 1.0
            else -> 0.0
        }
        val openingTrustRepair = if (
            entity.liking > 0.5 && entity.wanting < 0.5 &&
            !meamGate.isSoftQuarantined(item.trackKey.value, nowEpochMs)
        ) {
            sessions.openingSafeHarborBoost(nowEpochMs)
        } else {
            0.0
        }
        val raw = 0.4 * quadrant + 0.3 * goalMatch + 0.3 * utility + openingTrustRepair
        if (!raw.isFinite()) {
            shadowEvaluator.recordSafetyViolation("nan_utility")
            return 0.0
        }
        return raw.coerceIn(-1.0, 1.0)
    }

    fun psychologyReason(trackKey: TrackKey, nowEpochMs: Long): Reason {
        val config = configProvider()
        val entity = likingWanting.effective(trackKey, nowEpochMs)
        val nostalgia = likingWanting.nostalgiaBoost(trackKey, nowEpochMs, config.affect.nostalgiaMinDays)
        return when {
            nostalgia > 0.5 -> Reason.Rediscover
            currentGoal == RegulationGoal.FOCUS -> Reason.SteadyFlow
            currentGoal == RegulationGoal.EXPLORE -> Reason.FreshPicks
            currentGoal == RegulationGoal.CATHARSIS -> Reason.DeepSlowBurn
            currentGoal == RegulationGoal.SOLACE_CALM -> Reason.SteadyFlow
            currentGoal == RegulationGoal.HERITAGE_REFLECT -> Reason.Rediscover
            currentGoal == RegulationGoal.ENERGIZE -> Reason.Energize
            entity.liking > 0.5 && entity.wanting <= 0.5 -> Reason.EasyFavorite
            else -> Reason.RecommendedForYou
        }
    }

    fun antiRumination(
        items: List<RankedTrackItem>,
        nowEpochMs: Long,
        isPrivateSession: Boolean = false,
    ): List<RankedTrackItem> {
        // Remove explicitly muted tracks regardless of private mode or ranking flags
        val unmuted = items.filterNot { memoryMuteRegistry.isMuted(it.candidate.trackKey.value, it.candidate.albumId) }
        if (isPrivateSession) return unmuted
        val config = configProvider()
        if (!config.affect.moodAwareRankingEnabled) return unmuted

        val rumTier = lastRuminationAssessment.tier
        if (config.affect.enableRuminationSafetyCeiling && rumTier != RuminationTier.NONE) {
            val lateralExits = computeLateralExitIds(unmuted, nowEpochMs)
            if (lateralExits.isNotEmpty()) {
                trajectoryController.markProbeOffered(lateralExits)
            }
            return AntiRuminationFilter.applyPillar3(
                items = unmuted,
                tier = rumTier,
                lockingTrackIds = activeSessionLockIds,
                lateralExitTrackIds = lateralExits,
                sessionEnergy = lastFeatures?.energy,
                sessionBpm = lastFeatures?.bpm?.toFloat(),
            )
        }

        val posterior = goals.posterior(currentContextKey, goals.catharsisAllowed())
        if (!iso.antiRuminationActive(posterior.dominant())) return unmuted
        return AntiRuminationFilter.apply(
            items = unmuted,
            maxLowValenceShare = config.affect.antiRuminationMaxLowValenceShare,
            lowValenceThreshold = config.affect.lowValenceThreshold,
            minAffectiveConfidence = config.affect.minAffectiveConfidence.toFloat(),
        )
    }

    fun recordShadowPass(
        baseRanked: List<RankedTrackItem>,
        nowEpochMs: Long,
        isPrivateSession: Boolean,
    ) {
        if (isPrivateSession || baseRanked.isEmpty()) return
        val utilities = HashMap<String, Double>(baseRanked.size)
        val suppressed = HashSet<String>()
        for (item in baseRanked) {
            val id = item.candidate.trackKey.value
            val satiation = if (id in (lastPillar2Context?.satiatingTrackIds ?: emptySet())) 1.0 else 0.0
            utilities[id] = psychologyScore(item.candidate, satiation, nowEpochMs)
            val clusterKey = item.candidate.albumId?.let { "alb_$it" }
                ?: item.candidate.artistIds.firstOrNull()?.let { "art_${it.value}" }
            if (meamResurfacingMultiplier(id, item.candidate.albumId, clusterKey = clusterKey, nowEpochMs = nowEpochMs, localHourOfDay = lastScoredHourOfDay) == 0.0f) {
                suppressed.add(id)
            }
        }
        val lateral = computeLateralExitIds(baseRanked, nowEpochMs)
        shadowEvaluator.recordEvaluationPass(
            baseRanked = baseRanked,
            affectUtilities = utilities,
            lateralExitTrackIds = lateral,
            meamSuppressedTrackIds = suppressed,
            nowEpochMs = nowEpochMs,
            isPrivateSession = false,
        )
    }

    fun pillar3AffectHooks(nowEpochMs: Long = nowProvider()): Pillar3AffectHooks {
        val config = configProvider()
        if (!config.affect.enablePillar3AffectHooks) return Pillar3AffectHooks()
        val safeHarborIds = likingWanting.safeHarbors(nowEpochMs, 12)
            .filter {
                !memoryMuteRegistry.isMuted(it.trackKey.value) &&
                    !meamGate.isSoftQuarantined(it.trackKey.value, nowEpochMs)
            }
            .mapTo(HashSet()) { it.trackKey.value }
        return Pillar3AffectHooks(
            openingSafeHarborActive = sessions.openingSafeHarborBoost(nowEpochMs) > 0.0,
            activeTrajectory = trajectoryController.trajectory,
            trajectoryPhase = trajectoryController.phase,
            ruminationTier = lastRuminationAssessment.tier,
            lateralExitTrackIdsAvailable = safeHarborIds,
            recentMeamAmbushTrackId = meamGate.recentMeamAmbushTrackId,
            selfPacedClusterActive = meamGate.hasActiveSelfPacedClusters(nowEpochMs),
        )
    }

    fun adminSnapshot(nowEpochMs: Long = nowProvider()): AffectAdminSnapshot {
        val config = configProvider()
        val configured = config.affect.psychologyWeight.toFloat()
        return AffectAdminSnapshot(
            configuredPsychologyWeight = configured,
            effectivePsychologyWeight = shadowEvaluator.effectiveWeight(configured),
            promotionStage = shadowEvaluator.toPersistedStats().promotionStage,
            circuitBreakerReason = shadowEvaluator.circuitBreakerReason(),
            eligibleSessionsObserved = shadowEvaluator.toPersistedStats().eligibleSessionsObserved,
            matchedShadowOutcomes = shadowEvaluator.toPersistedStats().matchedShadowOutcomes,
            baseRegretRate = shadowEvaluator.baseRegretRate(),
            shadowRegretRate = shadowEvaluator.shadowRegretRate(),
            shadowPositiveLift = shadowEvaluator.shadowPositiveLift(),
            lateralExitAcceptRate = shadowEvaluator.lateralExitAcceptRate(),
            activeTrajectory = trajectoryController.trajectory,
            trajectoryPhase = trajectoryController.phase,
            ruminationTier = lastRuminationAssessment.tier,
            ruminationRisk = lastRuminationAssessment.risk,
            valenceAvailabilityTier = lastValenceTier,
            lastSessionAppraisal = (sessions.lastAppraisal()?.peakEndScore ?: 0.0).toFloat(),
            openingSafeHarborActive = sessions.openingSafeHarborBoost(nowEpochMs) > 0.0,
            explicitMemoryMuteCount = memoryMuteRegistry.count(),
            softMemoryQuarantineCount = meamGate.softQuarantineCount(nowEpochMs),
            postMeamCooldownRemainingSec = meamGate.postMeamCooldownRemainingSec(nowEpochMs),
            safetyInvariantViolations = shadowEvaluator.safetyViolationCount(),
            p95AffectLatencyMs = 0.0f,
        )
    }

    fun resetCircuitBreaker() = shadowEvaluator.resetCircuitBreaker()
    fun clearShadowLedger() = shadowEvaluator.clearLedger()

    fun diagnostics(nowEpochMs: Long): AffectDiagnosticsSnapshot {
        val config = configProvider()
        val posterior = goals.posterior(currentContextKey, goals.catharsisAllowed())
        return AffectDiagnosticsSnapshot(
            goalPosterior = posterior,
            psychologyWeight = config.affect.psychologyWeight,
            moodAwareRankingEnabled = config.affect.moodAwareRankingEnabled,
            cravingTraps = likingWanting.cravingTraps(nowEpochMs, limit = 5),
            safeHarbors = likingWanting.safeHarbors(nowEpochMs, limit = 5),
            dormantNostalgiaCount = likingWanting.dormantNostalgiaCount(nowEpochMs, config.affect.nostalgiaMinDays),
            lastSession = sessions.lastAppraisal(),
            isoPhase = iso.phase(),
            antiRuminationActive = lastRuminationAssessment.tier != RuminationTier.NONE ||
                iso.antiRuminationActive(posterior.dominant()),
        )
    }

    fun currentGoal(): RegulationGoal = currentGoal

    fun contextKey(
        dayType: DayType,
        hourOfDay: Int,
        route: AudioRouteClass,
    ): String = goals.contextKey(dayType, hourOfDay, route)

    fun trim() {
        likingWanting.trim(configProvider().affect.entityCap.coerceAtMost(LikingWantingStore.MAX_ENTITIES))
    }

    private fun computeLateralExitIds(
        items: List<RankedTrackItem>,
        nowEpochMs: Long,
    ): Set<String> {
        val exits = HashSet<String>()
        for (item in items) {
            val id = item.candidate.trackKey.value
            if (id in activeSessionLockIds) continue
            if (memoryMuteRegistry.isMuted(id, item.candidate.albumId)) continue
            if (meamGate.isSoftQuarantined(id, nowEpochMs)) continue
            val isSafeHarbor = likingWanting.isVerifiedSafeHarbor(
                trackKey = item.candidate.trackKey,
                nowEpochMs = nowEpochMs,
                lifecycleState = if (id in (lastPillar2Context?.eudaimonicAnchorIds ?: emptySet())) {
                    ExposureLifecycleState.EUDAIMONIC_ANCHOR
                } else {
                    null
                },
                isMuted = false,
                isSoftQuarantined = false,
            )
            val v = item.candidate.audioFeatures?.valence
            val nonBleak = v == null || v >= 0.40f
            if (isSafeHarbor && nonBleak) {
                exits.add(id)
            }
        }
        return exits
    }

    private fun snapshot(): PersistedAffectState = PersistedAffectState(
        version = 2,
        entities = likingWanting.toPersisted(),
        goalEvidence = goals.toPersisted(),
        sessionHistory = sessions.toPersisted(),
        isoProbeAccepted = iso.toPersistedAccepted(),
        isoProbeRejected = iso.toPersistedRejected(),
        catharsisChoiceConfirmed = iso.toPersistedCatharsisChoice(),
        totalSignals = totalSignals,
        trajectoryDirichlet = trajectoryController.toPersistedDirichlet(),
        memoryMutes = memoryMuteRegistry.toPersisted(),
        softMemoryQuarantines = meamGate.toPersistedQuarantines(),
        selfPacedClusters = meamGate.toPersistedSelfPacedClusters(),
        shadowStats = shadowEvaluator.toPersistedStats(),
        circuitBreakerTripped = shadowEvaluator.isCircuitBroken(),
        circuitBreakerReason = shadowEvaluator.circuitBreakerReason(),
    )

    private fun isPrivate(signal: Signal): Boolean = when (signal) {
        is Signal.Played -> signal.isPrivateSession
        is Signal.Skipped -> signal.isPrivateSession
        else -> false
    }

    private fun trackKeyOf(signal: Signal): TrackKey? = when (signal) {
        is Signal.Played -> signal.trackKey
        is Signal.Skipped -> signal.trackKey
        is Signal.QueuePromoted -> signal.trackKey
        is Signal.QueueEvicted -> signal.trackKey
        is Signal.Liked -> signal.trackKey
        is Signal.PlaylistAdded -> signal.trackKey
        is Signal.PlaylistRemoved -> signal.trackKey
        else -> null
    }

    private fun ratio(playedMs: Long, durationMs: Long): Double =
        if (durationMs > 0L) (playedMs.toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.5) else 0.0
}
