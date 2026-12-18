package com.maxrave.media3.exoplayer

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ManualTrackSwitchFixTest {
    @Test
    fun freshLoadAtZeroWithoutPrecacheDoesNotSeek() {
        assertFalse(
            shouldSeekOnTrackLoad(
                startPositionMs = 0L,
                hasPrecachedEntry = false,
                outgoingWasPlaying = true,
            ),
        )
    }

    @Test
    fun precachePromotionWhileOutgoingWasPlayingFlushesWithZeroSeek() {
        assertTrue(
            shouldSeekOnTrackLoad(
                startPositionMs = 0L,
                hasPrecachedEntry = true,
                outgoingWasPlaying = true,
            ),
        )
    }

    @Test
    fun precachePromotionAfterEndedAutoAdvanceDoesNotSeek() {
        assertFalse(
            shouldSeekOnTrackLoad(
                startPositionMs = 0L,
                hasPrecachedEntry = true,
                outgoingWasPlaying = false,
            ),
        )
    }

    @Test
    fun nonZeroStartPositionAlwaysSeeks() {
        assertTrue(
            shouldSeekOnTrackLoad(
                startPositionMs = 15_000L,
                hasPrecachedEntry = false,
                outgoingWasPlaying = false,
            ),
        )
        assertTrue(
            shouldSeekOnTrackLoad(
                startPositionMs = 1_500L,
                hasPrecachedEntry = true,
                outgoingWasPlaying = false,
            ),
        )
    }
}
