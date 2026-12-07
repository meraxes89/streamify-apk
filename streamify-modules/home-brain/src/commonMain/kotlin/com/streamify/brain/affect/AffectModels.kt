package com.streamify.brain.affect

import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.Reason
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.UnknownFallbackEnumSerializer
import kotlinx.serialization.Serializable

private object RegulationGoalSerializer : UnknownFallbackEnumSerializer<RegulationGoal>(
    "RegulationGoal",
    RegulationGoal.entries,
    RegulationGoal.COMFORT,
)

/**
 * Why the listener is using music right now, inferred only from observable behaviour. This is a
 * regulation goal, not a diagnosis: it describes the likely job of the session, never the person.
 */
@Serializable(with = RegulationGoalSerializer::class)
enum class RegulationGoal {
    COMFORT,
    ENERGIZE,
    FOCUS,
    EXPLORE,
    CATHARSIS,
    SOLACE_CALM,
    HERITAGE_REFLECT,
    ;

    companion object {
        /** The goals that stay observable without reliable valence metadata. */
        val ALWAYS_OBSERVABLE: List<RegulationGoal> = listOf(
            COMFORT,
            ENERGIZE,
            FOCUS,
            EXPLORE,
            SOLACE_CALM,
            HERITAGE_REFLECT,
        )
    }
}

@Serializable
enum class RegulationTrajectory {
    HOLD_SPACE,
    GENTLE_ISO_BRIDGE,
    DIRECT_COMPENSATORY,
    AROUSAL_RELEASE,
}

@Serializable
enum class TrajectoryPhase {
    OBSERVING,
    HOLDING_SPACE,
    OFFERING_LATERAL_PATH,
    USER_ACCEPTED_BRIDGE,
    USER_PREFERS_HOLD,
    USER_PIVOTED_COMPENSATORY,
}

@Serializable
enum class ValenceAvailabilityTier {
    CATALOG_HIGH,
    HEURISTIC_ENERGY_ONLY,
    METADATA_ABSENT,
}

@Serializable
enum class RuminationTier {
    NONE,
    SOFT_LATERAL_OFFER,
    PROTECTIVE_CEILING,
}

data class RuminationAssessment(
    val risk: Float = 0.0f,
    val tier: RuminationTier = RuminationTier.NONE,
    val reasonMask: Int = 0,
)

@Serializable
sealed interface MemoryMuteScope {
    @Serializable
    data class Track(val trackId: String) : MemoryMuteScope

    @Serializable
    data class Album(val albumId: String) : MemoryMuteScope

    @Serializable
    data class TrackWithEpisodicNeighbors(
        val trackId: String,
        val coPlayTrackIds: Set<String> = emptySet(),
    ) : MemoryMuteScope
}

@Serializable
data class MemoryMuteEntry(
    val id: String,
    val scope: MemoryMuteScope,
    val mutedAtEpochMs: Long,
)

@Serializable
data class SoftMemoryQuarantineEntry(
    val trackId: String,
    val expiresAtEpochMs: Long,
    val quarantinedAtEpochMs: Long,
)

@Serializable
data class SelfPacedClusterEntry(
    val clusterKey: String,
    val expiresAtEpochMs: Long,
)

@Serializable
enum class AffectPromotionStage {
    SHADOW_ONLY,
    CANARY_15,
    STANDARD_30,
    MAX_45,
    CIRCUIT_BROKEN,
}

@Serializable
data class AffectShadowStats(
    val eligibleSessionsObserved: Int = 0,
    val matchedShadowOutcomes: Int = 0,
    val baseRegretWeightedSum: Double = 0.0,
    val shadowRegretWeightedSum: Double = 0.0,
    val regretWeightTotal: Double = 0.0,
    val basePositiveSum: Double = 0.0,
    val shadowPositiveSum: Double = 0.0,
    val positiveCount: Int = 0,
    val lateralOffered: Int = 0,
    val lateralAccepted: Int = 0,
    val baseMeamAmbushes: Int = 0,
    val shadowMeamAmbushes: Int = 0,
    val promotionStage: AffectPromotionStage = AffectPromotionStage.SHADOW_ONLY,
    val canaryActivatedAtMs: Long = 0L,
)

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
    val version: Int = 2,
    val entities: List<AffectEntity> = emptyList(),
    /** Context key -> goal name -> evidence. Goal names are strings so JSON map keys stay valid. */
    val goalEvidence: Map<String, Map<String, Double>> = emptyMap(),
    val sessionHistory: List<SessionAppraisal> = emptyList(),
    val isoProbeAccepted: Int = 0,
    val isoProbeRejected: Int = 0,
    val catharsisChoiceConfirmed: Boolean = false,
    val totalSignals: Long = 0L,
    val trajectoryDirichlet: Map<String, Double> = emptyMap(),
    val memoryMutes: List<MemoryMuteEntry> = emptyList(),
    val softMemoryQuarantines: List<SoftMemoryQuarantineEntry> = emptyList(),
    val selfPacedClusters: List<SelfPacedClusterEntry> = emptyList(),
    val shadowStats: AffectShadowStats = AffectShadowStats(),
    val circuitBreakerTripped: Boolean = false,
    val circuitBreakerReason: String? = null,
)

/** Read-only DTO for AdminDashboardScreen -> Brain tab (zero clinical copy, zero PII). */
data class AffectAdminSnapshot(
    val configuredPsychologyWeight: Float,
    val effectivePsychologyWeight: Float,
    val promotionStage: AffectPromotionStage,
    val circuitBreakerReason: String?,
    val eligibleSessionsObserved: Int,
    val matchedShadowOutcomes: Int,
    val baseRegretRate: Float,
    val shadowRegretRate: Float,
    val shadowPositiveLift: Float,
    val lateralExitAcceptRate: Float,
    val activeTrajectory: RegulationTrajectory,
    val trajectoryPhase: TrajectoryPhase,
    val ruminationTier: RuminationTier,
    val ruminationRisk: Float,
    val valenceAvailabilityTier: ValenceAvailabilityTier,
    val lastSessionAppraisal: Float,
    val openingSafeHarborActive: Boolean,
    val explicitMemoryMuteCount: Int,
    val softMemoryQuarantineCount: Int,
    val postMeamCooldownRemainingSec: Int,
    val safetyInvariantViolations: Int,
    val p95AffectLatencyMs: Float,
)

/** Clean, non-clinical read-only hooks for Pillar 4 Home UI & Queue Flows. */
data class Pillar3AffectHooks(
    val openingSafeHarborActive: Boolean = false,
    val activeTrajectory: RegulationTrajectory = RegulationTrajectory.HOLD_SPACE,
    val trajectoryPhase: TrajectoryPhase = TrajectoryPhase.OBSERVING,
    val ruminationTier: RuminationTier = RuminationTier.NONE,
    val lateralExitTrackIdsAvailable: Set<String> = emptySet(),
    val recentMeamAmbushTrackId: String? = null,
    val selfPacedClusterActive: Boolean = false,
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
