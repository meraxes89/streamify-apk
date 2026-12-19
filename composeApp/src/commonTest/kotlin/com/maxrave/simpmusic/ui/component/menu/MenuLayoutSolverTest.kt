package com.maxrave.simpmusic.ui.component.menu

import androidx.compose.ui.geometry.Rect
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MenuLayoutSolverTest {
    @Test
    fun heldMenuStaysWithinSafeBandAcrossAnchorHeights() {
        val viewportW = 360
        val viewportH = 800
        val statusBarPx = 40
        val navBarPx = 48
        val edgeMarginPx = 12
        val safeTop = statusBarPx + edgeMarginPx // 52
        val safeBottom = viewportH - navBarPx - edgeMarginPx // 740
        val safeBand = safeBottom - safeTop
        val platePaddingPx = 8
        val gapPx = 10
        val menuW = 256
        val tallMenuH = 620
        val minMenuH = 220
        val rowHeight = 64f

        val fractions = listOf(0.05f, 0.25f, 0.50f, 0.75f, 0.92f)
        for (f in fractions) {
            val top = (viewportH * f).coerceIn(0f, viewportH - rowHeight)
            val anchor = Rect(left = 16f, top = top, right = 344f, bottom = top + rowHeight)
            val layout =
                computeHeldMenuLayout(
                    containerWidthPx = viewportW,
                    anchorBoundsLocal = anchor,
                    platePaddingPx = platePaddingPx,
                    edgeMarginPx = edgeMarginPx,
                    cardMenuGapPx = gapPx,
                    safeTopPx = safeTop,
                    safeBottomPx = safeBottom,
                    desiredMenuWidthPx = menuW,
                    desiredMenuHeightPx = tallMenuH,
                    minMenuHeightPx = minMenuH,
                )

            val liftedTop = layout.visualTopPx
            val liftedBottom = layout.visualTopPx + layout.visualHeightPx
            val menuTop = layout.menuYPx
            val menuBottom = layout.menuYPx + layout.menuHeightPx

            assertTrue(liftedTop >= safeTop, "f=$f liftedTop=$liftedTop < safeTop=$safeTop")
            assertTrue(liftedBottom <= safeBottom, "f=$f liftedBottom=$liftedBottom > safeBottom=$safeBottom")
            assertTrue(menuTop >= safeTop, "f=$f menuTop=$menuTop < safeTop=$safeTop")
            assertTrue(menuBottom <= safeBottom, "f=$f menuBottom=$menuBottom > safeBottom=$safeBottom")
            assertTrue(layout.menuHeightPx <= (safeBand * 0.58f).roundToInt(), "f=$f menuHeight=${layout.menuHeightPx} exceeded cap")
            assertTrue(layout.menuXPx >= edgeMarginPx, "f=$f menuX=${layout.menuXPx}")
            assertTrue(layout.menuXPx + layout.menuWidthPx <= viewportW - edgeMarginPx, "f=$f menuRight=${layout.menuXPx + layout.menuWidthPx}")

            if (f == 0.25f) {
                assertTrue(layout.placeMenuBelow, "Top-half anchor (like Jatt Mehkma at y=25%) must open menu below")
            }
            if (f >= 0.75f) {
                assertFalse(layout.placeMenuBelow, "Bottom-half anchor f=$f must open menu above")
            }
        }
    }

    @Test
    fun topAnchorDoesNotTeleportLiftedCardToBottom() {
        val anchor = Rect(left = 16f, top = 200f, right = 344f, bottom = 264f)
        val layout =
            computeHeldMenuLayout(
                containerWidthPx = 360,
                anchorBoundsLocal = anchor,
                platePaddingPx = 8,
                edgeMarginPx = 12,
                cardMenuGapPx = 10,
                safeTopPx = 52,
                safeBottomPx = 740,
                desiredMenuWidthPx = 256,
                desiredMenuHeightPx = 620,
                minMenuHeightPx = 220,
            )

        assertTrue(layout.placeMenuBelow)
        assertTrue(layout.visualTopPx < 250f, "Expected lifted card to stay near anchor y=200, got ${layout.visualTopPx}")
        assertTrue(layout.menuYPx >= (layout.visualTopPx + layout.visualHeightPx).roundToInt())
        assertTrue(layout.menuYPx + layout.menuHeightPx <= 740)
    }
}
