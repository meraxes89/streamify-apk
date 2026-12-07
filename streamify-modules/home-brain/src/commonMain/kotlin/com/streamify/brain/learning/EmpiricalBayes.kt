package com.streamify.brain.learning

import kotlin.math.exp
import kotlin.math.max

/**
 * Pure-Kotlin Empirical Bayes posterior estimator with exponential time-decay.
 * Shrinks sparse personal observations toward a public/neutral prior:
 *   `posterior = (sum_i(w_i * r_i) + kappa * prior) / (sum_i(w_i) + kappa)`
 */
object EmpiricalBayes {
    const val DEFAULT_ARTIST_KAPPA = 3.0
    const val DEFAULT_GENRE_KAPPA = 5.0
    const val DEFAULT_TRACK_KAPPA = 2.0
    const val NEUTRAL_PRIOR = 0.5

    fun posteriorMean(
        weightedRewardSum: Double,
        totalWeight: Double,
        prior: Double,
        kappa: Double,
    ): Double {
        val k = kappa.coerceAtLeast(0.0)
        val w = totalWeight.coerceAtLeast(0.0)
        val denom = w + k
        if (denom <= 0.0) return prior.coerceIn(0.0, 1.0)
        return ((weightedRewardSum + k * prior.coerceIn(0.0, 1.0)) / denom).coerceIn(0.0, 1.0)
    }

    fun decayWeight(
        ageMs: Long,
        horizonMs: Long,
    ): Double {
        if (horizonMs <= 0L) return 1.0
        val clampedAge = max(0L, ageMs).toDouble()
        return exp(-clampedAge / horizonMs.toDouble())
    }
}