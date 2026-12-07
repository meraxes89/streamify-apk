package com.streamify.brain.affect

import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.SkipSemanticClass

internal data class ShadowExposureRecord(
    val trackId: String,
    val baseRank: Int,
    val shadowRank: Int,
    val affectDelta: Double,
    val wasLateralExit: Boolean,
    val wasMeamSuppressed: Boolean,
    val timestampMs: Long,
)

/**
 * On-device counterfactual evaluator + automatic regret watchdog.
 * Reuses base scores from [ScoringKernel] with zero duplicate graph diffusion.
 */
internal class AffectShadowEvaluator {
    private val ring = ArrayDeque<ShadowExposureRecord>()
    private val liveRegretWindow = ArrayDeque<Double>()
    private var stats = AffectShadowStats()
    private var circuitBreakerTripped = false
    private var circuitBreakerReason: String? = null
    private var consecutiveProbeStorms = 0
    private var safetyViolations = 0
    private var canaryActivatedAtMs: Long = 0L

    fun load(
        persisted: AffectShadowStats,
        breakerTripped: Boolean,
        breakerReason: String?,
    ) {
        stats = persisted
        canaryActivatedAtMs = persisted.canaryActivatedAtMs
        circuitBreakerTripped = breakerTripped
        circuitBreakerReason = breakerReason
    }

    fun toPersistedStats(): AffectShadowStats = stats
    fun isCircuitBroken(): Boolean = circuitBreakerTripped
    fun circuitBreakerReason(): String? = circuitBreakerReason
    fun safetyViolationCount(): Int = safetyViolations

    fun resetCircuitBreaker() {
        circuitBreakerTripped = false
        circuitBreakerReason = null
        consecutiveProbeStorms = 0
        liveRegretWindow.clear()
        if (stats.promotionStage == AffectPromotionStage.CIRCUIT_BROKEN) {
            stats = stats.copy(promotionStage = AffectPromotionStage.SHADOW_ONLY)
        }
    }

    fun clearLedger() {
        ring.clear()
        liveRegretWindow.clear()
        stats = AffectShadowStats()
        circuitBreakerTripped = false
        circuitBreakerReason = null
        consecutiveProbeStorms = 0
        safetyViolations = 0
    }

    fun effectiveWeight(configuredWeight: Float): Float {
        if (circuitBreakerTripped) return 0.0f
        return configuredWeight.coerceIn(0.0f, MAX_PSYCHOLOGY_WEIGHT)
    }

    fun recordSafetyViolation(reason: String) {
        safetyViolations++
        tripBreaker("safety_invariant:$reason")
    }

    fun recordEvaluationPass(
        baseRanked: List<RankedTrackItem>,
        affectUtilities: Map<String, Double>,
        lateralExitTrackIds: Set<String>,
        meamSuppressedTrackIds: Set<String>,
        nowEpochMs: Long,
        isPrivateSession: Boolean,
    ) {
        if (isPrivateSession || baseRanked.isEmpty()) return

        val candidateShadow = baseRanked.mapIndexed { idx, item ->
            val id = item.candidate.trackKey.value
            val delta = SHADOW_CANDIDATE_WEIGHT * (affectUtilities[id] ?: 0.0)
            Triple(id, idx, item.score + delta)
        }.sortedByDescending { it.third }

        val shadowRankByTrack = HashMap<String, Int>(candidateShadow.size)
        for (i in candidateShadow.indices) {
            shadowRankByTrack[candidateShadow[i].first] = i
        }

        val limit = minOf(20, baseRanked.size)
        for (baseIdx in 0 until limit) {
            val id = baseRanked[baseIdx].candidate.trackKey.value
            val sIdx = shadowRankByTrack[id] ?: baseIdx
            ring.addLast(
                ShadowExposureRecord(
                    trackId = id,
                    baseRank = baseIdx,
                    shadowRank = sIdx,
                    affectDelta = affectUtilities[id] ?: 0.0,
                    wasLateralExit = id in lateralExitTrackIds,
                    wasMeamSuppressed = id in meamSuppressedTrackIds,
                    timestampMs = nowEpochMs,
                ),
            )
            while (ring.size > MAX_SHADOW_EXPOSURES) ring.removeFirst()
        }
    }

