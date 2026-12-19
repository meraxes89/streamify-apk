package com.maxrave.simpmusic.ui.component.menu

import androidx.compose.ui.geometry.Rect
import com.maxrave.simpmusic.expect.ui.AppHaptic
import com.maxrave.simpmusic.expect.ui.HapticCooldownGate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

class IosMenuFoundationTest {
    @Test
    fun staleOriginReturnsNull() {
        val clock = TestTimeSource()
        val registry = MenuOriginRegistry(timeSource = clock)

        registry.recordAnchor(Rect(10f, 10f, 50f, 50f))
        clock += 1_501.milliseconds

        assertNull(registry.consume())
    }

    @Test
    fun heldItemTakesPriorityOverAnchorAndConsumeClearsBoth() {
        val clock = TestTimeSource()
        val registry = MenuOriginRegistry(timeSource = clock)

        registry.recordAnchor(Rect(0f, 0f, 40f, 40f))
        registry.recordHeldItem(Rect(20f, 100f, 300f, 164f))

        val first = registry.consume()
        assertIs<MenuOrigin.HeldItem>(first)
        assertNull(registry.consume())
    }

    @Test
    fun lowerHalfAnchorOpensAboveWithBottomRightOrigin() {
        val placement = computeIosMenuPlacement(
            containerWidthPx = 412,
            containerHeightPx = 915,
            panelWidthPx = 256,
            panelHeightPx = 360,
            anchorBoundsLocal = Rect(350f, 680f, 396f, 726f),
            edgeMarginPx = 12,
            topSafePx = 32,
            bottomSafePx = 24,
        )

        assertTrue(placement.opensAbove)
        assertEquals(0.92f, placement.transformOriginX)
        assertEquals(0.96f, placement.transformOriginY)
    }

    @Test
    fun upperHalfAnchorOpensBelowWithTopRightOrigin() {
        val placement = computeIosMenuPlacement(
            containerWidthPx = 412,
            containerHeightPx = 915,
            panelWidthPx = 256,
            panelHeightPx = 360,
            anchorBoundsLocal = Rect(350f, 120f, 396f, 166f),
            edgeMarginPx = 12,
            topSafePx = 32,
            bottomSafePx = 24,
        )

        assertFalse(placement.opensAbove)
        assertEquals(0.92f, placement.transformOriginX)
        assertEquals(0.04f, placement.transformOriginY)
    }

    @Test
    fun horizontalEdgeClampingHoldsAcrossViewportWidths() {
        val widths = listOf(320, 360, 393, 412, 600, 1280)
        val margin = 12
        val panelW = 256

        for (w in widths) {
            val leftEdgeAnchor = Rect(0f, 600f, 40f, 640f)
            val leftPlacement = computeIosMenuPlacement(
                containerWidthPx = w,
                containerHeightPx = 800,
                panelWidthPx = panelW,
                panelHeightPx = 300,
                anchorBoundsLocal = leftEdgeAnchor,
                edgeMarginPx = margin,
                topSafePx = 24,
                bottomSafePx = 24,
            )
            assertTrue(leftPlacement.xPx >= margin, "width=$w left x=${leftPlacement.xPx}")
            assertTrue(leftPlacement.xPx + panelW <= w - margin, "width=$w right x=${leftPlacement.xPx + panelW}")

            val rightEdgeAnchor = Rect((w - 20).toFloat(), 600f, w.toFloat(), 640f)
            val rightPlacement = computeIosMenuPlacement(
                containerWidthPx = w,
                containerHeightPx = 800,
                panelWidthPx = panelW,
                panelHeightPx = 300,
                anchorBoundsLocal = rightEdgeAnchor,
                edgeMarginPx = margin,
                topSafePx = 24,
                bottomSafePx = 24,
            )
            assertTrue(rightPlacement.xPx >= margin, "width=$w left x=${rightPlacement.xPx}")
            assertTrue(rightPlacement.xPx + panelW <= w - margin, "width=$w right x=${rightPlacement.xPx + panelW}")
        }
    }

    @Test
    fun hapticCooldownSuppressesDuplicateWithin600MsAndAllowsAfter() {
        val clock = TestTimeSource()
        val gate = HapticCooldownGate(cooldownMs = 600L, timeSource = clock)

        assertTrue(gate.shouldPlay(AppHaptic.Tap))
        clock += 200.milliseconds
        assertFalse(gate.shouldPlay(AppHaptic.Tap))
        // Independent semantic beat is not suppressed by Tap.
        assertTrue(gate.shouldPlay(AppHaptic.Select))
        clock += 450.milliseconds // total 650 ms since first Tap
        assertTrue(gate.shouldPlay(AppHaptic.Tap))
    }
}
