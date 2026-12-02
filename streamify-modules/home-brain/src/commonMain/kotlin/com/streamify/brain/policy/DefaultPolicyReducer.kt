package com.streamify.brain.policy

import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.Signal
import com.streamify.brain.config.HomeBrainConfig
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

internal object DefaultPolicyReducer : PolicyReducer {
    private const val MS_PER_DAY = 86_400_000.0
    private const val SESSION_GAP_MS = 25 * 60_000L

    override fun fold(
        current: LearnedUserPolicy,
        event: AttributedSignal,
        config: HomeBrainConfig,
    ): LearnedUserPolicy {
        if (event.isUtilitySession) return current

        val signal = event.signal
        val nowMs = signal.atEpochMs
        val metaHalfLife = config.adaptation.metaHalfLifeDays.coerceAtLeast(7.0)
        val maxDeltaN = config.adaptation.maxSessionObservationDelta.coerceAtLeast(1.0)

        var next = current
        val isNewSession = next.currentSessionIdEpochMs == 0L ||
            (nowMs - next.currentSessionIdEpochMs) > SESSION_GAP_MS
        if (isNewSession) {
            next = next.copy(
                currentSessionIdEpochMs = nowMs,
                currentSessionDeltaN = 0.0,
            )
        }

        val token = event.attribution
        var deltaNUsed = next.currentSessionDeltaN
        var attributedSessions = next.attributedSessions
        var lastAttributedSessionMs = next.lastAttributedSessionEpochMs

        var poolStats = next.poolStats.toMutableMap()
        var strategyStats = next.strategyStats.toMutableMap()
        var cardTapRate = next.cardTapRate
        var gauge7d = next.engagementGauge7d
        var gauge30d = next.engagementGauge30d

        if (token != null && deltaNUsed < maxDeltaN) {
            val outcome = evaluateAttributedOutcome(signal)
            if (outcome != null) {
                val (reward, baseWeight) = outcome
                val examProb = 1.0 / (ln((token.rankPosition.coerceAtLeast(0) + 2).toDouble()) / ln(2.0))
                val debiasedWeight = min(maxDeltaN - deltaNUsed, (baseWeight / examProb).coerceIn(0.15, 2.5))
                if (debiasedWeight > 0.0) {
                    val prevPool = poolStats[token.poolBucket] ?: BetaStat()
                    poolStats[token.poolBucket] = updateBeta(
                        stat = prevPool,
                        reward = reward,
                        weight = debiasedWeight,
                        nowMs = nowMs,
                        halfLifeDays = metaHalfLife,
                    )

                    val prevStrat = strategyStats[token.primaryRankSource] ?: BetaStat()
                    strategyStats[token.primaryRankSource] = updateBeta(
                        stat = prevStrat,
                        reward = reward,
                        weight = debiasedWeight,
                        nowMs = nowMs,
                        halfLifeDays = metaHalfLife,
                    )

                    deltaNUsed += debiasedWeight
                    if (lastAttributedSessionMs == 0L || (nowMs - lastAttributedSessionMs) > SESSION_GAP_MS) {
                        attributedSessions += 1
                        lastAttributedSessionMs = nowMs
                    }
                }

                when (signal) {
                    is Signal.Impressed -> {
                        cardTapRate = updateBeta(cardTapRate, reward = 0.0, weight = 0.25, nowMs = nowMs, halfLifeDays = metaHalfLife)
                    }
                    is Signal.Played -> {
                        cardTapRate = updateBeta(cardTapRate, reward = 1.0, weight = 1.0, nowMs = nowMs, halfLifeDays = metaHalfLife)
                        val played30s = if (signal.playedMs >= 30_000L) 1.0 else 0.0
                        gauge7d = updateBeta(gauge7d, reward = played30s, weight = 1.0, nowMs = nowMs, halfLifeDays = 7.0)
                        gauge30d = updateBeta(gauge30d, reward = played30s, weight = 1.0, nowMs = nowMs, halfLifeDays = 30.0)
                    }
                    is Signal.Skipped -> {
                        gauge7d = updateBeta(gauge7d, reward = 0.0, weight = 1.0, nowMs = nowMs, halfLifeDays = 7.0)
                        gauge30d = updateBeta(gauge30d, reward = 0.0, weight = 1.0, nowMs = nowMs, halfLifeDays = 30.0)
                    }
                    else -> Unit
                }
            }
        }

        // Satiation isolation: only system-surfaced or autoplay exposures update satiation stats
        var recentRepeat = next.recentRepeatCompletion
        var restedFamiliar = next.restedFamiliarCompletion
        var autoplayEng = next.autoplayEngagement
        var memoryMix = next.memoryHorizonMix

        when (signal) {
            is Signal.Played -> {
                val ratio = if (signal.durationMs > 0L) signal.playedMs.toDouble() / signal.durationMs else 0.0
                val completed = if (ratio >= 0.75 || signal.playedMs >= 30_000L) 1.0 else 0.0
                val isSystemSurfaced = signal.initiationSource == InitiationSource.HOME_SHELF ||
                    signal.initiationSource == InitiationSource.RADIO ||
                    signal.initiationSource == InitiationSource.AUTOPLAY ||
                    token != null

                if (isSystemSurfaced && event.isRecentRepeatExposure) {
                    recentRepeat = updateBeta(recentRepeat, reward = completed, weight = 1.0, nowMs = nowMs, halfLifeDays = metaHalfLife)
                } else if (isSystemSurfaced && event.isRestedFamiliarPlay) {
                    restedFamiliar = updateBeta(restedFamiliar, reward = completed, weight = 1.0, nowMs = nowMs, halfLifeDays = metaHalfLife)
                }

                if (signal.initiationSource == InitiationSource.AUTOPLAY) {
                    val activeSignal = if (signal.seekBackCount > 0 || signal.engagedLyrics) 1.0 else 0.5 * completed
                    autoplayEng = updateBeta(autoplayEng, reward = activeSignal, weight = 0.5, nowMs = nowMs, halfLifeDays = metaHalfLife)
                }

                if (completed > 0.5) {
                    val oldReward = if (event.isOldTrackReengagement) 1.0 else 0.0
                    memoryMix = updateBeta(memoryMix, reward = oldReward, weight = 0.5, nowMs = nowMs, halfLifeDays = metaHalfLife)
                }
            }
            is Signal.Skipped -> {
                val isSystemSurfaced = signal.initiationSource == InitiationSource.HOME_SHELF ||
                    signal.initiationSource == InitiationSource.RADIO ||
                    signal.initiationSource == InitiationSource.AUTOPLAY ||
                    token != null
                if (isSystemSurfaced && event.isRecentRepeatExposure) {
                    recentRepeat = updateBeta(recentRepeat, reward = 0.0, weight = 1.0, nowMs = nowMs, halfLifeDays = metaHalfLife)
                } else if (isSystemSurfaced && event.isRestedFamiliarPlay) {
                    restedFamiliar = updateBeta(restedFamiliar, reward = 0.0, weight = 1.0, nowMs = nowMs, halfLifeDays = metaHalfLife)
                }
                if (signal.initiationSource == InitiationSource.AUTOPLAY) {
                    autoplayEng = updateBeta(autoplayEng, reward = 1.0, weight = 1.0, nowMs = nowMs, halfLifeDays = metaHalfLife)
                }
            }
            else -> Unit
        }

        var result = next.copy(
            attributedSessions = attributedSessions,
            lastAttributedSessionEpochMs = lastAttributedSessionMs,
            currentSessionDeltaN = deltaNUsed,
            memoryHorizonMix = memoryMix,
            poolStats = poolStats,
            strategyStats = strategyStats,
            recentRepeatCompletion = recentRepeat,
            restedFamiliarCompletion = restedFamiliar,
            cardTapRate = cardTapRate,
            autoplayEngagement = autoplayEng,
            engagementGauge7d = gauge7d,
            engagementGauge30d = gauge30d,
        )

        // Self-healing regret watchdog: 7d vs 30d engagement drop > regretDropThreshold -> 50% prior damping
        if (result.engagementGauge7d.totalCount >= 8.0 && result.engagementGauge30d.totalCount >= 20.0) {
            val rate7d = result.engagementGauge7d.alpha / result.engagementGauge7d.totalCount
            val rate30d = result.engagementGauge30d.alpha / result.engagementGauge30d.totalCount
            if (rate30d > 0.15 && (rate30d - rate7d) / rate30d > config.adaptation.regretDropThreshold) {
                result = dampLearnedPolicy(result)
            }
        }

        return result
    }