    fun recordOutcome(
        trackId: String,
        isPositiveCompletion: Boolean,
        isRegretSkip: Boolean,
        isMeamAmbush: Boolean,
        skipClass: SkipSemanticClass?,
        nowEpochMs: Long,
        liveWeightActive: Boolean,
    ) {
        // Ignore environmental / handoff / offline skips in counterfactual attribution
        if (skipClass == SkipSemanticClass.SOCIAL_MISMATCH ||
            skipClass == SkipSemanticClass.VOCAL_ENTRY_SHIELD ||
            skipClass == SkipSemanticClass.OFFLINE_INTERRUPTION
        ) {
            return
        }

        val match = ring.lastOrNull {
            it.trackId == trackId && (nowEpochMs - it.timestampMs) <= OUTCOME_WINDOW_MS
        } ?: return

        val baseTop10 = match.baseRank < 10
        val shadowTop10 = match.shadowRank < 10
        val baseRankWeight = if (baseTop10) 1.0 / (1.0 + match.baseRank.toDouble() * 0.25) else 0.0
        val shadowRankWeight = if (shadowTop10) 1.0 / (1.0 + match.shadowRank.toDouble() * 0.25) else 0.0
        val weight = maxOf(baseRankWeight, shadowRankWeight)

        val baseRegretAdd = if (baseTop10 && isRegretSkip) baseRankWeight else 0.0
        val shadowRegretAdd = if (shadowTop10 && isRegretSkip) shadowRankWeight else 0.0

        val basePosAdd = if (match.baseRank <= match.shadowRank && isPositiveCompletion) 1.0 else 0.0
        val shadowPosAdd = if (match.shadowRank < match.baseRank && isPositiveCompletion) 1.0 else 0.0

        val latOffered = if (match.wasLateralExit) 1 else 0
        val latAcc = if (match.wasLateralExit && isPositiveCompletion) 1 else 0

        val baseAmb = if (baseTop10 && isMeamAmbush) 1 else 0
        val shadowAmb = if (shadowTop10 && isMeamAmbush && !match.wasMeamSuppressed) 1 else 0

        stats = stats.copy(
            matchedShadowOutcomes = stats.matchedShadowOutcomes + 1,
            baseRegretWeightedSum = stats.baseRegretWeightedSum + baseRegretAdd,
            shadowRegretWeightedSum = stats.shadowRegretWeightedSum + shadowRegretAdd,
            regretWeightTotal = stats.regretWeightTotal + weight,
            basePositiveSum = stats.basePositiveSum + basePosAdd,
            shadowPositiveSum = stats.shadowPositiveSum + shadowPosAdd,
            positiveCount = stats.positiveCount + 1,
            lateralOffered = stats.lateralOffered + latOffered,
            lateralAccepted = stats.lateralAccepted + latAcc,
            baseMeamAmbushes = stats.baseMeamAmbushes + baseAmb,
            shadowMeamAmbushes = stats.shadowMeamAmbushes + shadowAmb,
        )

        if (liveWeightActive) {
            liveRegretWindow.addLast(if (isRegretSkip) 1.0 else 0.0)
            while (liveRegretWindow.size > 30) liveRegretWindow.removeFirst()
            if (liveRegretWindow.size >= 30) {
                val liveRegret = liveRegretWindow.average()
                val baseRate = baseRegretRate().toDouble()
                if (liveRegret > baseRate + 0.04) {
                    tripBreaker("live_regret_spike:${((liveRegret - baseRate) * 100).toInt()}pp")
                }
            }
        }
        evaluatePromotionReadiness(nowEpochMs)
    }

