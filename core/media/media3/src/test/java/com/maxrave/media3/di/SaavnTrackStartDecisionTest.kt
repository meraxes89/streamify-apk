package com.maxrave.media3.di

import org.junit.Assert.assertEquals
import org.junit.Test

class SaavnTrackStartDecisionTest {
    private fun decide(
        completeSaavnCache: Boolean = false,
        liveSaavnRow: Boolean = false,
        hasDownloadBytes: Boolean = false,
        hasPlayerBytes: Boolean = false,
        isPremiumYouTubeRow: Boolean = false,
    ): SaavnTrackStartDecision =
        saavnTrackStartDecision(
            completeSaavnCache = completeSaavnCache,
            liveSaavnRow = liveSaavnRow,
            hasDownloadBytes = hasDownloadBytes,
            hasPlayerBytes = hasPlayerBytes,
            isPremiumYouTubeRow = isPremiumYouTubeRow,
        )

    @Test
    fun completeSaavnCacheServesDirect() {
        assertEquals(
            SaavnTrackStartDecision.SERVE_SAAVN_CACHE,
            decide(completeSaavnCache = true, hasPlayerBytes = true),
        )
    }

    @Test
    fun liveSaavnRowServesDirect() {
        assertEquals(
            SaavnTrackStartDecision.SERVE_SAAVN_ROW,
            decide(liveSaavnRow = true, hasPlayerBytes = true),
        )
    }

    @Test
    fun warmYouTubeBytesLaunchDetached() {
        // Full and partial presence both launch: partial tracks previously
        // fell through to the cold resolve and could never hot-swap (#575).
        assertEquals(
            SaavnTrackStartDecision.LAUNCH_DETACHED_SERVE_YOUTUBE,
            decide(hasPlayerBytes = true),
        )
    }

    @Test
    fun downloadBytesNeverLaunch() {
        assertEquals(
            SaavnTrackStartDecision.SERVE_YOUTUBE,
            decide(hasPlayerBytes = true, hasDownloadBytes = true),
        )
    }

    @Test
    fun premiumRowNeverLaunches() {
        assertEquals(
            SaavnTrackStartDecision.SERVE_YOUTUBE,
            decide(hasPlayerBytes = true, isPremiumYouTubeRow = true),
        )
    }

    @Test
    fun coldTrackWithoutBytesNeverLaunches() {
        assertEquals(SaavnTrackStartDecision.SERVE_YOUTUBE, decide())
    }

    @Test
    fun saavnPresenceBeatsEveryLaunchBlocker() {
        assertEquals(
            SaavnTrackStartDecision.SERVE_SAAVN_CACHE,
            decide(
                completeSaavnCache = true,
                hasPlayerBytes = true,
                hasDownloadBytes = true,
                isPremiumYouTubeRow = true,
            ),
        )
        assertEquals(
            SaavnTrackStartDecision.SERVE_SAAVN_ROW,
            decide(
                liveSaavnRow = true,
                hasPlayerBytes = true,
                hasDownloadBytes = true,
                isPremiumYouTubeRow = true,
            ),
        )
    }
}