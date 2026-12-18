package com.maxrave.media3.exoplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pins the two-slot pending-swap store (ADR-027): the playing track and the
 * precached next track stay armed simultaneously so a crossfade commit finds
 * its win parked; overflow evicts eldest-first, never the newest entry.
 */
class SaavnPendingSwapStoreTest {
    private fun swap(
        videoId: String,
        prepareAttempts: Int = 0,
    ) = PendingHotSwap(
        videoId = videoId,
        url = "https://example.invalid/$videoId.m4a",
        claimedBitrateBps = 320_000,
        resolvedAtElapsedMs = 1_000L,
        prepareAttempts = prepareAttempts,
    )

    @Test
    fun upsertGetRemoveRoundTrip() {
        val store = PendingHotSwapStore()
        assertNull(store.get("track-a"))

        store.upsert(swap("track-a"))
        assertEquals(swap("track-a"), store.get("track-a"))

        // Re-upsert (prepare-retry bookkeeping) replaces in place.
        store.upsert(swap("track-a", prepareAttempts = 1))
        assertEquals(1, store.get("track-a")?.prepareAttempts)

        store.remove("track-a")
        assertNull(store.get("track-a"))
    }

    @Test
    fun holdsActiveAndPrecachedSimultaneously() {
        val store = PendingHotSwapStore()
        store.upsert(swap("track-a"))
        store.upsert(swap("track-b"))

        assertEquals(swap("track-a"), store.get("track-a"))
        assertEquals(swap("track-b"), store.get("track-b"))
    }

    @Test
    fun overflowEvictsEldestNeverNewest() {
        val store = PendingHotSwapStore()
        store.upsert(swap("track-a"))
        store.upsert(swap("track-b"))
        store.upsert(swap("track-c"))

        assertNull(store.get("track-a"))
        assertEquals(swap("track-b"), store.get("track-b"))
        assertEquals(swap("track-c"), store.get("track-c"))
    }

    @Test
    fun protectedEntrySurvivesOverflow() {
        // ADR-029 review: the playing track's ticket is protected from
        // eviction by later scan/prefetch wins.
        val store = PendingHotSwapStore()
        store.upsert(swap("track-a"), protectedVideoId = "track-a")
        store.upsert(swap("track-b"), protectedVideoId = "track-a")
        store.upsert(swap("track-c"), protectedVideoId = "track-a")

        assertEquals(swap("track-a"), store.get("track-a"))
        assertEquals(swap("track-c"), store.get("track-c"))
        assertNull(store.get("track-b"))
    }
}
