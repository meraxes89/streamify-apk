package com.streamify.brain.api

import com.streamify.brain.policy.SessionModeDistribution
import kotlinx.serialization.Serializable
import kotlin.math.exp

private object SituationalModeSerializer : UnknownFallbackEnumSerializer<SituationalMode>(
    "SituationalMode",
    SituationalMode.entries,
    SituationalMode.BANDWIDTH_RECOVERY,
)

@Serializable(with = SituationalModeSerializer::class)
enum class SituationalMode {
    COGNITIVE_SHIELD,
    EMOTIONAL_SOLACE,
    AROUSAL_ACTIVATION,
    BANDWIDTH_RECOVERY,
    AUTOBIOGRAPHICAL_TIME_TRAVEL,
    ACTIVE_EXPLORATION,
    SHARED_SOCIAL_HOSTING,
}

private object ExposureLifecycleStateSerializer : UnknownFallbackEnumSerializer<ExposureLifecycleState>(
    "ExposureLifecycleState",
    ExposureLifecycleState.entries,
    ExposureLifecycleState.UNSEEN,
)

@Serializable(with = ExposureLifecycleStateSerializer::class)
enum class ExposureLifecycleState {
    UNSEEN,
    SLOW_BURN_INCUBATING,
    ACTIVE_ASCENDING,
    SENSITIZATION_BURST,
    SATIATING_EARWORM,
    EUDAIMONIC_ANCHOR,
    RESTED_REVIVAL,
    REJECTED_AVERSION,
}

@Serializable
data class TraitDimensionState(
    val observedMean: Float = 0.50f,
    val effectiveSessions: Float = 0.0f,
) {
    /** Empirical-Bayes shrunk estimate toward neutral prior 0.50f. */
    fun estimate(priorStrengthKappa: Float): Float {
        if (!effectiveSessions.isFinite() || !observedMean.isFinite() || !priorStrengthKappa.isFinite()) return 0.50f
        val safeEff = effectiveSessions.coerceAtLeast(0f)
        val denom = safeEff + priorStrengthKappa
        if (denom <= 0f) return 0.50f
        return ((safeEff * observedMean + priorStrengthKappa * 0.50f) / denom)
            .coerceIn(0f, 1f)
    }

    /** Confidence weight in [0f..1f], saturating smoothly over ~25-40 sessions. */
    fun confidence(priorStrengthKappa: Float): Float {
        if (!effectiveSessions.isFinite() || !priorStrengthKappa.isFinite()) return 0f
        val safeEff = effectiveSessions.coerceAtLeast(0f)
        val denom = safeEff + priorStrengthKappa
        if (denom <= 0f) return 0f
        return (safeEff / denom).coerceIn(0f, 1f)
    }

    /** Centered confidence-weighted trait value u_d in [-0.5f..+0.5f]. */
    fun centeredWeighted(priorStrengthKappa: Float): Float =
        confidence(priorStrengthKappa) * (estimate(priorStrengthKappa) - 0.50f)
}

@Serializable
data class TraitTendencyProfile(
    val absorptionDepth: TraitDimensionState = TraitDimensionState(),
    val structuralAffinity: TraitDimensionState = TraitDimensionState(),
    val noveltyAppetite: TraitDimensionState = TraitDimensionState(),
    val predictabilityNeed: TraitDimensionState = TraitDimensionState(),
    val arousalDivergence: TraitDimensionState = TraitDimensionState(),
    val functionalUtility: TraitDimensionState = TraitDimensionState(),
) {
    /** Returns the 6 centered confidence-weighted trait values in canonical order. */
    fun centeredVector(): FloatArray = floatArrayOf(
        absorptionDepth.centeredWeighted(KAPPA_ABSORPTION),
        structuralAffinity.centeredWeighted(KAPPA_STRUCTURAL),
        noveltyAppetite.centeredWeighted(KAPPA_NOVELTY),
        predictabilityNeed.centeredWeighted(KAPPA_PREDICTABILITY),
        arousalDivergence.centeredWeighted(KAPPA_AROUSAL),
        functionalUtility.centeredWeighted(KAPPA_UTILITY),
    )

    companion object {
        const val KAPPA_ABSORPTION = 16.0f
        const val KAPPA_STRUCTURAL = 18.0f
        const val KAPPA_NOVELTY = 14.0f
        const val KAPPA_PREDICTABILITY = 14.0f
        const val KAPPA_AROUSAL = 18.0f
        const val KAPPA_UTILITY = 20.0f
    }
}

