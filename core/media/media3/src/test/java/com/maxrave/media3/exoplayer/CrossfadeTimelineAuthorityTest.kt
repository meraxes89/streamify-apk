package com.maxrave.media3.exoplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM acceptance tests (P2-T8 / P1-7) for [CrossfadeTimelineAuthority] and
 * [CrossfadeTriggerPolicy].
 */
class CrossfadeTimelineAuthorityTest {
    @Test
    fun p2_t8_pendingHotSwapSuspendsCrossfadeTrigger() {
        val decision =
            CrossfadeTriggerPolicy.evaluate(
                CrossfadeTimelineSnapshot(
                    canonicalDurationMs = 200_000L,
                    playerDurationMs = 200_000L,
                    positionMs = 195_000L,
                    hotSwapState = CrossfadeHotSwapState.PENDING_SWAP,
                    configuredCrossfadeMs = 8_000L,
                ),
            )
        assertTrue(decision is CrossfadeTriggerDecision.Suspended)
        assertEquals("hot_swap_pending", (decision as CrossfadeTriggerDecision.Suspended).reason)
    }

    @Test
    fun p2_t8_truncatedPreviewHeaderFallsBackToCanonicalDuration() {
        val decision =
            CrossfadeTriggerPolicy.evaluate(
                CrossfadeTimelineSnapshot(
                    canonicalDurationMs = 180_000L,
                    playerDurationMs = 30_000L, // > 10s drift -> preview header
                    positionMs = 28_000L,
                    hotSwapState = CrossfadeHotSwapState.IDLE,
                    configuredCrossfadeMs = 8_000L,
                ),
            )
        val wait = decision as CrossfadeTriggerDecision.Wait
        assertEquals(180_000L, wait.effectiveDurationMs)
        assertEquals(8_000L, wait.effectiveFadeWindowMs)
        assertEquals(172_000L, wait.triggerPositionMs)
        assertEquals(152_000L, wait.remainingMs)
    }

    @Test
    fun p2_t8_smallDriftUsesPlayerDurationAndCapsFadeAtOneThird() {
        val decision =
            CrossfadeTriggerPolicy.evaluate(
                CrossfadeTimelineSnapshot(
                    canonicalDurationMs = 24_000L,
                    playerDurationMs = 21_000L, // within 10s drift
                    positionMs = 14_000L,
                    hotSwapState = CrossfadeHotSwapState.SWAPPED,
                    configuredCrossfadeMs = 12_000L, // capped to 21_000 / 3 = 7_000
                ),
            )
        val trigger = decision as CrossfadeTriggerDecision.Trigger
        assertEquals(21_000L, trigger.effectiveDurationMs)
        assertEquals(7_000L, trigger.effectiveFadeWindowMs)
        assertEquals(14_000L, trigger.triggerPositionMs)
        assertEquals(7_000L, trigger.remainingMs)
    }
}
