package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppleMusicChromeMotionTest {
    @Test
    fun morphGeometryGuaranteesZeroOverlapWithActionsAcrossViewportWidths() {
        val widthsDp = listOf(320f, 360f, 393f, 412f, 600f, 1280f)
        val actionsWidthPx = 80f
        val compactArtSizePx = 52f
        val compactGapPx = 12f

        for (usableWidthPx in widthsDp) {
            val geo =
                computeMorphGeometry(
                    usableWidthPx = usableWidthPx,
                    artTitleGapPx = 16f,
                    compactArtSizePx = compactArtSizePx,
                    compactTitleGapPx = compactGapPx,
                    actionsWidthPx = actionsWidthPx,
                    fullArtSizePx = minOf(usableWidthPx + 40f, 520f),
                    fullArtTopPx = 40f,
                    fullArtLeftPx = 0f,
                    compactArtTopPx = 72f,
                    compactArtLeftPx = 20f,
                    titleBlockHeightPx = 58f,
                )
            val mainTextWidth = (usableWidthPx - actionsWidthPx).coerceAtLeast(1f)
            val visualRightEdge = geo.titleCompactShiftXPx + mainTextWidth * geo.compactTextScale
            val maxAllowedRightEdge = usableWidthPx - actionsWidthPx
            assertTrue(
                geo.compactTextScale in 0.68f..0.82f,
                "scale out of bounds for width=$usableWidthPx: ${geo.compactTextScale}",
            )
            assertTrue(
                visualRightEdge <= maxAllowedRightEdge + 0.01f,
                "title overlaps actions at width=$usableWidthPx: right=$visualRightEdge max=$maxAllowedRightEdge",
            )
            assertTrue(geo.dragTravelPx >= 240f, "dragTravelPx too small: ${geo.dragTravelPx}")
        }
    }

    @Test
    fun settleQueueOpenRespectsVelocityAndDirectionalHysteresis() {
        val flick = 600f
        // Fast upward flick always opens even from small drag.
        assertTrue(shouldSettleQueueOpen(currentSlide = 0.15f, velocityYPxPerSec = -800f, flickThresholdPxPerSec = flick, startedInQueue = false))
        // Fast downward flick always closes even from high drag.
        assertFalse(shouldSettleQueueOpen(currentSlide = 0.90f, velocityYPxPerSec = 800f, flickThresholdPxPerSec = flick, startedInQueue = true))
        // Opening hysteresis (0.35f).
        assertFalse(shouldSettleQueueOpen(currentSlide = 0.25f, velocityYPxPerSec = 0f, flickThresholdPxPerSec = flick, startedInQueue = false))
        assertTrue(shouldSettleQueueOpen(currentSlide = 0.36f, velocityYPxPerSec = 0f, flickThresholdPxPerSec = flick, startedInQueue = false))
        // Closing hysteresis (0.65f).
        assertFalse(shouldSettleQueueOpen(currentSlide = 0.60f, velocityYPxPerSec = 0f, flickThresholdPxPerSec = flick, startedInQueue = true))
        assertTrue(shouldSettleQueueOpen(currentSlide = 0.66f, velocityYPxPerSec = 0f, flickThresholdPxPerSec = flick, startedInQueue = true))
    }

    @Test
    fun motionStateStartsCleanlyAndTracksPanelEnums() {
        val main = AppleMusicMotionState(initialPanel = AppleMusicPanel.MAIN)
        assertEquals(0f, main.collapseProgress(), 1e-4f)
        assertEquals(0f, main.queueBodyAlpha(), 1e-4f)
        assertFalse(main.shouldMountQueueBody)
        assertFalse(main.shouldMountLyricsBody)

        val queue = AppleMusicMotionState(initialPanel = AppleMusicPanel.QUEUE)
        assertEquals(1f, queue.collapseProgress(), 1e-4f)
        assertEquals(1f, queue.queueBodyAlpha(), 1e-4f)
        assertEquals(0f, queue.queueBodyTranslationYPx(26f), 1e-4f)
        assertTrue(queue.shouldMountQueueBody)

        val lyrics = AppleMusicMotionState(initialPanel = AppleMusicPanel.LYRICS)
        assertEquals(1f, lyrics.collapseProgress(), 1e-4f)
        assertTrue(lyrics.shouldMountLyricsBody)
    }
}
