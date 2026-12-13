package com.maxrave.simpmusic.ui.mini_player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * MiniPlayerManager state contract (#619): the mini player window starts
 * closed, opens on demand, and — because the desktop lane constructs the
 * window per open — toggling is a plain boolean the window code reads
 * through Compose state. There is deliberately no persistence: a restart
 * always finds the mini player closed.
 */
class MiniPlayerManagerTest {

    @Test
    fun startsClosed() {
        // A static object whose first read is `true` would open a window on
        // every launch; the manager must default to closed.
        assertFalse(MiniPlayerManager.isOpen)
    }

    @Test
    fun openFlipsTheState() {
        MiniPlayerManager.isOpen = true
        try {
            assertTrue(MiniPlayerManager.isOpen)
        } finally {
            MiniPlayerManager.isOpen = false
        }
    }

    @Test
    fun closeFlipsItBack() {
        MiniPlayerManager.isOpen = true
        MiniPlayerManager.isOpen = false
        assertFalse(MiniPlayerManager.isOpen)
    }

    @Test
    fun togglingRoundTrips() {
        val initial = MiniPlayerManager.isOpen
        MiniPlayerManager.isOpen = !initial
        assertTrue(MiniPlayerManager.isOpen != initial)
        MiniPlayerManager.isOpen = initial
        assertTrue(MiniPlayerManager.isOpen == initial)
    }
}
