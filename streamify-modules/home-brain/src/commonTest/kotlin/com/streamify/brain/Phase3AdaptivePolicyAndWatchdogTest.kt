package com.streamify.brain

import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.config.PolicyAdaptationConfig
import com.streamify.brain.policy.AttributedSignal
import com.streamify.brain.policy.AttributionToken
import com.streamify.brain.policy.BetaStat
import com.streamify.brain.policy.DefaultPolicyReducer
import com.streamify.brain.policy.DefaultPolicyResolver
import com.streamify.brain.policy.LearnedUserPolicy
import com.streamify.brain.policy.RankSource
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Phase3AdaptivePolicyAndWatchdogTest {

    @Test
    fun adaptedPoolRatiosRespectClosedSimplexFloorsAndRankingBounds() {
        val config = HomeBrainConfig(
            adaptation = PolicyAdaptationConfig(adaptationStrength = 1.0, coldStartMinSessions = 15),
        )
        val learned = LearnedUserPolicy(
            attributedSessions = 30,
            poolStats = mapOf(
                SlotPool.FAMILIAR to BetaStat(alpha = 2.0, beta = 60.0),
                SlotPool.DISCOVERY to BetaStat(alpha = 80.0, beta = 5.0),
                SlotPool.FRESHNESS to BetaStat(alpha = 1.0, beta = 50.0),
            ),
            strategyStats = mapOf(
                RankSource.FRESH_ARTIST to BetaStat(alpha = 90.0, beta = 2.0),
                RankSource.REGIONAL_CHART to BetaStat(alpha = 1.0, beta = 80.0),
            ),
        )
        val effective = DefaultPolicyResolver.resolve(config, learned)
        assertTrue(effective.isAdapted)

        val ratios = effective.quickPicksShelf.slotRules.associate { it.pool to it.ratio }
        val sum = ratios.values.sum()
        assertTrue(abs(sum - 1.0) < 1e-5, "Projected pool ratios must sum to 1.0")
        assertTrue((ratios[SlotPool.FAMILIAR] ?: 0.0) >= config.adaptation.familiarMinRatio - 1e-6)
        assertTrue((ratios[SlotPool.DISCOVERY] ?: 0.0) <= config.adaptation.discoveryMaxRatio + 1e-6)
        assertTrue((ratios[SlotPool.FRESHNESS] ?: 0.0) >= config.adaptation.freshnessMinRatio - 1e-6)

        assertTrue(effective.rankingWeights.freshArtistDiscovery <= config.ranking.freshArtistDiscovery * 1.80 + 1e-6)
        assertTrue(effective.rankingWeights.regionalFreshness >= config.ranking.regionalFreshness * 0.40 - 1e-6)
    }

    @Test
    fun satiationCalibratesCooldownForComfortLoopersAndFastFatiguers() {
        val config = HomeBrainConfig(
            adaptation = PolicyAdaptationConfig(adaptationStrength = 1.0, coldStartMinSessions = 15),
        )
        val comfortLooper = LearnedUserPolicy(
            attributedSessions = 25,
            recentRepeatCompletion = BetaStat(alpha = 40.0, beta = 2.0),
            restedFamiliarCompletion = BetaStat(alpha = 40.0, beta = 2.0),
        )
        val fastFatiguer = LearnedUserPolicy(
            attributedSessions = 25,
            recentRepeatCompletion = BetaStat(alpha = 2.0, beta = 40.0),
            restedFamiliarCompletion = BetaStat(alpha = 40.0, beta = 2.0),
        )

        val looperPolicy = DefaultPolicyResolver.resolve(config, comfortLooper)
        val fatiguerPolicy = DefaultPolicyResolver.resolve(config, fastFatiguer)

        assertTrue(looperPolicy.fatiguePolicy.recentPlayCooldownHours < config.fatigue.recentPlayCooldownHours)
        assertTrue(looperPolicy.fatiguePolicy.overplaySoftThreshold >= config.fatigue.overplaySoftThreshold)
        assertTrue(fatiguerPolicy.fatiguePolicy.recentPlayCooldownHours > looperPolicy.fatiguePolicy.recentPlayCooldownHours)
        assertTrue(fatiguerPolicy.fatiguePolicy.overplaySoftThreshold < looperPolicy.fatiguePolicy.overplaySoftThreshold)
    }

    @Test
    fun regretWatchdogDampsAccumulatedCountsWhenSevenDayEngagementDrops() {
        val config = HomeBrainConfig()
        val token = AttributionToken(
            shelfId = "quick_picks",
            rankPosition = 0,
            poolBucket = SlotPool.DISCOVERY,
            primaryRankSource = RankSource.FRESH_ARTIST,
            policyHash = "adapted-1",
        )
        val degradedPolicy = LearnedUserPolicy(
            attributedSessions = 30,
            poolStats = mapOf(SlotPool.DISCOVERY to BetaStat(alpha = 40.0, beta = 10.0)),
            engagementGauge30d = BetaStat(alpha = 24.0, beta = 6.0, lastUpdatedEpochMs = 1_000_000L), // 80%
            engagementGauge7d = BetaStat(alpha = 2.0, beta = 8.0, lastUpdatedEpochMs = 1_000_000L),  // 20%
        )
        val afterDrop = DefaultPolicyReducer.fold(
            current = degradedPolicy,
            event = AttributedSignal(
                signal = Signal.Skipped(
                    id = "s-drop",
                    atEpochMs = 1_060_000L,
                    localHourOfDay = 15,
                    trackKey = TrackKey("yt:drop"),
                    playedMs = 3_000L,
                    durationMs = 180_000L,
                    initiationSource = InitiationSource.USER_TAP_SHELF,
                ),
                attribution = token,
            ),
            config = config,
        )

        assertEquals(1, afterDrop.regressionDampCount)
        assertTrue((afterDrop.poolStats[SlotPool.DISCOVERY]?.alpha ?: 99.0) < 25.0, "Prior damping must halve accumulated alpha")
    }

    @Test
    fun splitMix64JitterIsDeterministicAndBoundedAndKillSwitchRevertsImmediately() {
        val j1 = DefaultPolicyResolver.explorationJitter(12345L, "yt:track-a")
        val j2 = DefaultPolicyResolver.explorationJitter(12345L, "yt:track-a")
        assertEquals(j1, j2)
        assertTrue(j1 in -0.15..0.15)

        val killSwitchConfig = HomeBrainConfig(
            adaptation = PolicyAdaptationConfig(adaptationStrength = 0.0, sessionModeModulationEnabled = false),
        )
        val learned = LearnedUserPolicy(attributedSessions = 50)
        val reverted = DefaultPolicyResolver.resolve(killSwitchConfig, learned)
        assertFalse(reverted.isAdapted)
        assertEquals(killSwitchConfig.quickPicksShelf, reverted.quickPicksShelf)
        assertEquals(killSwitchConfig.ranking, reverted.rankingWeights)
    }
}
