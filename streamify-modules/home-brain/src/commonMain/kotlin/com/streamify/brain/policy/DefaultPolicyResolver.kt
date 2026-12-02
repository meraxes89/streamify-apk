package com.streamify.brain.policy

import com.streamify.brain.api.SlotPool
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.config.SlotRule
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal object DefaultPolicyResolver : PolicyResolver {
    override fun resolve(
        config: HomeBrainConfig,
        learned: LearnedUserPolicy,
        sessionModes: SessionModeDistribution,
        seed: Long,
    ): EffectivePolicy {
        val strength = config.adaptation.adaptationStrength.coerceIn(0.0, 1.0)
        val warmUpReady = learned.attributedSessions >= config.adaptation.coldStartMinSessions

        if (strength <= 0.0 || !warmUpReady) {
            return EffectivePolicy(
                policyHash = "static-v1",
                isAdapted = false,
                memoryHorizonMix = 0.5,
                rankingWeights = config.ranking,
                fatiguePolicy = config.fatigue,
                autoplayInitiationMultiplier = config.weights.autoplayInitiationMultiplier,
                quickPicksShelf = config.quickPicksShelf,
                sessionModes = sessionModes,
            )
        }

        val n0 = config.adaptation.priorStrength.coerceAtLeast(1.0)

        // 1. Dual-basis memory mix (0.0 = fast 4d, 1.0 = slow 45d)
        val memMix = blend(
            base = 0.5,
            target = shrunkPosterior(learned.memoryHorizonMix, prior = 0.5, priorStrength = n0),
            strength = strength,
        ).coerceIn(0.0, 1.0)

        // 2. Pool ratios with closed simplex floor/ceiling projection
        val defaultRatios = defaultPoolRatios(config)
        val rawPoolScores = SlotPool.entries.associateWith { pool ->
            val stat = learned.poolStats[pool] ?: BetaStat()
            val base = defaultRatios[pool] ?: 0.33
            val posterior = shrunkPosterior(stat, prior = 0.5, priorStrength = n0)
            val lift = (posterior / 0.5).coerceIn(0.5, 1.8)
            blend(base, base * lift, strength)
        }
        val projectedPools = projectPoolSimplex(rawPoolScores, config)
        val updatedQuickPicks = config.quickPicksShelf.copy(
            slotRules = config.quickPicksShelf.slotRules.map { rule ->
                rule.copy(ratio = projectedPools[rule.pool] ?: rule.ratio)
            },
        )

        // 3. RankingWeights multipliers clamped to [0.4x, 1.8x]
        val minMult = config.adaptation.rankingMultiplierMin
        val maxMult = config.adaptation.rankingMultiplierMax
        fun adaptedWeight(base: Double, source: RankSource): Double {
            val stat = learned.strategyStats[source] ?: BetaStat()
            val posterior = shrunkPosterior(stat, prior = 0.5, priorStrength = n0)
            val mult = (posterior / 0.5).coerceIn(minMult, maxMult)
            return blend(base, base * mult, strength)
        }

        val updatedRanking = config.ranking.copy(
            circadianLift = adaptedWeight(config.ranking.circadianLift, RankSource.CIRCADIAN),
            regionalFreshness = adaptedWeight(config.ranking.regionalFreshness, RankSource.REGIONAL_CHART),
            freshArtistDiscovery = adaptedWeight(config.ranking.freshArtistDiscovery, RankSource.FRESH_ARTIST),
            relatedArtistBridge = adaptedWeight(config.ranking.relatedArtistBridge, RankSource.RELATED_ARTIST),
            trackRadioBridge = adaptedWeight(config.ranking.trackRadioBridge, RankSource.TRACK_RADIO),
        )

        // 4. Satiation cooldown & overplay curve
        val cRecent = shrunkPosterior(learned.recentRepeatCompletion, prior = 0.75, priorStrength = 15.0)
        val cBase = max(shrunkPosterior(learned.restedFamiliarCompletion, prior = 0.75, priorStrength = 15.0), 0.15)
        val rho = (cRecent / cBase).coerceIn(0.5, 1.2)
        val targetCooldownHours = when {
            rho >= 0.95 -> 1.5
            rho <= 0.65 -> 24.0
            else -> {
                val t = (0.95 - rho) / 0.30
                1.5 + t * (24.0 - 1.5)
            }
        }
        val targetOverplay = when {
            rho >= 0.95 -> 8
            rho <= 0.65 -> 2
            else -> (8 - ((0.95 - rho) / 0.30) * 6.0).roundToInt().coerceIn(2, 8)
        }

        // 5. Adaptive mute threshold from baseline card tap rate
        val pTap = shrunkPosterior(learned.cardTapRate, prior = 0.08, priorStrength = n0).coerceIn(0.01, 0.50)
        val targetMuteCount = max(
            config.fatigue.maxIgnoredImpressionsBeforeMute,
            (ln(0.10) / ln(1.0 - pTap)).roundToInt().coerceIn(3, 24),
        )

        val updatedFatigue = config.fatigue.copy(
            recentPlayCooldownHours = blend(config.fatigue.recentPlayCooldownHours, targetCooldownHours, strength),
            overplaySoftThreshold = blend(
                config.fatigue.overplaySoftThreshold.toDouble(),
                targetOverplay.toDouble(),
                strength,
            ).roundToInt().coerceIn(2, 10),
            maxIgnoredImpressionsBeforeMute = blend(
                config.fatigue.maxIgnoredImpressionsBeforeMute.toDouble(),
                targetMuteCount.toDouble(),
                strength,
            ).roundToInt().coerceIn(3, 24),
        )

        // 6. Autoplay engagement calibration
        val autoplayEng = shrunkPosterior(learned.autoplayEngagement, prior = 0.5, priorStrength = n0)
        val targetAutoplayMult = (0.15 + autoplayEng * (0.55 - 0.15)).coerceIn(0.15, 0.55)
        val updatedAutoplayMult = blend(config.weights.autoplayInitiationMultiplier, targetAutoplayMult, strength)

        val hashInput = "${learned.attributedSessions}:${(memMix * 100).roundToInt()}:${(rho * 100).roundToInt()}"
        return EffectivePolicy(
            policyHash = "adapted-${hashInput.hashCode().toUInt().toString(16)}",
            isAdapted = true,
            memoryHorizonMix = memMix,
            rankingWeights = updatedRanking,
            fatiguePolicy = updatedFatigue,
            autoplayInitiationMultiplier = updatedAutoplayMult,
            quickPicksShelf = updatedQuickPicks,
            sessionModes = sessionModes,
        )
    }

    internal fun projectPoolSimplex(
        raw: Map<SlotPool, Double>,
        config: HomeBrainConfig,
    ): Map<SlotPool, Double> {
        val bounds = mapOf(
            SlotPool.FAMILIAR to (config.adaptation.familiarMinRatio to config.adaptation.familiarMaxRatio),
            SlotPool.DISCOVERY to (config.adaptation.discoveryMinRatio to config.adaptation.discoveryMaxRatio),
            SlotPool.FRESHNESS to (config.adaptation.freshnessMinRatio to config.adaptation.freshnessMaxRatio),
        )
        val sumRaw = raw.values.sum().takeIf { it > 0.0 } ?: 1.0
        val current = SlotPool.entries.associateWith { pool ->
            val (lo, hi) = bounds.getValue(pool)
            ((raw[pool] ?: 0.33) / sumRaw).coerceIn(lo, hi)
        }.toMutableMap()

        // Iterative bounded renormalization so all ratios stay within [lo, hi] and sum to 1.0
        repeat(8) {
            val total = current.values.sum()
            val diff = 1.0 - total
            if (abs(diff) < 1e-6) return current
            val adjustable = current.keys.filter { pool ->
                val (lo, hi) = bounds.getValue(pool)
                if (diff > 0) current.getValue(pool) < hi - 1e-6 else current.getValue(pool) > lo + 1e-6
            }
            if (adjustable.isEmpty()) return current
            val step = diff / adjustable.size
            for (pool in adjustable) {
                val (lo, hi) = bounds.getValue(pool)
                current[pool] = (current.getValue(pool) + step).coerceIn(lo, hi)
            }
        }
        return current
    }

    private fun defaultPoolRatios(config: HomeBrainConfig): Map<SlotPool, Double> {
        val rules: List<SlotRule> = config.quickPicksShelf.slotRules
        return if (rules.isEmpty()) {
            mapOf(SlotPool.FAMILIAR to 0.55, SlotPool.DISCOVERY to 0.28, SlotPool.FRESHNESS to 0.17)
        } else {
            rules.associate { it.pool to it.ratio }
        }
    }

    private fun shrunkPosterior(stat: BetaStat, prior: Double, priorStrength: Double): Double {
        val nEff = stat.totalCount
        return (priorStrength * prior + stat.alpha) / (priorStrength + nEff)
    }

    private fun blend(base: Double, target: Double, strength: Double): Double =
        base + (target - base) * strength
}
