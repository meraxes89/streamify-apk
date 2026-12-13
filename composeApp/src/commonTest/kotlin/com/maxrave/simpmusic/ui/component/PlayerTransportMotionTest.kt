package com.maxrave.simpmusic.ui.component

import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.VectorPath
import com.maxrave.simpmusic.ui.icon.FastForward
import com.maxrave.simpmusic.ui.icon.SimpIcons
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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

    @Test
    fun expandedScaleClampsToSilhouetteRange() {
        // MinimumScale 0.35 / MaximumScale 1.08 in ExpandedPlayPauseSpec.
        assertEquals(0.35f, expandedSymbolScale(0f), 0.001f)
        assertEquals(0.35f, expandedSymbolScale(-1f), 0.001f)
        assertEquals(0.5f, expandedSymbolScale(0.5f), 0.001f)
        assertEquals(1f, expandedSymbolScale(1f), 0.001f)
        assertEquals(1.08f, expandedSymbolScale(1.5f), 0.001f)
    }

    @Test
    fun expandedAlphaIsSmoothstepBetweenEndpoints() {
        assertEquals(0f, expandedSymbolAlpha(0f), 0.001f)
        assertEquals(0.5f, expandedSymbolAlpha(0.5f), 0.001f)
        assertEquals(1f, expandedSymbolAlpha(1f), 0.001f)
        // Out-of-range weights clamp instead of overshooting alpha.
        assertEquals(0f, expandedSymbolAlpha(-0.25f), 0.001f)
        assertEquals(1f, expandedSymbolAlpha(1.25f), 0.001f)
    }

    @Test
    fun expandedBlurVanishesAtFullWeightAndPeaksAtZero() {
        // BlurFraction 0.16 of the slot at weight 0, zero at weight 1.
        assertEquals(0.16f, expandedSymbolBlur(0f), 0.001f)
        assertEquals(0f, expandedSymbolBlur(1f), 0.001f)
        assertEquals(0.08f, expandedSymbolBlur(0.5f), 0.001f)
    }

    @Test
    fun expandedOutgoingAndIncomingWeightsCrossSymmetrically() {
        // At phase p the pause layer weighs p and the play layer 1-p; alpha of
        // the pair must hand off without a fully transparent or double-full frame.
        var step = 0f
        while (step <= 1f) {
            val incoming = expandedSymbolAlpha(step)
            val outgoing = expandedSymbolAlpha(1f - step)
            assertTrue(incoming + outgoing in 0.49f..1.01f, "weight sum off at $step")
            step += 0.05f
        }
    }

    // The Path/PathMeasure cases (morph contours, SkipArrows split) live in
    // PlayerTransportMotionGraphicsTest under jvmTest: Android host tests run
    // against the stub android.jar, where Path/PathMeasure throw "not mocked"
    // (#615). They still gate every commonMain change via the desktop lane.

    @Test
    fun skipArrowsNodesCoverBothContours() {
        // Sanity: split point must be the second contour's move, with nodes on
        // both sides (guards against a future icon re-export collapsing to one contour).
        val nodes = (SimpIcons.FastForward.root[0] as VectorPath).pathData
        val moves = nodes.count { it is PathNode.MoveTo || it is PathNode.RelativeMoveTo }
        assertEquals(2, moves)
    }

    @Test
    fun pendingSkipMotionTracksLiveTarget() {
        assertFalse(hasPendingSkipMotion(cycles = 0f, targetCycles = 0f))
        assertTrue(hasPendingSkipMotion(cycles = 0.25f, targetCycles = 1f))
        assertFalse(hasPendingSkipMotion(cycles = 1f, targetCycles = 1f))
        assertTrue(hasPendingSkipMotion(cycles = 1f, targetCycles = 2f))
    }
}