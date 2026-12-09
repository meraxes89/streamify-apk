package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pure mapping coverage for the pager-adapted song-info slide (#538 P1).
 * The modifier only reads [PagerState.currentPageOffsetFraction] inside
 * `graphicsLayer`; this fraction-to-pixels mapping is the whole contract.
 */
class SlidingSongInfoTest {
    @Test
    fun restOffsetLeavesInfoHome() {
        assertEquals(0f, songInfoTranslationX(0f, 360f), 0.001f)
        assertEquals(0f, songInfoTranslationX(0f, 0f), 0.001f)
    }

    @Test
    fun forwardSwipeSlidesInfoLeftWithFinger() {
        // Positive fraction = advancing toward the next page.
        assertEquals(-90f, songInfoTranslationX(0.25f, 360f), 0.001f)
        assertEquals(-180f, songInfoTranslationX(0.5f, 360f), 0.001f)
    }

    @Test
    fun backwardSwipeSlidesInfoRightWithFinger() {
        assertEquals(90f, songInfoTranslationX(-0.25f, 360f), 0.001f)
    }

    @Test
    fun translationClampsAtOnePageWidth() {
        assertEquals(-360f, songInfoTranslationX(1.5f, 360f), 0.001f)
        assertEquals(360f, songInfoTranslationX(-1.5f, 360f), 0.001f)
    }

    @Test
    fun zeroWidthSlotNeverTranslates() {
        assertEquals(0f, songInfoTranslationX(0.5f, 0f), 0.001f)
        assertEquals(0f, songInfoTranslationX(-0.5f, -10f), 0.001f)
    }
}