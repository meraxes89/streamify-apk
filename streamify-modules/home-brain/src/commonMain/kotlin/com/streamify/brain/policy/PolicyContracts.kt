package com.streamify.brain.policy

import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.Pillar2DecisionContext
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SlotPool
import com.streamify.brain.config.FatiguePolicy
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.config.RankingWeights
import com.streamify.brain.config.ShelfSpec
import kotlinx.serialization.Serializable

@Serializable
enum class RankSource {
    AFFINITY,
    RECENCY,
    ANALYTICS_TOP,
    FAVORITE,
    PLAYLIST,
    ANCHOR,
    RELATED_ARTIST,
    TRACK_RADIO,
    CIRCADIAN,
    NEW_RELEASE,
    REGIONAL_CHART,
    GENRE_MIX,
    YTM_HOME,
    FRESH_ARTIST,
    RESTED_REVIVAL,
    UNKNOWN,
    ;

    companion object {
        fun fromOriginTag(tag: OriginTag): RankSource = when (tag) {
            OriginTag.LISTENING_HISTORY -> RECENCY
            OriginTag.ANALYTICS_TOP -> ANALYTICS_TOP
            OriginTag.ANCHOR_ARTIST_TOP -> ANCHOR
            OriginTag.FAVORITES -> FAVORITE
            OriginTag.RELATED_ARTIST_TOP -> RELATED_ARTIST
            OriginTag.PERSONAL_PLAYLIST -> PLAYLIST
            OriginTag.REGIONAL_CHART -> REGIONAL_CHART
            OriginTag.GENRE_MIX -> GENRE_MIX
            OriginTag.YTM_PERSONALIZED -> YTM_HOME
            OriginTag.CACHED_REMOTE -> AFFINITY
            OriginTag.NEW_RELEASE -> NEW_RELEASE
        }
    }
}

@Serializable
data class AttributionToken(
    val shelfId: String,
    val rankPosition: Int,
    val poolBucket: SlotPool,
    val primaryRankSource: RankSource,
    val policyHash: String,
    val decisionId: String = "",
    val canonicalItemId: String = "",
    val policyArmId: String = "static-v1",
    val policyVersion: String = "static-v1",
    val priorVersion: Long = 0L,
    val experimentId: String = "shadow_ope_v1",
    val pArm: Double = 1.0,
    val pItemGivenArm: Double = 1.0,
    val candidateSetHash: Long = 0L,
    val predictedReward: Double = 0.0,
    val contextBucketHash: Long = 0L,
    val emittedEpochMs: Long = 0L,
)

@Serializable
enum class RewardOutcomeKind {
    NONE,
    CLICK_SKIP,
    COMPLETE,
    SAVE_REPLAY,
}

@Serializable
data class PropensityRecord(
    val token: AttributionToken,
    val examined: Boolean,
    val dwellMs: Long,
    val observedReward: Double? = null,
    val rewardKind: RewardOutcomeKind = RewardOutcomeKind.NONE,
    val recordedEpochMs: Long,
    val seq: Long = 0L,
)

@Serializable
data class BoundedParam(
    val prior: Double,
    val min: Double,
    val max: Double,
    val priorStrength: Double = 20.0,
)

@Serializable
data class BetaStat(
    val alpha: Double = 0.0,
    val beta: Double = 0.0,
    val lastUpdatedEpochMs: Long = 0L,
) {
    val totalCount: Double get() = alpha + beta
}

@Serializable
data class LearnedUserPolicy(
    val schemaVersion: Int = 1,
    val attributedSessions: Int = 0,
    val lastAttributedSessionEpochMs: Long = 0L,
    val currentSessionIdEpochMs: Long = 0L,
    val currentSessionDeltaN: Double = 0.0,
    val memoryHorizonMix: BetaStat = BetaStat(),
    val poolStats: Map<SlotPool, BetaStat> = emptyMap(),
    val strategyStats: Map<RankSource, BetaStat> = emptyMap(),
    val recentRepeatCompletion: BetaStat = BetaStat(),
    val restedFamiliarCompletion: BetaStat = BetaStat(),
    val cardTapRate: BetaStat = BetaStat(),
    val autoplayEngagement: BetaStat = BetaStat(),
    val engagementGauge7d: BetaStat = BetaStat(),
    val engagementGauge30d: BetaStat = BetaStat(),
    val regressionDampCount: Int = 0,
)

@Serializable
data class SessionModeDistribution(
    val focus: Double = 0.25,
    val discovery: Double = 0.25,
    val leanBack: Double = 0.25,
    val surfing: Double = 0.25,
    val confidence: Double = 0.0,
    val effectiveHorizonMinutes: Int = 45,
)

data class AttributedSignal(
    val signal: Signal,
    val attribution: AttributionToken? = null,
    val isUtilitySession: Boolean = false,
    val isRestedFamiliarPlay: Boolean = false,
    val isRecentRepeatExposure: Boolean = false,
    val isOldTrackReengagement: Boolean = false,
)

data class EffectivePolicy(
    val policyHash: String,
    val isAdapted: Boolean,
    val memoryHorizonMix: Double,
    val rankingWeights: RankingWeights,
    val fatiguePolicy: FatiguePolicy,
    val autoplayInitiationMultiplier: Double,
    val quickPicksShelf: ShelfSpec,
    val sessionModes: SessionModeDistribution = SessionModeDistribution(),
    val pillar2DecisionContext: Pillar2DecisionContext? = null,
    val effectiveBreadth: Double = 0.0,
)

interface PolicyReducer {
    fun fold(
        current: LearnedUserPolicy,
        event: AttributedSignal,
        config: HomeBrainConfig,
    ): LearnedUserPolicy
}

interface PolicyResolver {
    fun resolve(
        config: HomeBrainConfig,
        learned: LearnedUserPolicy,
        sessionModes: SessionModeDistribution = SessionModeDistribution(),
        seed: Long = 0L,
    ): EffectivePolicy
}
