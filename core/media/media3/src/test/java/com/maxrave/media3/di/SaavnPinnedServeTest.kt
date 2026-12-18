package com.maxrave.media3.di

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the strict-provenance serve gate (ADR-026): a YouTube-pinned session
 * never serves an itag-0 Saavn row under the plain videoId key, whatever the
 * upgrade toggle state. Unpinned and Saavn-pinned sessions keep their
 * existing serves.
 */
class SaavnPinnedServeTest {
    @Test
    fun pinnedYouTubeNeverServesSaavnRowUnderPlainKey() {
        assertFalse(pinnedYouTubeMayServeRow(SaavnSessionProvider.YOUTUBE, itag = 0))
    }

    @Test
    fun pinnedYouTubeStillServesYouTubeRows() {
        assertTrue(pinnedYouTubeMayServeRow(SaavnSessionProvider.YOUTUBE, itag = 251))
        assertTrue(pinnedYouTubeMayServeRow(SaavnSessionProvider.YOUTUBE, itag = 140))
    }

    @Test
    fun unpinnedAndSaavnPinnedSessionsUnaffected() {
        assertTrue(pinnedYouTubeMayServeRow(pin = null, itag = 0))
        assertTrue(pinnedYouTubeMayServeRow(SaavnSessionProvider.SAAVN, itag = 0))
    }
}