    internal fun dampLearnedPolicy(policy: LearnedUserPolicy): LearnedUserPolicy {
        fun damp(s: BetaStat): BetaStat = s.copy(alpha = s.alpha * 0.5, beta = s.beta * 0.5)
        return policy.copy(
            memoryHorizonMix = damp(policy.memoryHorizonMix),
            poolStats = policy.poolStats.mapValues { (_, v) -> damp(v) },
            strategyStats = policy.strategyStats.mapValues { (_, v) -> damp(v) },
            recentRepeatCompletion = damp(policy.recentRepeatCompletion),
            restedFamiliarCompletion = damp(policy.restedFamiliarCompletion),
            cardTapRate = damp(policy.cardTapRate),
            autoplayEngagement = damp(policy.autoplayEngagement),
            engagementGauge7d = policy.engagementGauge30d,
            regressionDampCount = policy.regressionDampCount + 1,
        )
    }

    internal fun evaluateAttributedOutcome(signal: Signal): Pair<Double, Double>? = when (signal) {
        is Signal.Vetoed -> 0.0 to 1.0
        is Signal.Impressed -> {
            if (signal.visibleFraction >= 0.5f) 0.0 to 0.25 else null
        }
        is Signal.Skipped -> {
            val r = if (signal.playedMs < 15_000L) 0.05 else 0.40
            r to 1.0
        }
        is Signal.Played -> {
            val ratio = if (signal.durationMs > 0L) signal.playedMs.toDouble() / signal.durationMs else 0.0
            val r = when {
                signal.seekBackCount > 0 || signal.engagedLyrics -> 1.0
                ratio >= 0.80 -> 0.85
                signal.playedMs >= 30_000L || ratio >= 0.30 -> 0.60
                else -> 0.20
            }
            r to 1.0
        }
        is Signal.Liked -> if (signal.isLiked) 1.0 to 1.0 else 0.1 to 0.5
        is Signal.QueuePromoted -> 1.0 to 1.0
        else -> null
    }

    private fun updateBeta(
        stat: BetaStat,
        reward: Double,
        weight: Double,
        nowMs: Long,
        halfLifeDays: Double,
    ): BetaStat {
        val clampedReward = reward.coerceIn(0.0, 1.0)
        val gamma = if (stat.lastUpdatedEpochMs > 0L && nowMs > stat.lastUpdatedEpochMs) {
            val dtDays = (nowMs - stat.lastUpdatedEpochMs) / MS_PER_DAY
            0.5.pow(dtDays / halfLifeDays)
        } else {
            1.0
        }
        return BetaStat(
            alpha = stat.alpha * gamma + clampedReward * weight,
            beta = stat.beta * gamma + (1.0 - clampedReward) * weight,
            lastUpdatedEpochMs = max(stat.lastUpdatedEpochMs, nowMs),
        )
    }
}
