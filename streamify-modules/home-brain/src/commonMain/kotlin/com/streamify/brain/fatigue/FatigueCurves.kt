package com.streamify.brain.fatigue

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/**
 * Pure-Kotlin smooth satiation & Berlyne novelty curves replacing hard cliffs in [FatigueEngine].
 */
object FatigueCurves {
    /**
     * Exponential echo refractory: `1 - alpha * exp(-dt / tau)` floored at [floor].
     */
    fun echoRefractory(
        deltaMs: Long,
        tauMs: Double,
        alpha: Double = 0.90,
        floor: Double = 0.05,
    ): Double {
        if (tauMs <= 0.0) return 1.0
        val dt = max(0L, deltaMs).toDouble()
        val raw = 1.0 - alpha.coerceIn(0.0, 1.0) * exp(-dt / tauMs)
        return raw.coerceIn(floor.coerceIn(0.0, 1.0), 1.0)
    }

    /**
     * Inverted-U overplay curve over decayed play count `nEff`.
     * Returns `1.0` at `nEff <= 0` so unplayed items are never penalized.
     */
    fun overplayInvertedU(
        nEff: Double,
        muOver: Double = 1.1,
        sigmaOver: Double = 0.85,
    ): Double {
        if (nEff <= 0.0) return 1.0
        val s = sigmaOver.coerceAtLeast(0.1)
        val diff = ln(1.0 + nEff) - muOver
        return exp(-(diff * diff) / (2.0 * s * s)).coerceIn(0.05, 1.0)
    }

    /**
     * Capped impression fatigue over examined-only ignored exposures:
     * `exp(-lambdaImp * max(0, eIgnored - e0))`, floored at [floor].
     */
    fun impressionDecay(
        eIgnored: Double,
        e0: Double = 1.0,
        lambdaImp: Double = 0.28,
        floor: Double = 0.15,
    ): Double {
        val excess = max(0.0, eIgnored - e0.coerceAtLeast(0.0))
        if (excess <= 0.0) return 1.0
        return exp(-lambdaImp.coerceAtLeast(0.0) * excess).coerceIn(floor.coerceIn(0.0, 1.0), 1.0)
    }

    /**
     * Berlyne novelty sweet-spot curve over similarity `sim` in `[0, 1]`.
     */
    fun noveltySweetSpot(
        similarity: Double,
        muNovelty: Double = 0.55,
        sigmaNovelty: Double = 0.25,
    ): Double {
        val sim = similarity.coerceIn(0.0, 1.0)
        val s = sigmaNovelty.coerceAtLeast(0.05)
        val diff = sim - muNovelty.coerceIn(0.0, 1.0)
        return exp(-(diff * diff) / (2.0 * s * s)).coerceIn(0.0, 1.0)
    }
}