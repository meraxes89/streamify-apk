package com.streamify.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * Contracts not already pinned by [MotionAndPolicyTest] (hero-key mount
 * discrimination, the capability gate) or [NavigationSeedStoreTest]: the
 * predictive-settle rest targets and the hero-key factory's segment handling.
 */
class PredictiveBackAndHeroTest {
    @Test
    fun settleTargetCommitsToCommittedScaleAndCancelsToRest() {
        assertEquals(0.92f, predictiveSettleTarget(commit = true))
        assertEquals(1f, predictiveSettleTarget(commit = false))
    }

    @Test
    fun settleTargetHonoursCustomCommittedScaleOnlyOnCommit() {
        assertEquals(0.85f, predictiveSettleTarget(commit = true, committedScale = 0.85f))
        assertEquals(1f, predictiveSettleTarget(commit = false, committedScale = 0.85f))
    }

    @Test
    fun heroKeysTrimEverySegment() {
        assertEquals(
            "album:home_quick_picks:MPREb_1",
            HeroKeys.of(origin = " album ", id = " MPREb_1 ", mount = " home_quick_picks ").value,
        )
    }

    @Test
    fun heroKeysDefaultMountIsStable() {
        assertEquals("album:default:MPREb_1", HeroKeys.of(origin = "album", id = "MPREb_1").value)
        assertEquals(
            HeroKeys.of(origin = "album", id = "MPREb_1"),
            HeroKeys.of(origin = "album", id = "MPREb_1", mount = "default"),
        )
    }

    @Test
    fun heroKeysKeepDistinctEntitiesDistinctWithinOneMount() {
        val first = HeroKeys.of(origin = "album", id = "MPREb_1", mount = "home_quick_picks")
        val second = HeroKeys.of(origin = "album", id = "MPREb_2", mount = "home_quick_picks")
        assertNotEquals(first, second)
    }

    @Test
    fun heroKeysColonSegmentsCanCollidePin() {
        // PIN (#631): HeroKeys joins segments with ':' and does not escape them, so a
        // colon inside a segment can forge another segment's key. Real mounts/ids
        // contain no colons today; escaping belongs to its own change — this pin
        // makes such a change update the test deliberately.
        assertEquals(
            HeroKeys.of(origin = "album", id = "d", mount = "home:quick"),
            HeroKeys.of(origin = "album", id = "quick:d", mount = "home"),
        )
    }
}