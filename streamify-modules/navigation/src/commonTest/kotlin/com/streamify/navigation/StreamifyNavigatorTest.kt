package com.streamify.navigation

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StreamifyNavigatorTest {
    @Test
    fun tapGateBlocksRapidDoubleTapOnSameRouteWithinWindow() {
        var nowMs = 1_000L
        val gate = NavigationTapGate(windowMs = 350L, clockMs = { nowMs })

        assertTrue(gate.tryAcquire("AlbumDestination(123)"))
        nowMs += 100L
        assertFalse(gate.tryAcquire("AlbumDestination(123)"))
        nowMs += 249L
        assertFalse(gate.tryAcquire("AlbumDestination(123)"))

        // Once 350 ms has elapsed, the same route can be navigated again.
        nowMs += 1L
        assertTrue(gate.tryAcquire("AlbumDestination(123)"))
    }

    @Test
    fun tapGateAllowsDifferentRoutesImmediatelyAndResetsOnPop() {
        var nowMs = 1_000L
        val gate = NavigationTapGate(windowMs = 350L, clockMs = { nowMs })

        assertTrue(gate.tryAcquire("AlbumDestination(123)"))
        nowMs += 50L
        assertTrue(gate.tryAcquire("ArtistDestination(456)"))

        gate.reset()
        assertTrue(gate.tryAcquire("ArtistDestination(456)"))
    }

    @Test
    fun tapGateBlocksSameRouteUntilResetOnTabSwitchOrPop() {
        var nowMs = 2_000L
        val gate = NavigationTapGate(windowMs = 350L, clockMs = { nowMs })
        val store = NavigationSeedStore()
        store.setPendingHero(HeroKeys.of(origin = "album", id = "A1", mount = "home"), entryId = "entry-1")

        assertTrue(gate.tryAcquire("AlbumDestination(A1)"))
        assertFalse(gate.tryAcquire("AlbumDestination(A1)"))

        // Simulates prepareForTopLevelTabSwitch(): reset gate + clear pending hero.
        gate.reset()
        store.clearPendingHero()
        assertFalse(store.hasPendingHero())
        assertTrue(gate.tryAcquire("AlbumDestination(A1)"))
    }

    @Test
    fun fallbackTapGateEnforcesWindowAndResetsCleanly() {
        StreamifyNavigator.resetFallbackTapGate()
        assertTrue(StreamifyNavigator.tryAcquireFallback("AlbumDestination(F1)"))
        assertFalse(StreamifyNavigator.tryAcquireFallback("AlbumDestination(F1)"))

        StreamifyNavigator.resetFallbackTapGate()
        assertTrue(StreamifyNavigator.tryAcquireFallback("AlbumDestination(F1)"))
    }
}
