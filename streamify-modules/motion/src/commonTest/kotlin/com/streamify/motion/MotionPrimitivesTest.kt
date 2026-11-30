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
        assertEquals(0, computeStaggerDelayMs(index = -3, staggerMs = 35, maxStaggerIndex = 10))
        assertEquals(0, computeStaggerDelayMs(index = 0, staggerMs = 35, maxStaggerIndex = 10))
        assertEquals(140, computeStaggerDelayMs(index = 4, staggerMs = 35, maxStaggerIndex = 10))
        assertEquals(350, computeStaggerDelayMs(index = 10, staggerMs = 35, maxStaggerIndex = 10))
        assertEquals(350, computeStaggerDelayMs(index = 42, staggerMs = 35, maxStaggerIndex = 10))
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
    fun felicityIndicationImplementsStructuralEquality() {
        val a = FelicityIndication(FelicityRippleConfig(endColor = Color.Cyan, cornerRadius = 12.dp))
        val b = FelicityIndication(FelicityRippleConfig(endColor = Color.Cyan, cornerRadius = 12.dp))
        val c = FelicityIndication(FelicityRippleConfig(endColor = Color.Magenta, cornerRadius = 12.dp))

        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)
    }
}
