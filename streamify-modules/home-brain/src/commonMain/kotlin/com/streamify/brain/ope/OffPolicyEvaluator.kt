package com.streamify.brain.ope

import com.streamify.brain.policy.PropensityRecord
import kotlin.math.sqrt

data class OpeSummary(
    val sampleCount: Int,
    val effectiveSampleSize: Double,
    val ipsEstimate: Double,
    val snipsEstimate: Double,
    val drEstimate: Double,
    val drLowerConfidenceBound95: Double,
    val baselineEstimate: Double,
    val passedGuardrail: Boolean,
    val rejectionReason: String? = null,
)

/**
 * Pure-Kotlin Off-Policy Evaluator (IPS, Clipped-SNIPS, Doubly Robust, Kish ESS & 95% LCB guardrail).
 * Runs in `commonMain` with zero `multik` or platform dependencies.
 */
object OffPolicyEvaluator {
    const val MIN_PROPENSITY = 0.05
    const val MAX_IMPORTANCE_WEIGHT = 10.0
    const val MIN_ESS_THRESHOLD = 200.0
    const val MIN_LIFT_MARGIN = 0.02

    fun evaluate(
        records: List<PropensityRecord>,
        targetProbProvider: (PropensityRecord) -> Double,
        targetDirectReward: (PropensityRecord) -> Double,
        maxImportanceWeight: Double = MAX_IMPORTANCE_WEIGHT,
    ): OpeSummary {
        val examined =
            records
                .filter { it.examined && it.observedReward != null }
                .sortedWith(compareBy<PropensityRecord> { it.token.emittedEpochMs }.thenBy { it.token.decisionId })
        if (examined.isEmpty()) return emptySummary("NO_EXAMINED_SAMPLES")

        var sumW = 0.0
        var sumW2 = 0.0
        var sumUnclippedIps = 0.0
        var sumClippedIps = 0.0
        var sumDr = 0.0
        var sumBase = 0.0
        val drTerms = DoubleArray(examined.size)

        for (i in examined.indices) {
            val rec = examined[i]
            val r = rec.observedReward!!.coerceIn(0.0, 1.0)
            val pLog = rec.token.pArm.coerceAtLeast(MIN_PROPENSITY)
            val pTarget = targetProbProvider(rec).coerceIn(0.0, 1.0)
            val rawW = pTarget / pLog
            val w = if (maxImportanceWeight.isFinite()) rawW.coerceAtMost(maxImportanceWeight) else rawW

            val rHatLogged = rec.token.predictedReward.coerceIn(0.0, 1.0)
            val rHatTarget = targetDirectReward(rec).coerceIn(0.0, 1.0)
            val drTerm = rHatTarget + w * (r - rHatLogged)

            sumW += w
            sumW2 += w * w
            sumUnclippedIps += rawW * r
            sumClippedIps += w * r
            sumDr += drTerm
            sumBase += r
            drTerms[i] = drTerm
        }

        val n = examined.size.toDouble()
        val ess = if (sumW2 > 0.0) (sumW * sumW) / sumW2 else 0.0
        val ips = sumUnclippedIps / n
        val snips = if (sumW > 0.0) sumClippedIps / sumW else 0.0
        val dr = sumDr / n
        val baseline = sumBase / n

        var sumSqDiff = 0.0
        for (v in drTerms) {
            val d = v - dr
            sumSqDiff += d * d
        }
        val se = if (examined.size > 1) sqrt((sumSqDiff / (n - 1.0)) / n) else Double.POSITIVE_INFINITY
        val lcb95 = dr - 1.96 * se

        val reason =
            when {
                ess < MIN_ESS_THRESHOLD -> "ESS_BELOW_THRESHOLD ($ess < $MIN_ESS_THRESHOLD)"
                lcb95 <= baseline + MIN_LIFT_MARGIN -> "LCB_NOT_ABOVE_BASELINE"
                else -> null
            }

        return OpeSummary(
            sampleCount = examined.size,
            effectiveSampleSize = ess,
            ipsEstimate = ips,
            snipsEstimate = snips,
            drEstimate = dr,
            drLowerConfidenceBound95 = lcb95,
            baselineEstimate = baseline,
            passedGuardrail = reason == null,
            rejectionReason = reason,
        )
    }

    private fun emptySummary(reason: String) = OpeSummary(0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, false, reason)
}