package com.streamify.brain.affect

import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.Reason
import com.streamify.brain.api.TrackKey
import kotlinx.serialization.Serializable

/**
 * Why the listener is using music right now, inferred only from observable behaviour. This is a
 * regulation goal, not a diagnosis: it describes the likely job of the session, never the person.
 */
@Serializable
enum class RegulationGoal {
    COMFORT,
    ENERGIZE,
    FOCUS,
    EXPLORE,
    CATHARSIS,
    ;

    companion object {
        /** The four goals that stay observable without reliable valence metadata. */
        val ALWAYS_OBSERVABLE: List<RegulationGoal> = listOf(COMFORT, ENERGIZE, FOCUS, EXPLORE)
    }
}

@Serializable
data class GoalPosterior(
    val distribution: Map<RegulationGoal, Double> = emptyMap(),
    val confidence: Double = 0.0,
) {
    fun probability(goal: RegulationGoal): Double = distribution[goal] ?: 0.0

    fun dominant(): RegulationGoal =
        distribution.maxByOrNull { it.value }?.key ?: RegulationGoal.COMFORT
}

/**
 * Per-track hedonic memory. [liking] is experienced reward, [wanting] is anticipatory drive;
 * they are deliberately stored apart because their disagreement is the useful signal.
 */
@Serializable
data class AffectEntity(
    val trackKey: TrackKey,
    val liking: Double = 0.0,
    val wanting: Double = 0.0,
    val longTermFamiliarity: Double = 0.0,
    /** Slow-moving peak of experienced reward; deliberately not decayed, for nostalgia. */
    val lifetimeLiking: Double = 0.0,
    val exposureCount: Int = 0,
    val lastPlayedMs: Long = 0L,
    val lastInteractedMs: Long = 0L,
)

@Serializable
data class SessionAppraisal(
    val sessionKey: Long,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val trackCount: Int,
    val peakReward: Double,
    val endReward: Double,
    val peakEndScore: Double,
    val endedInSkipStorm: Boolean,
    val dominantGoal: RegulationGoal = RegulationGoal.COMFORT,
)

@Serializable
data class PersistedAffectState(
    val version: Int = 1,
    val entities: List<AffectEntity> = emptyList(),
    /** Context key -> goal name -> evidence. Goal names are strings so JSON map keys stay valid. */
    val goalEvidence: Map<String, Map<String, Double>> = emptyMap(),
    val sessionHistory: List<SessionAppraisal> = emptyList(),
    val isoProbeAccepted: Int = 0,
    val isoProbeRejected: Int = 0,
    val catharsisChoiceConfirmed: Boolean = false,
    val totalSignals: Long = 0L,
)

/** Snapshot rendered by the admin diagnostics tab. Never contains clinical labels. */
data class AffectDiagnosticsSnapshot(
    val goalPosterior: GoalPosterior,
    val psychologyWeight: Double,
    val moodAwareRankingEnabled: Boolean,
    val cravingTraps: List<AffectGap>,
    val safeHarbors: List<AffectGap>,
    val dormantNostalgiaCount: Int,
    val lastSession: SessionAppraisal?,
    val isoPhase: IsoPhase,
    val antiRuminationActive: Boolean,
)

data class AffectGap(
    val trackKey: TrackKey,
    val liking: Double,
    val wanting: Double,
) {
    val gap: Double get() = wanting - liking
}

/**
 * A scoring view handed to [com.streamify.brain.ranking.ScoringKernel]. It is intentionally a
 * thin facade: the kernel keeps owning the final blend, the affect layer only supplies its term.
 */
internal class AffectScoringView(
    private val engine: AffectEngine,
    val psychologyWeight: Double,
    private val nowEpochMs: Long,
) {
    fun score(item: CandidateItem, shortTermSatiation: Double): Double =
        engine.psychologyScore(item, shortTermSatiation, nowEpochMs)

    fun reasonFor(trackKey: TrackKey): Reason = engine.psychologyReason(trackKey, nowEpochMs)
}
