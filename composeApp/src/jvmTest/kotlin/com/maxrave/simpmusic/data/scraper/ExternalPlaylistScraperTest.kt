package com.maxrave.simpmusic.data.scraper

import com.streamify.amazon.catalog.AmazonAlbum
import com.streamify.amazon.catalog.AmazonArtist
import com.streamify.amazon.catalog.AmazonArtistRef
import com.streamify.amazon.catalog.AmazonAudioBadgesResult
import com.streamify.amazon.catalog.AmazonBadgeMetadataInput
import com.streamify.amazon.catalog.AmazonBrowseResult
import com.streamify.amazon.catalog.AmazonCatalogApi
import com.streamify.amazon.catalog.AmazonCreditsInput
import com.streamify.amazon.catalog.AmazonGenreStation
import com.streamify.amazon.catalog.AmazonHomeResult
import com.streamify.amazon.catalog.AmazonInstantSearchResult
import com.streamify.amazon.catalog.AmazonLyricsResult
import com.streamify.amazon.catalog.AmazonNextResult
import com.streamify.amazon.catalog.AmazonPlaylist
import com.streamify.amazon.catalog.AmazonPodcastEpisode
import com.streamify.amazon.catalog.AmazonPodcastSearchResult
import com.streamify.amazon.catalog.AmazonPodcastShow
import com.streamify.amazon.catalog.AmazonProbeResult
import com.streamify.amazon.catalog.AmazonSearchResult
import com.streamify.amazon.catalog.AmazonStation
import com.streamify.amazon.catalog.AmazonThumbnail
import com.streamify.amazon.catalog.AmazonTrack
import com.streamify.amazon.catalog.AmazonTrackCredits
import com.streamify.amazon.catalog.AmazonVideoResult
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ExternalPlaylistScraperTest {
    @Test
    fun scrapesAmazonPlaylistLinkAndScalesThumbnails() = runBlocking {
        val fakeCatalog =
            FakeAmazonCatalog(
                playlist =
                    AmazonPlaylist(
                        id = "amzn:playlist:B01M11SBC8",
                        title = "Today's Hits",
                        tracks =
                            listOf(
                                AmazonTrack(
                                    id = "amzn:track:B088KFFWTJ",
                                    videoId = "",
                                    title = "Blinding Lights",
                                    artists = listOf(AmazonArtistRef("The Weeknd")),
                                    durationSeconds = 200,
                                    thumbnails = listOf(AmazonThumbnail("https://m.media-amazon.com/images/I/abc._SX200_.jpg")),
                                ),
                                AmazonTrack(
                                    id = "amzn:track:B0999",
                                    videoId = "",
                                    title = "Duet Song",
                                    artists = listOf(AmazonArtistRef("Artist A"), AmazonArtistRef("Artist B")),
                                    durationSeconds = 180,
                                ),
                            ),
                    ),
            )
        val scraper = ExternalPlaylistScraper(amazonCatalog = fakeCatalog)

        val result = scraper.scrape("  https://music.amazon.com/playlists/B01M11SBC8  ")

        assertEquals("Today's Hits", result.name)
        assertEquals(PlaylistSource.AMAZON_MUSIC, result.source)
        assertEquals(2, result.tracks.size)
        assertEquals("Blinding Lights", result.tracks[0].title)
        assertEquals("The Weeknd", result.tracks[0].artist)
        assertEquals(200, result.tracks[0].durationSec)
        assertEquals("https://m.media-amazon.com/images/I/abc._SX500_.jpg", result.tracks[0].thumbnailUrl)
        assertEquals("Artist A, Artist B", result.tracks[1].artist)
        assertEquals(1, fakeCatalog.scrapePlaylistCalls)
    }

    @Test
    fun scrapesAmazonAlbumLinkViaGetAlbum() = runBlocking {
        val fakeCatalog =
            FakeAmazonCatalog(
                album =
                    AmazonAlbum(
                        id = "amzn:album:B088KFFALB",
                        title = "After Hours",
                        tracks =
                            listOf(
                                AmazonTrack(
                                    id = "amzn:track:B088KFFWTJ",
                                    videoId = "",
                                    title = "Blinding Lights",
                                    artists = emptyList(),
                                    durationSeconds = 200,
                                ),
                            ),
                    ),
            )
        val scraper = ExternalPlaylistScraper(amazonCatalog = fakeCatalog)

        val result = scraper.scrape("https://music.amazon.co.uk/albums/B088KFFALB")

        assertEquals("After Hours", result.name)
        assertEquals(PlaylistSource.AMAZON_MUSIC, result.source)
        assertEquals(1, result.tracks.size)
        assertEquals("Unknown Artist", result.tracks[0].artist)
        assertEquals(1, fakeCatalog.getAlbumCalls)
        assertEquals(0, fakeCatalog.scrapePlaylistCalls)
    }

    @Test
    fun throwsWhenAmazonPlaylistHasNoTracks() {
        val fakeCatalog =
            FakeAmazonCatalog(
                playlist = AmazonPlaylist(id = "amzn:playlist:EMPTY", title = "Empty", tracks = emptyList()),
            )
        val scraper = ExternalPlaylistScraper(amazonCatalog = fakeCatalog)

        val ex =
            assertFailsWith<IllegalStateException> {
                runBlocking { scraper.scrape("https://music.amazon.com/playlists/EMPTY") }
            }
        assertTrue(ex.message.orEmpty().contains("Amazon Music"))
    }

    @Test
    fun throwsWhenAmazonCatalogIsNotWired() {
        val scraper = ExternalPlaylistScraper(amazonCatalog = null)

        assertFailsWith<IllegalStateException> {
            runBlocking { scraper.scrape("https://music.amazon.com/playlists/B01M11SBC8") }
        }
    }

    @Test
    fun throwsForUnsupportedExternalUrl() {
        val scraper = ExternalPlaylistScraper(amazonCatalog = FakeAmazonCatalog())

        assertFailsWith<IllegalArgumentException> {
            runBlocking { scraper.scrape("https://example.com/playlist/123") }
        }
    }

    private class FakeAmazonCatalog(
        private val playlist: AmazonPlaylist? = null,
        private val album: AmazonAlbum? = null,
    ) : AmazonCatalogApi {
        var scrapePlaylistCalls = 0
        var getAlbumCalls = 0

        override suspend fun scrapePlaylist(urlOrAsin: String, territory: String): AmazonPlaylist? {
            scrapePlaylistCalls++
            return playlist
        }

        override suspend fun getAlbum(urlOrAsin: String, territory: String): AmazonAlbum? {
            getAlbumCalls++
            return album
        }

        override fun getThumb(url: String?, size: Int): String =
            url.orEmpty().replace(Regex("""\._S[XY]\d+_\."""), "._SX${size}_.")

        override suspend fun getHome(territory: String): AmazonHomeResult = error("unused")
        override suspend fun search(query: String, territory: String, limit: Int): AmazonSearchResult = error("unused")
        override suspend fun instantSearch(query: String, territory: String, limit: Int, contentTier: String): AmazonInstantSearchResult = error("unused")
        override suspend fun getBrowse(browseId: String, territory: String): AmazonBrowseResult? = error("unused")
        override suspend fun getNext(trackOrAsin: String, territory: String): AmazonNextResult = error("unused")
        override suspend fun getNext(track: AmazonTrack, territory: String): AmazonNextResult = error("unused")
        override suspend fun getLyrics(track: String, artist: String, durationSeconds: Int?): AmazonLyricsResult = error("unused")
        override suspend fun probe(territory: String): AmazonProbeResult = error("unused")
        override suspend fun getPlaylist(urlOrAsin: String, territory: String): AmazonPlaylist? = error("unused")
        override suspend fun getArtist(urlOrAsin: String, territory: String): AmazonArtist? = error("unused")
        override suspend fun searchPodcasts(query: String, territory: String, limit: Int): AmazonPodcastSearchResult = error("unused")
        override suspend fun getPodcastShow(showIdOrUrl: String): AmazonPodcastShow = error("unused")
        override suspend fun getPodcastEpisode(episodeIdOrUrl: String): AmazonPodcastEpisode = error("unused")
        override fun getGenreStations(): List<AmazonGenreStation> = error("unused")
        override suspend fun createStation(seedTitle: String, seedArtist: String, limit: Int): AmazonStation = error("unused")
        override fun getAudioBadges(input: AmazonBadgeMetadataInput?): AmazonAudioBadgesResult = error("unused")
        override fun getTrackCredits(input: AmazonCreditsInput?): AmazonTrackCredits? = error("unused")
        override suspend fun getMusicVideos(artistOrTrack: String): AmazonVideoResult = error("unused")
    }
}
