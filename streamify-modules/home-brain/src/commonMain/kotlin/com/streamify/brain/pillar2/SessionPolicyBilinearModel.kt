package com.streamify.brain.pillar2

import com.streamify.brain.api.SessionPolicyVector
import com.streamify.brain.api.SituationalMode
import com.streamify.brain.api.SituationalModeDistribution
import com.streamify.brain.api.TraitTendencyProfile

/**
 * Computes the bilinear Trait × Mode random-slopes contract [SessionPolicyVector]:
 * `p(m, u) = clamp(sum_k m_k * (beta_k + sum_d W_{k,d} * u_d), min, max)`
 * with zero heap allocations per call beyond the returned data class.
 */
object SessionPolicyBilinearModel {
    // Canonical mode order: 0=COGNITIVE_SHIELD, 1=EMOTIONAL_SOLACE, 2=AROUSAL_ACTIVATION,
    // 3=BANDWIDTH_RECOVERY, 4=AUTOBIOGRAPHICAL_TIME_TRAVEL, 5=ACTIVE_EXPLORATION, 6=SHARED_SOCIAL_HOSTING
    private val baseNovelty = floatArrayOf(0.10f, 0.08f, 0.24f, 0.06f, 0.12f, 0.48f, 0.18f)
    private val baseStrictness = floatArrayOf(0.78f, 0.68f, 0.55f, 0.82f, 0.62f, 0.28f, 0.60f)
    private val baseBreadth = floatArrayOf(0.05f, 0.05f, 0.20f, 0.00f, 0.10f, 0.42f, 0.15f)
    private val baseSlowBurn = floatArrayOf(0.00f, 0.04f, 0.05f, 0.00f, 0.04f, 0.20f, 0.00f)

    // Trait order: 0=absorption, 1=structural, 2=novelty, 3=predictability, 4=arousalDivergence, 5=functionalUtility
    fun resolve(
        modes: SituationalModeDistribution,
        traits: TraitTendencyProfile,
        enableTraitModulation: Boolean = true,
    ): SessionPolicyVector {
        val u = if (enableTraitModulation) traits.centeredVector() else FloatArray(6)
        val uAbs = u[0]
        val uStruct = u[1]
        val uNov = u[2]
        val uPred = u[3]
        val uArousal = u[4]
        val uUtil = u[5]

        var novelty = 0f
        var strictness = 0f
        var breadth = 0f
        var slowBurn = 0f
        var bpmShift = 0f
        var loopProtect = 0f
        var heritage = 0f
        var complexityPeak = 0f
        var eudaimonicFloor = 0f

        for (k in SituationalMode.entries.indices) {
            val mode = SituationalMode.entries[k]
            val mk = modes.weightOf(mode)
            if (mk <= 0f) continue

            var nSlope = 0f
            var sSlope = 0f
            var bSlope = 0f
            var sbSlope = 0f

            when (mode) {
                SituationalMode.COGNITIVE_SHIELD -> {
                    nSlope += 0.18f * uArousal - 0.16f * uPred
                    sSlope += 0.35f * uPred
                    bpmShift += mk * (55f * uArousal)
                    loopProtect += mk * (0.45f * uArousal)
                }
                SituationalMode.EMOTIONAL_SOLACE -> {
                    nSlope += -0.15f * uPred
                    sSlope += 0.25f * uAbs + 0.40f * uPred
                    eudaimonicFloor += mk * (0.25f * uAbs)
                }
                SituationalMode.AROUSAL_ACTIVATION -> {
                    nSlope += 0.20f * uArousal - 0.18f * uUtil
                    bSlope += 0.30f * uNov
                    bpmShift += mk * (25f * uArousal)
                }
                SituationalMode.BANDWIDTH_RECOVERY -> {
                    nSlope += -0.14f * uPred + 0.16f * uNov + 0.10f * uAbs
                    sSlope += 0.30f * uPred
                }
                SituationalMode.AUTOBIOGRAPHICAL_TIME_TRAVEL -> {
                    nSlope += -0.18f * uPred
                    bSlope += 0.25f * uNov
                    heritage += mk * (0.30f * uAbs)
                }
                SituationalMode.ACTIVE_EXPLORATION -> {
                    nSlope += 0.42f * uNov - 0.35f * uPred - 0.30f * uUtil
                    sSlope += 0.45f * uPred
                    bSlope += 0.60f * uNov
                    sbSlope += 0.22f * uStruct
                    complexityPeak += mk * (0.30f * uStruct)
                }
                SituationalMode.SHARED_SOCIAL_HOSTING -> {
                    nSlope += -0.20f * uPred - 0.12f * uUtil
                    sSlope += 0.30f * uPred
                }
            }

            novelty += mk * (baseNovelty[k] + nSlope)
            strictness += mk * (baseStrictness[k] + sSlope)
            breadth += mk * (baseBreadth[k] + bSlope)
            slowBurn += mk * (baseSlowBurn[k] + sbSlope)
        }

        return SessionPolicyVector(
            noveltyBudget = novelty.coerceIn(0.01f, 0.72f),
            acousticStrictness = strictness.coerceIn(0.15f, 0.96f),
            crossDomainBreadth = breadth.coerceIn(0.00f, 0.80f),
            slowBurnQuota = slowBurn.coerceIn(0.00f, 0.30f),
            focusBpmShift = bpmShift.coerceIn(-25f, 35f),
            loopProtectionWeight = loopProtect.coerceIn(0f, 0.5f),
            heritageWeight = heritage.coerceIn(0f, 0.5f),
            complexityPeakShift = complexityPeak.coerceIn(-0.2f, 0.3f),
            eudaimonicFloorShift = eudaimonicFloor.coerceIn(0f, 0.25f),
        )
    }
}
