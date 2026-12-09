package com.maxrave.simpmusic.ui.component

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pure-pose coverage for the #538 P1 transport motions. The pose functions are
 * the entire visual contract of the conveyor; the composables only draw them.
 */
class PlayerTransportMotionTest {
    @Test
    fun skipPoseAtRestIsTheOriginalSlots() {
        val pose = playerSkipPose(0f)
        assertEquals(1f, pose.frontScale, 0.001f)
        assertEquals(1f, pose.frontAlpha, 0.001f)
        assertEquals(0f, pose.survivorTravel, 0.001f)
        assertEquals(0f, pose.newScale, 0.001f)
        assertEquals(0f, pose.newAlpha, 0.001f)
    }

    @Test
    fun skipPoseFrontIsGoneByFrontGone() {
        // FrontGone = 0.35 in PlayerSkipMotion: contraction completes there.
        val pose = playerSkipPose(0.35f)
        assertEquals(0f, pose.frontScale, 0.001f)
        assertEquals(0f, pose.frontAlpha, 0.001f)
    }

    @Test
    fun skipPoseSettlesAtSettledWithSurvivorHomeAndNewFullSize() {
        // Settled = 0.90: travel and growth both complete.
        val pose = playerSkipPose(0.90f)
        assertEquals(1f, pose.survivorTravel, 0.001f)
        assertEquals(1f, pose.newScale, 0.001f)
        assertEquals(1f, pose.newAlpha, 0.001f)
    }

    @Test
    fun skipPoseIsMonotoneAndBoundedAcrossTheCycle() {
        var previousTravel = -1f
        var step = 0f
        while (step <= 1f) {
            val pose = playerSkipPose(step)
            assertTrue(pose.frontScale in 0f..1f, "frontScale out of range at $step")
            assertTrue(pose.frontAlpha in 0f..1f, "frontAlpha out of range at $step")
            assertTrue(pose.newScale in 0f..1f, "newScale out of range at $step")
            assertTrue(pose.survivorTravel >= previousTravel, "travel went backwards at $step")
            previousTravel = pose.survivorTravel
            step += 0.05f
        }
        assertEquals(1f, previousTravel, 0.001f)
    }

    @Test
    fun skipPoseClampsOutOfRangeProgress() {
        assertEquals(playerSkipPose(0f), playerSkipPose(-0.5f))
        assertEquals(playerSkipPose(1f), playerSkipPose(1.5f))
    }

    @Test
    fun skipTargetFromRestRequestsOneCycle() {
        assertEquals(1f, playerSkipTarget(0f, 0f), 0.001f)
    }

    @Test
    fun skipTargetKeepsAtMostOnePendingCycle() {
        // Mid-cycle heading to 1: a tap queues exactly one more (targets 2).
        assertEquals(2f, playerSkipTarget(0.2f, 1f), 0.001f)
        // Already heading to 2: another tap changes nothing.
        assertEquals(2f, playerSkipTarget(0.2f, 2f), 0.001f)
        // Second cycle in flight heading to 2: a tap queues 3, never a backlog.
        assertEquals(3f, playerSkipTarget(1.3f, 2f), 0.001f)
    }
}