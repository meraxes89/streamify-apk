package com.maxrave.media3.exoplayer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoLegFallbackTrackerTest {
    @Test
    fun marksUnreachableUntilTtlExpires() {
        var now = 1_000L
        val tracker = VideoLegFallbackTracker(ttlMs = 10_000L, nowMs = { now })

        assertFalse(tracker.isUnreachable("track_1"))
        tracker.markUnreachable("track_1")
        assertTrue(tracker.isUnreachable("track_1"))
        assertFalse(tracker.isUnreachable("track_2"))

        now = 10_999L
        assertTrue(tracker.isUnreachable("track_1"))

        now = 11_000L
        assertFalse(tracker.isUnreachable("track_1"))
    }

    @Test
    fun ignoresBlankTrackIdAndClearsAllEntries() {
        val tracker = VideoLegFallbackTracker(ttlMs = 60_000L, nowMs = { 0L })
        tracker.markUnreachable("")
        assertFalse(tracker.isUnreachable(""))

        tracker.markUnreachable("track_a")
        tracker.markUnreachable("track_b")
        assertTrue(tracker.isUnreachable("track_a"))
        tracker.clear()
        assertFalse(tracker.isUnreachable("track_a"))
        assertFalse(tracker.isUnreachable("track_b"))
    }
}
