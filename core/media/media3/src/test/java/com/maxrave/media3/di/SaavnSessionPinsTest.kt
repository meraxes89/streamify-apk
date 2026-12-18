package com.maxrave.media3.di

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SaavnSessionPinsTest {

    @Test
    fun pinAndLookupRoundTrip() {
        val pins = SaavnSessionPins(maxEntries = 2)

        assertNull(pins.pinOf("track-a"))
        pins.pin("track-a", SaavnSessionProvider.SAAVN)
        pins.pin("track-b", SaavnSessionProvider.YOUTUBE)

        assertEquals(SaavnSessionProvider.SAAVN, pins.pinOf("track-a"))
        assertEquals(SaavnSessionProvider.YOUTUBE, pins.pinOf("track-b"))
    }

    @Test
    fun repinKeepsFirstProvider() {
        // #564/#573: a position-0 re-open (or a second loader thread) resolving the
        // same mediaId must never flip the provider chunks were served under.
        val pins = SaavnSessionPins()

        pins.pin("track-a", SaavnSessionProvider.YOUTUBE)
        pins.pin("track-a", SaavnSessionProvider.SAAVN)
        assertEquals(SaavnSessionProvider.YOUTUBE, pins.pinOf("track-a"))

        pins.pin("track-b", SaavnSessionProvider.SAAVN)
        pins.pin("track-b", SaavnSessionProvider.YOUTUBE)
        assertEquals(SaavnSessionProvider.SAAVN, pins.pinOf("track-b"))
    }

    @Test
    fun clearAllowsFreshDecisionAndRepinAfterEviction() {
        val pins = SaavnSessionPins(maxEntries = 2)

        pins.pin("track-a", SaavnSessionProvider.YOUTUBE)
        pins.nextEpoch("track-a")
        assertNull(pins.pinOf("track-a"))

        // A fresh playback session re-decides after clear (#573 review).
        pins.pin("track-a", SaavnSessionProvider.SAAVN)
        assertEquals(SaavnSessionProvider.SAAVN, pins.pinOf("track-a"))

        // Evicted entries can also be re-decided.
        pins.pin("track-b", SaavnSessionProvider.YOUTUBE)
        pins.pin("track-c", SaavnSessionProvider.YOUTUBE)
        pins.pin("track-a", SaavnSessionProvider.YOUTUBE)
        assertEquals(SaavnSessionProvider.YOUTUBE, pins.pinOf("track-a"))
    }

    @Test
    fun forcePinOverwritesFirstWriterWins() {
        // #575: the hot-swap promotion (and revert) is the one deliberate
        // exception to first-writer-wins, at a player boundary.
        val pins = SaavnSessionPins()

        pins.pin("track-a", SaavnSessionProvider.YOUTUBE)
        pins.forcePin("track-a", SaavnSessionProvider.SAAVN)
        assertEquals(SaavnSessionProvider.SAAVN, pins.pinOf("track-a"))

        pins.forcePin("track-a", SaavnSessionProvider.YOUTUBE)
        assertEquals(SaavnSessionProvider.YOUTUBE, pins.pinOf("track-a"))

        pins.forcePin("track-b", SaavnSessionProvider.SAAVN)
        assertEquals(SaavnSessionProvider.SAAVN, pins.pinOf("track-b"))
    }

    @Test
    fun nextEpochDropsPreviousPlayPinAndRedecides() {
        // ADR-027: repeat-one / stop→replay / fresh loads roll the pin epoch;
        // the previous play's pin must never govern the new instance.
        val pins = SaavnSessionPins()

        pins.pin("track-a", SaavnSessionProvider.YOUTUBE)
        assertEquals(SaavnSessionProvider.YOUTUBE, pins.pinOf("track-a"))

        val epoch = pins.nextEpoch("track-a")
        assertNull(pins.pinOf("track-a"))

        pins.pin("track-a", SaavnSessionProvider.SAAVN)
        assertEquals(SaavnSessionProvider.SAAVN, pins.pinOf("track-a"))
        assertEquals(1L, epoch)
        assertEquals(2L, pins.nextEpoch("track-a"))
        assertNull(pins.pinOf("track-a"))
    }

    @Test
    fun firstWriterWinsStillHoldsWithinAnEpoch() {
        val pins = SaavnSessionPins()
        pins.nextEpoch("track-a")

        pins.pin("track-a", SaavnSessionProvider.YOUTUBE)
        pins.pin("track-a", SaavnSessionProvider.SAAVN)
        assertEquals(SaavnSessionProvider.YOUTUBE, pins.pinOf("track-a"))

        // forcePin (hot-swap handoff) still overwrites within the epoch.
        pins.forcePin("track-a", SaavnSessionProvider.SAAVN)
        assertEquals(SaavnSessionProvider.SAAVN, pins.pinOf("track-a"))
    }

    @Test
    fun epochsAreBoundedLikePins() {
        // Review #576 class: epoch registrations must not grow one entry per
        // distinct track for the process lifetime. An evicted registration
        // reads as epoch 0, so its pins simply re-decide.
        val pins = SaavnSessionPins(maxEntries = 2)

        pins.nextEpoch("track-a")
        pins.nextEpoch("track-b")
        pins.nextEpoch("track-c")
        pins.pin("track-c", SaavnSessionProvider.SAAVN)
        assertEquals(SaavnSessionProvider.SAAVN, pins.pinOf("track-c"))

        // track-a's registration was evicted: nextEpoch restarts its counter
        // and its (evicted) pin re-decides cleanly.
        assertEquals(1L, pins.nextEpoch("track-a"))
        assertNull(pins.pinOf("track-a"))
    }

    @Test
    fun eldestEntryEvictedBeyondCapacity() {
        val pins = SaavnSessionPins(maxEntries = 2)

        pins.pin("track-a", SaavnSessionProvider.SAAVN)
        pins.pin("track-b", SaavnSessionProvider.SAAVN)
        pins.pin("track-c", SaavnSessionProvider.SAAVN)

        assertNull(pins.pinOf("track-a"))
        assertEquals(SaavnSessionProvider.SAAVN, pins.pinOf("track-b"))
        assertEquals(SaavnSessionProvider.SAAVN, pins.pinOf("track-c"))
    }
}