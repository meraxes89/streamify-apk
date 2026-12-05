package com.streamify.brain.affect

import kotlin.math.exp

internal data class GoalUtilityParams(
    val optimalFamiliarity: Double,
    val spread: Double,
    val satiationPenalty: Double,
    val nostalgiaWeight: Double,
)

/**
 * One unified Wundt curve. [FatigueEngine] remains the single owner of short-term satiation;
 * this utility consumes it and never applies its own recency penalty, so familiarity is not
 * double-counted.
 */
internal object OptimalArousalUtility {
    fun params(goal: RegulationGoal): GoalUtilityParams = when (goal) {
        RegulationGoal.FOCUS -> GoalUtilityParams(0.85, 0.20, 0.35, 0.15)
        RegulationGoal.COMFORT -> GoalUtilityParams(0.78, 0.25, 0.55, 0.35)
        RegulationGoal.ENERGIZE -> GoalUtilityParams(0.60, 0.30, 0.70, 0.20)
        RegulationGoal.EXPLORE -> GoalUtilityParams(0.25, 0.25, 0.90, 0.10)
        RegulationGoal.CATHARSIS -> GoalUtilityParams(0.75, 0.25, 0.45, 0.25)
    }

    /** Effective arousal position: long-term familiarity tempered by short-term satiation. */
    fun effectiveArousalPosition(
        longTermFamiliarity: Double,
        shortTermSatiation: Double,
    ): Double = (longTermFamiliarity * (1.0 - 0.5 * shortTermSatiation)).coerceIn(0.0, 1.0)

    /**
     * Goal-conditioned inverted-U utility. Positive means the candidate sits near this goal's
     * sweet spot; negative means it is either too stale or too alien for the goal.
     */
    fun utility(
        longTermFamiliarity: Double,
        shortTermSatiation: Double,
        goal: RegulationGoal,
        nostalgiaBoost: Double,
    ): Double {
        val params = params(goal)
        // Satiation moves the effective position once, scaled by the goal's tolerance. The
        // FatigueEngine multiplier outside this utility remains the only multiplicative
        // satiation penalty, so familiarity is never penalized twice.
        val s = shortTermSatiation.coerceIn(0.0, 1.0)
        val u = (longTermFamiliarity * (1.0 - 0.5 * params.satiationPenalty * s)).coerceIn(0.0, 1.0)
        val distance = u - params.optimalFamiliarity
        val invertedU = exp(-(distance * distance) / (2.0 * params.spread * params.spread))
        val nostalgiaBonus = params.nostalgiaWeight * nostalgiaBoost.coerceIn(0.0, 1.0)
        return (invertedU + nostalgiaBonus).coerceIn(-1.0, 1.0)
    }
}
