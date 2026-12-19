package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import kotlin.test.Test
import kotlin.test.assertEquals

class AppleMusicSliderLoadingTest {
    @Test
    fun instantCompletionHoldsForMinimumWindow() {
        assertEquals(550L, remainingSliderLoadingHoldMs(elapsedMs = 50L))
        assertEquals(600L, remainingSliderLoadingHoldMs(elapsedMs = 0L))
    }

    @Test
    fun completionAfterMinimumWindowExitsImmediately() {
        assertEquals(0L, remainingSliderLoadingHoldMs(elapsedMs = 600L))
        assertEquals(0L, remainingSliderLoadingHoldMs(elapsedMs = 1_450L))
    }
}
