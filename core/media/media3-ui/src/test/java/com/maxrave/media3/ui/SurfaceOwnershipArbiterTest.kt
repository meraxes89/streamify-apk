package com.maxrave.media3.ui

import com.maxrave.domain.mediaservice.version.SurfaceOwnerToken
import com.maxrave.domain.mediaservice.version.SurfacePriority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SurfaceOwnershipArbiterTest {
    @Test
    fun priorityPreemptionAndDelayedReleaseNoOpAndFallbackPromotion() {
        val arbiter = SurfaceOwnershipArbiter<String>()
        val inlineToken = SurfaceOwnerToken("inline")
        val fullscreenToken = SurfaceOwnerToken("fullscreen")
        val pipToken = SurfaceOwnerToken("pip")

        // Inline claims first.
        assertEquals(
            SurfaceOwnershipArbiter.ClaimResult.Bind("inline_view"),
            arbiter.claim(inlineToken, SurfacePriority.INLINE, "inline_view"),
        )
        assertEquals("inline_view", arbiter.activeTarget())

        // Fullscreen preempts inline.
        assertEquals(
            SurfaceOwnershipArbiter.ClaimResult.Bind("fullscreen_view"),
            arbiter.claim(fullscreenToken, SurfacePriority.FULLSCREEN, "fullscreen_view"),
        )
        assertEquals("fullscreen_view", arbiter.activeTarget())

        // Delayed dispose from inline must NOT clear or disturb fullscreen.
        assertEquals(
            SurfaceOwnershipArbiter.ReleaseResult.NoChange,
            arbiter.release(inlineToken),
        )
        assertEquals("fullscreen_view", arbiter.activeTarget())

        // Re-register inline underneath, then let PiP preempt everything.
        assertEquals(
            SurfaceOwnershipArbiter.ClaimResult.NoChange,
            arbiter.claim(inlineToken, SurfacePriority.INLINE, "inline_view_2"),
        )
        assertEquals(
            SurfaceOwnershipArbiter.ClaimResult.Bind("pip_view"),
            arbiter.claim(pipToken, SurfacePriority.PIP, "pip_view"),
        )

        // Releasing PiP promotes fullscreen automatically.
        assertEquals(
            SurfaceOwnershipArbiter.ReleaseResult.BindFallback("fullscreen_view"),
            arbiter.release(pipToken),
        )

        // Releasing fullscreen promotes inline automatically.
        assertEquals(
            SurfaceOwnershipArbiter.ReleaseResult.BindFallback("inline_view_2"),
            arbiter.release(fullscreenToken),
        )

        // Releasing the final owner clears that exact target.
        val cleared = arbiter.release(inlineToken)
        assertTrue(cleared is SurfaceOwnershipArbiter.ReleaseResult.Clear)
        assertEquals("inline_view_2", (cleared as SurfaceOwnershipArbiter.ReleaseResult.Clear).releasedTarget)
        assertNull(arbiter.activeTarget())
    }
}