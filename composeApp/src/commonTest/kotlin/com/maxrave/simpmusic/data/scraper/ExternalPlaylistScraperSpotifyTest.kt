package com.maxrave.simpmusic.data.scraper

import com.maxrave.simpmusic.data.scraper.spotify.SpotifyPlaylistFetch
import com.maxrave.simpmusic.data.scraper.spotify.SpotifyPlaylistGateway
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExternalPlaylistScraperSpotifyTest {
    @Test
    fun returnsEveryPathfinderTrackInsteadOfTheEmbedPage() = runTest {
        val scraper =
            ExternalPlaylistScraper(
                spotifyPlaylistGateway =
                    FakeSpotifyGateway(
                        SpotifyPlaylistFetch(
                            name = "Big Playlist",
                            tracks = (1..250).map { ScrapedTrack(title = "Track $it", artist = "Artist") },
                            totalCount = 250,
                            isPartial = false,
                        ),
                    ),
            )

        val result = scraper.scrapeSpotify("https://open.spotify.com/playlist/abc")

        assertEquals("Big Playlist", result.name)
        assertEquals(250, result.tracks.size)
        assertEquals(250, result.expectedTrackCount)
        assertFalse(result.isPartial)
    }

    @Test
    fun propagatesAPartialPathfinderResult() = runTest {
        val scraper =
            ExternalPlaylistScraper(
                spotifyPlaylistGateway =
                    FakeSpotifyGateway(
                        SpotifyPlaylistFetch(
                            name = "Half",
                            tracks = (1..100).map { ScrapedTrack(title = "Track $it", artist = "Artist") },
                            totalCount = 200,
                            isPartial = true,
                        ),
                    ),
            )

        val result = scraper.scrapeSpotify("spotify:playlist:abc")

        assertEquals(100, result.tracks.size)
        assertEquals(200, result.expectedTrackCount)
        assertTrue(result.isPartial)
    }

    @Test
    fun rejectsAnEmptySpotifyId() = runTest {
        val scraper = ExternalPlaylistScraper(spotifyPlaylistGateway = FakeSpotifyGateway(null))

        assertFailsWith<IllegalArgumentException> {
            scraper.scrapeSpotify("https://example.com/not-spotify")
        }
    }

    private class FakeSpotifyGateway(private val result: SpotifyPlaylistFetch?) : SpotifyPlaylistGateway {
        override suspend fun fetchPlaylist(playlistId: String): SpotifyPlaylistFetch =
            result ?: SpotifyPlaylistFetch(null, emptyList(), null, isPartial = true)
    }
}
