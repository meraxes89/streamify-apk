package com.maxrave.simpmusic.data.scraper

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExternalPlaylistScraperSpotifyTest {
    @Test
    fun queriesWebApiWhenEmbedHits100TrackCeilingOrIsEmpty() {
        assertTrue(ExternalPlaylistScraper.shouldQuerySpotifyWebApi(0))
        assertFalse(ExternalPlaylistScraper.shouldQuerySpotifyWebApi(42))
        assertFalse(ExternalPlaylistScraper.shouldQuerySpotifyWebApi(99))
        assertTrue(ExternalPlaylistScraper.shouldQuerySpotifyWebApi(100))
        assertTrue(ExternalPlaylistScraper.shouldQuerySpotifyWebApi(120))
    }

    @Test
    fun selectsPaginatedApiTracksWhenLargerThanEmbedAndFallsBackOnFailure() {
        val embed100 = (1..100).map { ScrapedTrack(title = "Track $it", artist = "Artist", durationSec = 180) }
        val api150 = (1..150).map { ScrapedTrack(title = "Track $it", artist = "Artist", durationSec = 180) }

        val expanded = ExternalPlaylistScraper.selectSpotifyTracks(embed100, api150)
        assertEquals(150, expanded.size)

        // If Tier 2 failed and returned empty, keep Tier 1's 100 tracks
        val fallback = ExternalPlaylistScraper.selectSpotifyTracks(embed100, emptyList())
        assertEquals(100, fallback.size)
    }
}