@Serializable
data class SituationalModeDistribution(
    val weights: Map<SituationalMode, Float> = defaultWeights(),
    val dominantMode: SituationalMode = SituationalMode.BANDWIDTH_RECOVERY,
    val confidence: Float = 0.0f,
    val cognitiveBandwidth: Float = 0.50f,
    val effectiveHorizonMinutes: Int = 45,
    val skipTurbulence: Float = 0.0f,
) {
    fun weightOf(mode: SituationalMode): Float = (weights[mode] ?: 0f).coerceIn(0f, 1f)

    /** Legacy 4-mode projection keeping existing callers & A/B shadows ABI-compatible. */
    fun toLegacy4ModeDistribution(): SessionModeDistribution {
        val mFocus = weightOf(SituationalMode.COGNITIVE_SHIELD).toDouble()
        val mDiscover = weightOf(SituationalMode.ACTIVE_EXPLORATION).toDouble()
        val mLeanBack = (
            weightOf(SituationalMode.BANDWIDTH_RECOVERY) +
                0.65f * weightOf(SituationalMode.SHARED_SOCIAL_HOSTING) +
                0.60f * weightOf(SituationalMode.EMOTIONAL_SOLACE) +
                0.60f * weightOf(SituationalMode.AUTOBIOGRAPHICAL_TIME_TRAVEL)
            ).toDouble()
        val mSurf = (
            0.50f * weightOf(SituationalMode.AROUSAL_ACTIVATION) +
                0.40f * skipTurbulence.coerceIn(0f, 1f)
            ).coerceIn(0f, 1f).toDouble()

        val sum = (mFocus + mDiscover + mLeanBack + mSurf).takeIf { it > 1e-9 } ?: 1.0
        return SessionModeDistribution(
            focus = mFocus / sum,
            discovery = mDiscover / sum,
            leanBack = mLeanBack / sum,
            surfing = mSurf / sum,
            confidence = confidence.toDouble().coerceIn(0.0, 1.0),
            effectiveHorizonMinutes = effectiveHorizonMinutes,
        )
    }

    companion object {
        fun defaultWeights(): Map<SituationalMode, Float> {
            val uniform = 1.0f / SituationalMode.entries.size.toFloat()
            return SituationalMode.entries.associateWith { uniform }
        }

        fun confidenceFromEffectiveEvents(nEff: Float): Float =
            (1.0 - exp(-nEff.coerceAtLeast(0f).toDouble() / 2.5)).toFloat().coerceIn(0f, 1f)
    }
}

@Serializable
data class SessionPolicyVector(
    val noveltyBudget: Float = 0.18f,
    val acousticStrictness: Float = 0.62f,
    val crossDomainBreadth: Float = 0.14f,
    val slowBurnQuota: Float = 0.04f,
    val focusBpmShift: Float = 0.0f,
    val loopProtectionWeight: Float = 0.0f,
    val heritageWeight: Float = 0.0f,
    val complexityPeakShift: Float = 0.0f,
    val eudaimonicFloorShift: Float = 0.0f,
)

@Serializable
data class TrackLifecycleEntry(
    val trackId: String,
    val state: ExposureLifecycleState = ExposureLifecycleState.UNSEEN,
    val exposureCount: Int = 0,
    val distinctActiveDays: Int = 0,
    val lastActiveDayEpoch: Int = 0,
    val firstActiveDayEpoch: Int = 0,
    val lastExposureEpochMs: Long = 0L,
    val lastReintroImpressionEpochMs: Long = 0L,
    val exploratoryIgnoredImpressions: Int = 0,
    val lastExploratoryIgnoreWindowDayEpoch: Int = 0,
    val maxPartialDwellRatio: Float = 0.0f,
    val complexityProxy: Float = 0.50f,
    val hasEudaimonicMarkers: Boolean = false,
    val voluntaryPlayCount: Int = 0,
    val totalPlayCount: Int = 0,
    val recentSkipCount: Int = 0,
    val burnoutCooldownUntilEpochMs: Long = 0L,
    val loopCooldownUntilEpochMs: Long = 0L,
    val rejectedUntilEpochMs: Long = 0L,
)

@Serializable
data class ModeAcousticCentroid(
    val meanBpm: Float = 110f,
    val stdBpm: Float = 20f,
    val meanLoudnessDb: Float = -10f,
    val stdLoudnessDb: Float = 4f,
    val meanVerbalLoad: Float = 0.45f,
    val effectiveN: Float = 0.0f,
)

@Serializable
data class Pillar2DecisionContext(
    val traitProfile: TraitTendencyProfile = TraitTendencyProfile(),
    val modeDistribution: SituationalModeDistribution = SituationalModeDistribution(),
    val policyVector: SessionPolicyVector = SessionPolicyVector(),
    val activeLoopTrackId: String? = null,
    val satiatingTrackIds: Set<String> = emptySet(),
    val eudaimonicAnchorIds: Set<String> = emptySet(),
    val filterBubbleGap: Float = 0.0f,
)
