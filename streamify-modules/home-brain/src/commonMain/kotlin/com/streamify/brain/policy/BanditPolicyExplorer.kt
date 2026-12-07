package com.streamify.brain.policy

import com.streamify.brain.ope.OffPolicyEvaluator
import com.streamify.brain.ope.OpeSummary
import com.streamify.brain.ope.SplitMix64
import kotlin.math.exp

data class PolicyArm(
    val id: String,
    val baseProbability: Double,
)

data class ArmSelection(
    val armId: String,
    val pArm: Double,
)

data class SlotSelection(
    val index: Int,
    val pItemGivenArm: Double,
)

/**
 * Low-dimensional (K = 5) bandit arm & slot-marginalized ε-softmax explorer using [SplitMix64].
 * Enforces hard propensity floors (`p_arm >= 0.08`, `p_item >= 0.05`) so single-user ESS converges.
 */
object BanditPolicyExplorer {
    const val MIN_ARM_PROBABILITY = 0.08
    const val MIN_ITEM_PROBABILITY = 0.05

    val DEFAULT_ARMS: List<PolicyArm> =
        listOf(
            PolicyArm("static-v1", 0.36),
            PolicyArm("balanced_v1", 0.24),
            PolicyArm("explore_warm_v1", 0.16),
            PolicyArm("familiar_anchor_v1", 0.12),
            PolicyArm("fresh_discovery_v1", 0.12),
        )

    fun selectArm(
        seed: Long,
        arms: List<PolicyArm> = DEFAULT_ARMS,
        forceStatic: Boolean = false,
    ): ArmSelection {
        if (forceStatic || arms.isEmpty()) {
            return ArmSelection(armId = "static-v1", pArm = 1.0)
        }
        val baseSum = arms.sumOf { it.baseProbability.coerceAtLeast(0.0) }.coerceAtLeast(1e-9)
        // Simplex-feasible floor: MIN_ARM_PROBABILITY (0.08) holds strictly for <= 12 arms;
        // beyond 12 arms, 1/N is the mathematical maximum uniform floor.
        val minArmFloor = minOf(MIN_ARM_PROBABILITY, 1.0 / arms.size.toDouble())
        val residualMass = (1.0 - arms.size * minArmFloor).coerceAtLeast(0.0)
        val probs =
            DoubleArray(arms.size) { idx ->
                val base = arms[idx].baseProbability.coerceAtLeast(0.0) / baseSum
                minArmFloor + residualMass * base
            }

        val u = SplitMix64(seed).nextDouble()
        var cdf = 0.0
        for (i in arms.indices) {
            cdf += probs[i]
            if (u <= cdf || i == arms.lastIndex) {
                return ArmSelection(armId = arms[i].id, pArm = probs[i])
            }
        }
        return ArmSelection(armId = arms.first().id, pArm = probs.first())
    }

    /**
     * Candidate target policy probability for OPE counterfactual evaluation against logged arms.
     * Shifts probability mass away from `static-v1` toward adaptive `balanced_v1` so OPE
     * importance weights `pTarget / pLog` are non-trivial whenever logged propensities vary.
     */
    fun targetArmProbability(
        armId: String,
        arms: List<PolicyArm> = DEFAULT_ARMS,
    ): Double {
        val idx = arms.indexOfFirst { it.id == armId }
        if (idx < 0) return MIN_ARM_PROBABILITY
        val targetWeights = DoubleArray(arms.size) { i ->
            when (arms[i].id) {
                "balanced_v1" -> 0.45
                "explore_warm_v1" -> 0.20
                "familiar_anchor_v1" -> 0.15
                "fresh_discovery_v1" -> 0.12
                else -> 0.08
            }
        }
        val sum = targetWeights.sum().coerceAtLeast(1e-9)
        return (targetWeights[idx] / sum).coerceIn(MIN_ARM_PROBABILITY, 1.0)
    }

    /**
     * Slot-marginalized ε-softmax over `scores` with a hard floor `p >= MIN_ITEM_PROBABILITY`.
     */
    fun selectSlotItem(
        scores: DoubleArray,
        seed: Long,
        epsilon: Double = 0.15,
        temperature: Double = 0.75,
    ): SlotSelection {
        if (scores.isEmpty()) return SlotSelection(0, 1.0)
        if (scores.size == 1) return SlotSelection(0, 1.0)

        val temp = temperature.coerceAtLeast(0.05)
        val maxScore = scores.max()
        val expScores = DoubleArray(scores.size) { idx -> exp(((scores[idx] - maxScore) / temp).coerceIn(-20.0, 0.0)) }
        val expSum = expScores.sum().coerceAtLeast(1e-9)
        val eps = epsilon.coerceIn(0.05, 0.50)
        val uniform = 1.0 / scores.size.toDouble()

        val minFloor = minOf(MIN_ITEM_PROBABILITY, 1.0 / scores.size.toDouble())
        val residualMass = (1.0 - scores.size * minFloor).coerceAtLeast(0.0)
        val probs =
            DoubleArray(scores.size) { idx ->
                val base = eps * uniform + (1.0 - eps) * (expScores[idx] / expSum)
                minFloor + residualMass * base
            }

        val u = SplitMix64(seed).nextDouble()
        var cdf = 0.0
        for (i in scores.indices) {
            cdf += probs[i]
            if (u <= cdf || i == scores.lastIndex) {
                return SlotSelection(index = i, pItemGivenArm = probs[i])
            }
        }
        return SlotSelection(index = 0, pItemGivenArm = probs[0])
    }

    fun shouldPromoteCandidatePolicy(
        records: List<PropensityRecord>,
        targetProbProvider: (PropensityRecord) -> Double,
        targetDirectReward: (PropensityRecord) -> Double,
        forceStaticPolicyV1: Boolean = false,
    ): OpeSummary {
        if (forceStaticPolicyV1) {
            return OpeSummary(
                sampleCount = records.size,
                effectiveSampleSize = 0.0,
                ipsEstimate = 0.0,
                snipsEstimate = 0.0,
                drEstimate = 0.0,
                drLowerConfidenceBound95 = 0.0,
                baselineEstimate = 0.0,
                passedGuardrail = false,
                rejectionReason = "KILL_SWITCH_STATIC_V1",
            )
        }
        return OffPolicyEvaluator.evaluate(
            records = records,
            targetProbProvider = targetProbProvider,
            targetDirectReward = targetDirectReward,
        )
    }
}