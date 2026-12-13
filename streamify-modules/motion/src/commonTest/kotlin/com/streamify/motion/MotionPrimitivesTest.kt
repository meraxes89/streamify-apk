package com.streamify.motion

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class MotionPrimitivesTest {
    @Test
    fun curvesRespectEndpointsAndMonotonicity() {
        val curves = listOf(
            MotionCurves.DecelerateEasing,
            MotionCurves.DecelerateCubicEasing,
            MotionCurves.LinearOutSlowInEasing,
            MotionCurves.AccelerateEasing,
        )
        for (curve in curves) {
            assertEquals(0f, curve.transform(0f), absoluteTolerance = 1e-4f)
            assertEquals(1f, curve.transform(1f), absoluteTolerance = 1e-4f)
            assertTrue(curve.transform(0.5f) in 0f..1f)
        }
        assertTrue(MotionCurves.DecelerateEasing.transform(0.5f) > 0.5f)
        assertTrue(MotionCurves.DecelerateCubicEasing.transform(0.5f) > 0.5f)
        assertTrue(MotionCurves.AccelerateEasing.transform(0.5f) < 0.5f)
    }

    @Test
    fun adaptiveReleaseDurationScalesWithinMinAndMaxBounds() {
        assertEquals(360, computeAdaptiveReleaseDurationMs(currentRadius = 0f, maxRadius = 0f, minMs = 360, maxMs = 420))
        assertEquals(420, computeAdaptiveReleaseDurationMs(currentRadius = 0f, maxRadius = 100f, minMs = 360, maxMs = 420))
        assertEquals(360, computeAdaptiveReleaseDurationMs(currentRadius = 100f, maxRadius = 100f, minMs = 360, maxMs = 420))

        val mid = computeAdaptiveReleaseDurationMs(currentRadius = 50f, maxRadius = 100f, minMs = 360, maxMs = 420)
        assertTrue(mid in 361..419)
    }

    @Test
    fun staggerDelayClampsNegativeAndHighIndices() {
        assertEquals(0, computeStaggerDelayMs(index = -3, staggerMs = 24, maxStaggerIndex = 6))
        assertEquals(0, computeStaggerDelayMs(index = 0, staggerMs = 24, maxStaggerIndex = 6))
        assertEquals(96, computeStaggerDelayMs(index = 4, staggerMs = 24, maxStaggerIndex = 6))
        assertEquals(144, computeStaggerDelayMs(index = 6, staggerMs = 24, maxStaggerIndex = 6))
        assertEquals(144, computeStaggerDelayMs(index = 42, staggerMs = 24, maxStaggerIndex = 6))
    }

    @Test
    fun staggeredEntranceStateTracksCompletedIndices() {
        val state = StaggeredEntranceState(entranceKey = "entry-1", shouldAnimate = true)
        assertFalse(state.isCompleted(0))
        state.markCompleted(0)
        assertTrue(state.isCompleted(0))
        assertFalse(state.isCompleted(1))
    }

    @Test
    fun tactileTierScalesScaleInverselyWithSurfaceMass() {
        assertTrue(TactileTier.Hero.pressScale < TactileTier.Icon.pressScale)
        assertTrue(TactileTier.Icon.pressScale < TactileTier.Control.pressScale)
        assertTrue(TactileTier.Control.pressScale < TactileTier.Surface.pressScale)
        assertTrue(TactileTier.Surface.pressScale < 1f)
    }

    @Test
    fun indicationsImplementStructuralEquality() {
        val a = FelicityIndication(FelicityRippleConfig(endColor = Color.Cyan, cornerRadius = 12.dp))
        val b = FelicityIndication(FelicityRippleConfig(endColor = Color.Cyan, cornerRadius = 12.dp))
        val c = FelicityIndication(FelicityRippleConfig(endColor = Color.Magenta, cornerRadius = 12.dp))

        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)

        val p1 = PointerIndication(hoverColor = Color.Gray, pressColor = Color.Cyan, cornerRadius = 8.dp)
        val p2 = PointerIndication(hoverColor = Color.Gray, pressColor = Color.Cyan, cornerRadius = 8.dp)
        val p3 = PointerIndication(hoverColor = Color.Gray, pressColor = Color.Red, cornerRadius = 8.dp)

        assertEquals(p1, p2)
        assertEquals(p1.hashCode(), p2.hashCode())
        assertNotEquals(p1, p3)
    }

    @Test
    fun playerMorphMathFadesMiniEarlyAndExpandedLate() {
        assertEquals(1f, PlayerMorphMath.miniChromeAlpha(0f), absoluteTolerance = 1e-4f)
        assertEquals(0f, PlayerMorphMath.miniChromeAlpha(0.25f), absoluteTolerance = 1e-4f)
        assertEquals(0f, PlayerMorphMath.miniChromeAlpha(0.8f), absoluteTolerance = 1e-4f)

        assertEquals(0f, PlayerMorphMath.expandedChromeAlpha(0f), absoluteTolerance = 1e-4f)
        assertEquals(0f, PlayerMorphMath.expandedChromeAlpha(0.35f), absoluteTolerance = 1e-4f)
        assertTrue(PlayerMorphMath.expandedChromeAlpha(0.675f) in 0.45f..0.55f)
        assertEquals(1f, PlayerMorphMath.expandedChromeAlpha(1f), absoluteTolerance = 1e-4f)

        assertEquals(8.dp, PlayerMorphMath.artCornerDp(0f))
        assertEquals(12.dp, PlayerMorphMath.artCornerDp(0.5f))
        assertEquals(16.dp, PlayerMorphMath.artCornerDp(1f))
    }

    @Test
    fun playerMorphMathClampsOutOfRangeProgress() {
        // Overscrubbed progress (drag fling past either anchor) must clamp, not extrapolate.
        assertEquals(1f, PlayerMorphMath.miniChromeAlpha(-0.5f), absoluteTolerance = 1e-4f)
        assertEquals(0f, PlayerMorphMath.miniChromeAlpha(2f), absoluteTolerance = 1e-4f)
        assertEquals(0f, PlayerMorphMath.expandedChromeAlpha(-1f), absoluteTolerance = 1e-4f)
        assertEquals(1f, PlayerMorphMath.expandedChromeAlpha(2f), absoluteTolerance = 1e-4f)
        assertEquals(8.dp, PlayerMorphMath.artCornerDp(-1f))
        assertEquals(16.dp, PlayerMorphMath.artCornerDp(2f))
    }

    @Test
    fun staggerAndOverscrollClampDegenerateInputs() {
        assertEquals(0, computeStaggerDelayMs(index = 3, staggerMs = -24, maxStaggerIndex = 6))
        assertEquals(0f, dampedOverscrollDelta(currentOffset = 0f, delta = 100f, maxOffsetPx = 0f), absoluteTolerance = 1e-4f)
    }

    @Test
    fun dampedOverscrollDeltaSaturatesWithinMaxOffset() {
        assertEquals(45f, dampedOverscrollDelta(currentOffset = 0f, delta = 100f, maxOffsetPx = 96f), absoluteTolerance = 1e-4f)
        assertEquals(96f, dampedOverscrollDelta(currentOffset = 80f, delta = 100f, maxOffsetPx = 96f), absoluteTolerance = 1e-4f)
        assertEquals(-96f, dampedOverscrollDelta(currentOffset = -80f, delta = -100f, maxOffsetPx = 96f), absoluteTolerance = 1e-4f)
    }
}
