package com.streamify.brain.policy

import com.streamify.brain.api.SlotPool
import com.streamify.brain.ope.OffPolicyEvaluator
import com.streamify.brain.ope.SplitMix64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BanditExplorerAndSyntheticPersonasTest {
    private enum class Persona(
        val expectedReward: Double,
    ) {
        FAMILIARITY_SEEKING(0.82),
        NOVELTY_SEEKING(0.78),
        SKIP_HEAVY(0.30),
        ARTIST_LOYAL(0.85),
        GENRE_LOYAL(0.76),
        CIRCADIAN_SHIFTED(0.74),
        COLD_START(0.65),
    }

    @Test
    fun armAndSlotExplorationEnforceMinimumPropensityFloors() {
        repeat(50) { idx ->
            val arm = BanditPolicyExplorer.selectArm(seed = 1000L + idx)
            assertTrue(arm.pArm >= BanditPolicyExplorer.MIN_ARM_PROBABILITY)

            val slot =
                BanditPolicyExplorer.selectSlotItem(
                    scores = doubleArrayOf(3.0, 2.5, 1.8, 1.2, 0.5),
                    seed = 2000L + idx,
                )
            assertTrue(slot.pItemGivenArm >= BanditPolicyExplorer.MIN_ITEM_PROBABILITY)
        }
    }

    @Test
    fun killSwitchForcesStaticV1AndBlocksPromotion() {
        val forced = BanditPolicyExplorer.selectArm(seed = 123L, forceStatic = true)
        assertEquals("static-v1", forced.armId)
        assertEquals(1.0, forced.pArm)

        val summary =
            BanditPolicyExplorer.shouldPromoteCandidatePolicy(
                records = emptyList(),
                targetProbProvider = { 1.0 },
                targetDirectReward = { 1.0 },
                forceStaticPolicyV1 = true,
            )
        assertFalse(summary.passedGuardrail)
        assertEquals("KILL_SWITCH_STATIC_V1", summary.rejectionReason)
    }

    @Test
    fun laneA_sevenSyntheticPersonasProduceBoundedOpeEstimates() {
        val rng = SplitMix64(777L)
        for (persona in Persona.entries) {
            val records =
                (0 until 240).map { idx ->
                    val arm = BanditPolicyExplorer.selectArm(seed = idx.toLong() + persona.ordinal * 1000L)
                    val noise = (rng.nextDouble() - 0.5) * 0.1
                    val reward = (persona.expectedReward + noise).coerceIn(0.0, 1.0)
                    PropensityRecord(
                        token =
                            AttributionToken(
                                shelfId = "home_quick_picks",
                                rankPosition = idx % 8,
                                poolBucket = SlotPool.FAMILIAR,
                                primaryRankSource = RankSource.AFFINITY,
                                policyHash = arm.armId,
                                decisionId = "p_${persona.name}_$idx",
                                canonicalItemId = "trk_${idx % 30}",
                                policyArmId = arm.armId,
                                pArm = arm.pArm,
                                pItemGivenArm = 0.2,
                                predictedReward = 0.5,
                                emittedEpochMs = 1_000_000L + idx * 1_000L,
                            ),
                        examined = true,
                        dwellMs = 1_200L,
                        observedReward = reward,
                        rewardKind = RewardOutcomeKind.COMPLETE,
                        recordedEpochMs = 1_000_000L + idx * 1_000L,
                    )
                }
            val summary =
                OffPolicyEvaluator.evaluate(
                    records = records,
                    targetProbProvider = { it.token.pArm },
                    targetDirectReward = { persona.expectedReward },
                )
            assertTrue(summary.effectiveSampleSize >= 200.0)
            assertTrue(summary.ipsEstimate in 0.0..1.5)
            assertTrue(summary.snipsEstimate in 0.0..1.0)
        }
    }
}