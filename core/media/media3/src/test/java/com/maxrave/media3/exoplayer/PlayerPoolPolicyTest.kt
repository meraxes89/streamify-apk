package com.maxrave.media3.exoplayer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerPoolPolicyTest {
    @Test
    fun poolCapsIdlePrecachePlayersToOne() {
        assertEquals(1, MAX_IDLE_PRECACHE_PLAYERS)
    }

    @Test
    fun preSeekRunsOnlyForNonZeroStartPosition() {
        assertFalse(shouldPreSeekOnTrackLoad(0L))
        assertFalse(shouldPreSeekOnTrackLoad(-1L))
        assertTrue(shouldPreSeekOnTrackLoad(1_500L))
    }
}
