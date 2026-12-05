package com.streamify.brain.affect

import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.AudioRouteClass
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.DayType
import com.streamify.brain.api.Reason
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.Signal
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.spi.AffectStorePort
import com.streamify.brain.taste.SessionContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Facade for the affect layer. Owns hedonic memory, the goal posterior, session appraisal and
 * the Iso trajectory; exposes a narrow scoring view and diagnostics. All behaviour is gated by
 * [HomeBrainConfig.affect] and defaults to shadow mode (`psychologyWeight = 0.0`).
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
    ) {
        if (isPrivate(signal)) return
        ensureLoaded()
        currentContextKey = contextKey
        val now = signal.atEpochMs
        val config = configProvider()

        when (signal) {
            is Signal.Played -> likingWanting.recordPlayed(signal, now, config.affect)
            is Signal.Skipped -> likingWanting.recordSkipped(signal, now)
            is Signal.QueuePromoted -> likingWanting.recordWanting(signal.trackKey, 0.30, now)
            is Signal.QueueEvicted -> likingWanting.recordWanting(signal.trackKey, -0.10, now)
            is Signal.Liked -> likingWanting.recordLiked(signal.trackKey, signal.isLiked, now)
            is Signal.PlaylistAdded -> likingWanting.recordWanting(signal.trackKey, 0.30, now)
            is Signal.PlaylistRemoved -> likingWanting.recordWanting(signal.trackKey, -0.30, now)
            else -> Unit
        }

        val trackKey = trackKeyOf(signal)
        val entity = if (trackKey != null) likingWanting.effective(trackKey, now) else null
        currentGoal = goals.observe(
            signal = signal,
            features = features,
            familiarity = entity?.longTermFamiliarity ?: 0.0,
            sessionMode = sessionContext?.modeDistribution,
            contextKey = contextKey,
        )
        val posterior = goals.posterior(contextKey, goals.catharsisAllowed())
        if (posterior.confidence > 0.0) currentGoal = posterior.dominant()

        if (signal is Signal.Played || signal is Signal.Skipped) {
            val reward = when (signal) {
                is Signal.Played -> {
                    val ratio = ratio(signal.playedMs, signal.durationMs)
                    ((entity?.liking ?: 0.0).coerceAtLeast(0.0) * (0.5 + 0.5 * ratio)).coerceIn(0.0, 1.0)
                }
                else -> 0.0
            }
            val closed = sessions.ingest(signal, currentGoal, reward, now)
            if (closed != null) iso.onSessionClosed()
            iso.onSignal(
                signal = signal,
                valence = features?.valence?.toDouble(),
                valenceConfident = (features?.affectiveConfidence ?: 0f) >= GoalPosteriorEngine.CATHARSIS_MIN_CONFIDENCE,
                contextKey = contextKey,
                goals = goals,
            )
        }

        totalSignals++
        dirty = true
        signalsSincePersist++
        maybePersist()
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
        val closed = sessions.flush(nowProvider())
        if (closed != null) iso.onSessionClosed()
        maybePersist(force = true)
    }

    fun scoringView(
        nowEpochMs: Long,
        contextKey: String,
    ): AffectScoringView? {
        val config = configProvider()
        if (!config.affect.enabled) return null
        currentContextKey = contextKey
        return AffectScoringView(this, config.affect.psychologyWeight, nowEpochMs)
    }

    fun psychologyScore(
        item: CandidateItem,
        shortTermSatiation: Double,
        nowEpochMs: Long,
    ): Double {
        val config = configProvider()
        val entity = likingWanting.effective(item.trackKey, nowEpochMs)
        val posterior = goals.posterior(currentContextKey, goals.catharsisAllowed())
        val goal = posterior.dominant()
        val nostalgia = likingWanting.nostalgiaBoost(item.trackKey, nowEpochMs, config.affect.nostalgiaMinDays)
        val utility = OptimalArousalUtility.utility(
            longTermFamiliarity = entity.longTermFamiliarity,
            shortTermSatiation = shortTermSatiation,
            goal = goal,
            nostalgiaBoost = nostalgia,
        )
        val goalMatch = goals.goalMatch(item.audioFeatures, goal)
        val quadrant = when {
            entity.wanting > 0.5 && entity.liking > 0.5 -> 1.0
            entity.wanting > 0.5 && entity.liking <= 0.5 ->
                -config.affect.cravingDampening * (entity.wanting - entity.liking)
            entity.liking > 0.5 && entity.wanting <= 0.5 -> 1.0
            nostalgia > 0.5 -> 1.0
            else -> 0.0
        }
        val openingTrustRepair = if (
            entity.liking > 0.5 && entity.wanting < 0.5
        ) {
            sessions.openingSafeHarborBoost()
        } else {
            0.0
        }
        return (0.4 * quadrant + 0.3 * goalMatch + 0.3 * utility + openingTrustRepair)
            .coerceIn(-1.0, 1.0)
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
            currentGoal == RegulationGoal.ENERGIZE -> Reason.Energize
            entity.liking > 0.5 && entity.wanting <= 0.5 -> Reason.EasyFavorite
            else -> Reason.RecommendedForYou
        }
    }

    fun antiRumination(
        items: List<RankedTrackItem>,
        nowEpochMs: Long,
    ): List<RankedTrackItem> {
        val config = configProvider()
        if (!config.affect.moodAwareRankingEnabled) return items
        val posterior = goals.posterior(currentContextKey, goals.catharsisAllowed())
        if (!iso.antiRuminationActive(posterior.dominant())) return items
        return AntiRuminationFilter.apply(
            items = items,
            maxLowValenceShare = config.affect.antiRuminationMaxLowValenceShare,
            lowValenceThreshold = config.affect.lowValenceThreshold,
            minAffectiveConfidence = config.affect.minAffectiveConfidence.toFloat(),
        )
    }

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
            antiRuminationActive = iso.antiRuminationActive(posterior.dominant()),
        )
    }

    fun currentGoal(): RegulationGoal = currentGoal

    fun contextKey(
        dayType: DayType,
        hourOfDay: Int,
        route: AudioRouteClass,
    ): String = goals.contextKey(dayType, hourOfDay, route)

    fun trim() {
        likingWanting.trim(configProvider().affect.entityCap)
    }

    private fun snapshot(): PersistedAffectState = PersistedAffectState(
        entities = likingWanting.toPersisted(),
        goalEvidence = goals.toPersisted(),
        sessionHistory = sessions.toPersisted(),
        isoProbeAccepted = iso.toPersistedAccepted(),
        isoProbeRejected = iso.toPersistedRejected(),
        catharsisChoiceConfirmed = iso.toPersistedCatharsisChoice(),
        totalSignals = totalSignals,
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
