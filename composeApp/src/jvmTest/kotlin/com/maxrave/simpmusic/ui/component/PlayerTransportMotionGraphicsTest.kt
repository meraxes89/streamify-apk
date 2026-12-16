package com.maxrave.simpmusic.ui.component

import androidx.compose.ui.graphics.vector.VectorPath
import com.maxrave.simpmusic.SkikoComposeTestRuntime
import com.maxrave.simpmusic.ui.icon.FastForward
import com.maxrave.simpmusic.ui.icon.FastRewind
import com.maxrave.simpmusic.ui.icon.Pause
import com.maxrave.simpmusic.ui.icon.PlayArrow
import com.maxrave.simpmusic.ui.icon.SimpIcons
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Graphics-backed transport-motion cases split out of
 * [PlayerTransportMotionTest] (#615).
 *
 * These four cases sample real outlines through `PathMeasure` and measure
 * real `Path` bounds. Under `:composeApp:testAndroidHostTest` those Compose
 * Android actuals are backed by the stub `android.jar`, where every
 * `android.graphics.Path`/`PathMeasure` call throws "not mocked"; the Skia
 * actuals on this JVM lane execute the same `commonMain` code for real.
 * The desktop lane is part of the blocking CI gate and triggers on every
 * `commonMain`/`commonTest` change, so a contour regression still fails
 * the build — nothing is excluded or skipped.
 */
class PlayerTransportMotionGraphicsTest : SkikoComposeTestRuntime() {
    @Test
    fun morphContoursCoverBothHalvesAtFullChainResolution() {
        // Streamify's Pause opens its right bar first; buildMorphContours must
        // still return left/right chains (256 samples x2 coords per side)
        // with finite coordinates inside the 24x24 viewport.
        val contours = buildMorphContours(SimpIcons.PlayArrow, SimpIcons.Pause)
        assertEquals(2, contours.size)
        for ((from, to) in contours) {
            assertEquals(512, from.size)
            assertEquals(512, to.size)
            for (value in from + to) {
                assertTrue(value.isFinite(), "non-finite morph coordinate")
                assertTrue(value in -1f..25f, "morph coordinate outside viewport: $value")
            }
        }
    }

    @Test
    fun morphContoursAreDeterministicForTheSingletonIcons() {
        val first = buildMorphContours(SimpIcons.PlayArrow, SimpIcons.Pause)
        val second = buildMorphContours(SimpIcons.PlayArrow, SimpIcons.Pause)
        assertEquals(first.size, second.size)
        for (i in first.indices) {
            assertTrue(first[i].first.contentEquals(second[i].first))
            assertTrue(first[i].second.contentEquals(second[i].second))
        }
    }

    @Test
    fun skipArrowsSplitFastForwardIntoLeadingRightContour() {
        // Next: leading (front) contour is the RIGHT triangle; survivor travel
        // is +x by exactly one contour shift (~10 units in the 24 viewport).
        val nodes = (SimpIcons.FastForward.root[0] as VectorPath).pathData
        val arrows = SkipArrows(nodes, previous = false)
        assertTrue(arrows.frontCenter.x > arrows.backCenter.x, "next front must lead right")
        assertEquals(10f, arrows.shiftX, 0.01f)
        assertEquals(0f, arrows.shiftY, 0.01f)
        // Re-anchored contours stay inside the viewport (relative move fixed).
        val frontBounds = arrows.front.getBounds()
        assertTrue(frontBounds.left >= 0f && frontBounds.right <= 24f, "front $frontBounds outside viewport")
        val backBounds = arrows.back.getBounds()
        assertTrue(backBounds.left >= 0f && backBounds.right <= 24f, "back $backBounds outside viewport")
    }

    @Test
    fun skipArrowsSplitFastRewindIntoLeadingLeftContour() {
        val nodes = (SimpIcons.FastRewind.root[0] as VectorPath).pathData
        val arrows = SkipArrows(nodes, previous = true)
        assertTrue(arrows.frontCenter.x < arrows.backCenter.x, "previous front must lead left")
        assertEquals(-10f, arrows.shiftX, 0.01f)
        val frontBounds = arrows.front.getBounds()
        assertTrue(frontBounds.left >= 0f && frontBounds.right <= 24f, "front $frontBounds outside viewport")
    }
}