    fun recordSessionClosed(
        isPrivateSession: Boolean,
        isHardQuarantined: Boolean,
        probeTriggeredStorm: Boolean,
        nowEpochMs: Long,
    ) {
        if (isPrivateSession || isHardQuarantined) return
        if (probeTriggeredStorm) {
            consecutiveProbeStorms++
            if (consecutiveProbeStorms >= 2) {
                tripBreaker("consecutive_lateral_probe_storms")
            }
        } else {
            consecutiveProbeStorms = 0
        }
        stats = stats.copy(eligibleSessionsObserved = stats.eligibleSessionsObserved + 1)
        evaluatePromotionReadiness(nowEpochMs)
    }

    fun baseRegretRate(): Float =
        if (stats.regretWeightTotal > 0.0) (stats.baseRegretWeightedSum / stats.regretWeightTotal).toFloat() else 0f

    fun shadowRegretRate(): Float =
        if (stats.regretWeightTotal > 0.0) (stats.shadowRegretWeightedSum / stats.regretWeightTotal).toFloat() else 0f

    fun shadowPositiveLift(): Float =
        if (stats.positiveCount > 0) ((stats.shadowPositiveSum - stats.basePositiveSum) / stats.positiveCount).toFloat() else 0f

    fun lateralExitAcceptRate(): Float =
        if (stats.lateralOffered > 0) (stats.lateralAccepted.toFloat() / stats.lateralOffered.toFloat()) else 0f

    private fun evaluatePromotionReadiness(nowEpochMs: Long) {
        if (circuitBreakerTripped) {
            stats = stats.copy(promotionStage = AffectPromotionStage.CIRCUIT_BROKEN)
            return
        }
        val meetsCriteria = stats.eligibleSessionsObserved >= 40 &&
            stats.matchedShadowOutcomes >= 250 &&
            shadowRegretRate() <= baseRegretRate() - 0.015f &&
            shadowPositiveLift() >= 0.02f &&
            safetyViolations == 0 &&
            stats.shadowMeamAmbushes <= stats.baseMeamAmbushes

        if (!meetsCriteria) return
        val nextStage = when (stats.promotionStage) {
            AffectPromotionStage.SHADOW_ONLY -> {
                canaryActivatedAtMs = nowEpochMs
                AffectPromotionStage.CANARY_15
            }
            AffectPromotionStage.CANARY_15 -> {
                if (nowEpochMs - canaryActivatedAtMs >= FOURTEEN_DAYS_MS) {
                    canaryActivatedAtMs = nowEpochMs
                    AffectPromotionStage.STANDARD_30
                } else {
                    AffectPromotionStage.CANARY_15
                }
            }
            AffectPromotionStage.STANDARD_30 -> {
                if (nowEpochMs - canaryActivatedAtMs >= FOURTEEN_DAYS_MS) {
                    AffectPromotionStage.MAX_45
                } else {
                    AffectPromotionStage.STANDARD_30
                }
            }
            AffectPromotionStage.MAX_45, AffectPromotionStage.CIRCUIT_BROKEN -> stats.promotionStage
        }
        stats = stats.copy(promotionStage = nextStage, canaryActivatedAtMs = canaryActivatedAtMs)
    }

    private fun tripBreaker(reason: String) {
        circuitBreakerTripped = true
        circuitBreakerReason = reason
        stats = stats.copy(promotionStage = AffectPromotionStage.CIRCUIT_BROKEN)
    }

    companion object {
        private const val MAX_SHADOW_EXPOSURES = 128
        private const val SHADOW_CANDIDATE_WEIGHT = 0.25
        private const val MAX_PSYCHOLOGY_WEIGHT = 0.45f
        private const val OUTCOME_WINDOW_MS = 60L * 60_000L
        private const val FOURTEEN_DAYS_MS = 14L * 86_400_000L
    }
}
