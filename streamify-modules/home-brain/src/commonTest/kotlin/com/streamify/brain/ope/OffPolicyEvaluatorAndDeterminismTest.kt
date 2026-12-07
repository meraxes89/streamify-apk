package com.streamify.brain.ope

import com.streamify.brain.FakeSignalLogPort
import com.streamify.brain.FakeTasteStorePort
import com.streamify.brain.TestClock
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TrackKey
import com.streamify.brain.candidate.DefaultIdentityResolver
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.policy.AttributionToken
import com.streamify.brain.policy.PropensityRecord
import com.streamify.brain.policy.RankSource
import com.streamify.brain.policy.RewardOutcomeKind
import com.streamify.brain.ranking.ScoringContext
import com.streamify.brain.ranking.ScoringKernel
import com.streamify.brain.spi.MergedCandidate
import com.streamify.brain.taste.DefaultTasteCore
import com.streamify.brain.testCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OffPolicyEvaluatorAndDeterminismTest {
    private fun makeRecord(
        idx: Int,
        pArm: Double,
        reward: Double,
        predictedReward: Double = 0.4,
    ): PropensityRecord =
        PropensityRecord(
            token =
                AttributionToken(
                    shelfId = "home_quick_picks",
                    rankPosition = idx % 10,
                    poolBucket = SlotPool.FAMILIAR,
                    primaryRankSource = RankSource.AFFINITY,
                    policyHash = "arm_a",
                    decisionId = "dec_$idx",
                    canonicalItemId = "trk_$idx",
                    policyArmId = "arm_a",
                    pArm = pArm,
                    pItemGivenArm = 0.25,
                    candidateSetHash = 12345L,
                    predictedReward = predictedReward,
                    emittedEpochMs = 1_000_000L + idx * 1_000L,
                ),
            examined = true,
            dwellMs = 1_200L,
            observedReward = reward,
            rewardKind = if (reward > 0.5) RewardOutcomeKind.COMPLETE else RewardOutcomeKind.CLICK_SKIP,
            recordedEpochMs = 1_000_000L + idx * 1_000L,
        )

    @Test
    fun g6a_rejectsWhenEssBelow200OrLcbNotAboveBaseline() {
        // 199 samples -> ESS <= 199 < 200 -> guardrail MUST reject
        val underEss = (0 until 199).map { makeRecord(it, pArm = 0.5, reward = 0.9) }
        val summaryUnder =
            OffPolicyEvaluator.evaluate(
                records = underEss,
                targetProbProvider = { 0.5 },
                targetDirectReward = { 0.9 },
            )
        assertFalse(summaryUnder.passedGuardrail)
        assertTrue(summaryUnder.rejectionReason?.startsWith("ESS_BELOW_THRESHOLD") == true)

        // 250 samples with zero lift -> LCB not above baseline + 0.02 -> MUST reject
        val noLift = (0 until 250).map { makeRecord(it, pArm = 0.5, reward = 0.5, predictedReward = 0.5) }
        val summaryNoLift =
            OffPolicyEvaluator.evaluate(
                records = noLift,
                targetProbProvider = { 0.5 },
                targetDirectReward = { 0.5 },
            )
        assertTrue(summaryNoLift.effectiveSampleSize >= 200.0)
        assertFalse(summaryNoLift.passedGuardrail)
        assertEquals("LCB_NOT_ABOVE_BASELINE", summaryNoLift.rejectionReason)
    }

    @Test
    fun g6b_acceptsWhenEssAtLeast200AndDrLcbBeatsBaselineByMargin() {
        val records =
            (0 until 260).map { idx ->
                makeRecord(idx, pArm = 0.5, reward = 0.85, predictedReward = 0.40)
            }
        val summary =
            OffPolicyEvaluator.evaluate(
                records = records,
                targetProbProvider = { 1.0 },
                targetDirectReward = { 0.90 },
            )
        assertTrue(summary.effectiveSampleSize >= 200.0)
        assertTrue(summary.drLowerConfidenceBound95 > summary.baselineEstimate + OffPolicyEvaluator.MIN_LIFT_MARGIN)
        assertTrue(summary.passedGuardrail)
    }

    @Test
    fun g3_splitMix64AndCandidateSetHashAndQuantizedTieBreakAreDeterministic() {
        val rngA = SplitMix64(42L)
        val rngB = SplitMix64(42L)
        repeat(10) {
            assertEquals(rngA.nextLong(), rngB.nextLong())
            assertEquals(rngA.nextDouble(), rngB.nextDouble())
        }

        val h1 = CanonicalHash.candidateSetHash(listOf("trk_b", "trk_a", "trk_c"))
        val h2 = CanonicalHash.candidateSetHash(listOf("trk_c", "trk_a", "trk_b"))
        assertEquals(h1, h2)

        val kernel = ScoringKernel()
        val clock = TestClock()
        val tasteCore = DefaultTasteCore(FakeSignalLogPort(), FakeTasteStorePort(), clock)
        val ctx =
            ScoringContext(
                taste = tasteCore.snapshot.value,
                tasteCore = tasteCore,
                config = HomeBrainConfig(),
                exposures = emptyList(),
                nowEpochMs = clock.epochMs,
                localHourOfDay = 10,
                regionCode = "US",
                isYouTubeLoggedIn = false,
                dailySeed = 1L,
            )
        // Two identical-score candidates differing only in canonical trackKey
        val cZ =
            MergedCandidate(
                primary = testCandidate("trk_z", "art_1", origin = OriginTag.FAVORITES),
                originTags = setOf(OriginTag.FAVORITES),
                originLabels = emptyMap(),
                bestAnalyticsPlayCount = 0,
                bestYtmRank = null,
                latestRecencyEpochMs = null,
            )
        val cA =
            MergedCandidate(
                primary = testCandidate("trk_a", "art_1", origin = OriginTag.FAVORITES),
                originTags = setOf(OriginTag.FAVORITES),
                originLabels = emptyMap(),
                bestAnalyticsPlayCount = 0,
                bestYtmRank = null,
                latestRecencyEpochMs = null,
            )
        val ranked = kernel.score(ctx, listOf(cZ, cA))
        assertEquals(listOf(TrackKey("trk_a"), TrackKey("trk_z")), ranked.map { it.candidate.trackKey })
    }

    @Test
    fun nonUniformPropensitiesProduceEssStrictlyBelowNAndExerciseClipping() {
        val records =
            (0 until 300).map { idx ->
                val pArm = if (idx % 3 == 0) 0.05 else 0.60
                makeRecord(idx, pArm = pArm, reward = if (idx % 2 == 0) 0.8 else 0.2)
            }
        val summary =
            OffPolicyEvaluator.evaluate(
                records = records,
                targetProbProvider = { 0.80 },
                targetDirectReward = { 0.5 },
            )
        // rawW = 0.80 / 0.05 = 16.0 > MAX_IMPORTANCE_WEIGHT (10.0) for 1/3 of records
        assertTrue(summary.effectiveSampleSize < records.size.toDouble())
        assertTrue(summary.ipsEstimate != summary.snipsEstimate)
    }
}