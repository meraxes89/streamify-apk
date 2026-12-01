package com.maxrave.simpmusic.viewModel

import com.streamify.amazon.catalog.AmazonAlbum
import com.streamify.amazon.catalog.AmazonAlbumRef
import com.streamify.amazon.catalog.AmazonArtist
import com.streamify.amazon.catalog.AmazonArtistRef
import com.streamify.amazon.catalog.AmazonAudioBadgesResult
import com.streamify.amazon.catalog.AmazonBadgeMetadataInput
import com.streamify.amazon.catalog.AmazonBrowseResult
import com.streamify.amazon.catalog.AmazonCatalogApi
import com.streamify.amazon.catalog.AmazonCredits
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
import com.streamify.amazon.catalog.AmazonTrack
import com.streamify.amazon.catalog.AmazonTrackCredits
import com.streamify.amazon.catalog.AmazonVideoResult
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AmazonTrackCreditsResolverTest {
    @Test
    fun prefersExactTitleMatchAndExtractsCredits() = runBlocking {
        val fake =
            FakeAmazonCatalogApi(
                searchResult =
                    AmazonSearchResult(
                        query = "Blinding Lights The Weeknd",
                        tracks =
                            listOf(
                                AmazonTrack(
                                    id = "amzn:track:B000001",
                                    videoId = "",
                                    title = "Blinding Lights (Live)",
                                    artists = listOf(AmazonArtistRef("The Weeknd")),
                                    rawAsin = "B000001",
                                ),
                                AmazonTrack(
                                    id = "amzn:track:B088KFFWTJ",
                                    videoId = "",
                                    title = "Blinding Lights",
                                    artists = listOf(AmazonArtistRef("The Weeknd")),
                                    album = AmazonAlbumRef("After Hours", "B088KFFALB"),
                                    releaseDate = "2020-03-20",
                                    label = "XO / Republic Records",
                                    rawAsin = "B088KFFWTJ",
                                ),
                            ),
                    ),
            )
        val resolver = AmazonTrackCreditsResolver(fake)

        val res = resolver.resolve("vid-1", "Blinding Lights", "The Weeknd")

        assertNull(res.error)
        val credits = assertNotNull(res.credits)
        assertEquals("B088KFFWTJ", credits.asin)
        assertEquals("Blinding Lights", credits.title)
        assertEquals("After Hours", credits.album?.name)
        assertEquals(2020, credits.releaseYear)
        assertEquals("XO / Republic Records", credits.label)
        assertEquals("℗ XO / Republic Records", credits.copyright)
        assertEquals(1, fake.searchCalls)
        assertEquals(0, fake.albumCalls)
    }

    @Test
    fun enrichesReleaseDateFromAlbumWhenTrackReleaseDateMissing() = runBlocking {
        val fake =
            FakeAmazonCatalogApi(
                searchResult =
                    AmazonSearchResult(
                        query = "Starboy The Weeknd",
                        tracks =
                            listOf(
                                AmazonTrack(
                                    id = "amzn:track:B01MSTAR",
                                    videoId = "",
                                    title = "Starboy",
                                    artists = listOf(AmazonArtistRef("The Weeknd")),
                                    album = AmazonAlbumRef("Starboy", "B01MALBUM"),
                                    releaseDate = null,
                                    rawAsin = "B01MSTAR",
                                ),
                            ),
                    ),
                albumResult =
                    AmazonAlbum(
                        id = "amzn:album:B01MALBUM",
                        title = "Starboy (Deluxe)",
                        releaseDate = "2016-11-25",
                        releaseYear = 2016,
                    ),
            )
        val resolver = AmazonTrackCreditsResolver(fake)

        val res = resolver.resolve("vid-2", "Starboy", "The Weeknd")

        assertNull(res.error)
        val credits = assertNotNull(res.credits)
        assertEquals("2016-11-25", credits.releaseDate)
        assertEquals(2016, credits.releaseYear)
        assertEquals(1, fake.albumCalls)
    }

    @Test
    fun cachesResolvedCreditsPerVideoId() = runBlocking {
        val fake =
            FakeAmazonCatalogApi(
                searchResult =
                    AmazonSearchResult(
                        query = "Believer Imagine Dragons",
                        tracks =
                            listOf(
                                AmazonTrack(
                                    id = "amzn:track:B07BELIEVE",
                                    videoId = "",
                                    title = "Believer",
                                    artists = listOf(AmazonArtistRef("Imagine Dragons")),
                                    releaseDate = "2017-02-01",
                                    rawAsin = "B07BELIEVE",
                                ),
                            ),
                    ),
            )
        val resolver = AmazonTrackCreditsResolver(fake)

        val first = resolver.resolve("vid-3", "Believer", "Imagine Dragons")
        val second = resolver.resolve("vid-3", "Believer", "Imagine Dragons")

        assertNotNull(first.credits)
        assertEquals(first.credits, second.credits)
        assertEquals(first.credits, resolver.getCached("vid-3"))
        assertEquals(1, fake.searchCalls)
    }

    @Test
    fun returnsGracefulErrorWhenNoTracksFound() = runBlocking {
        val fake = FakeAmazonCatalogApi(searchResult = AmazonSearchResult(query = "Unknown"))
        val resolver = AmazonTrackCreditsResolver(fake)

        val res = resolver.resolve("vid-4", "Unknown", "")

        assertNull(res.credits)
        assertEquals("No catalog credits found for this track.", res.error)
    }

    @Test
    fun doesNotLeakRawExceptionMessageWhenSearchFails() = runBlocking {
        val fake = FakeAmazonCatalogApi(searchError = IllegalStateException("element class og7 is not a json primitive"))
        val resolver = AmazonTrackCreditsResolver(fake)

        val res = resolver.resolve("vid-5", "Song", "Artist")

        assertNull(res.credits)
        assertEquals("No catalog credits found for this track.", res.error)
    }

    @Test
    fun stripsAmznAlbumPrefixWhenEnrichingReleaseDate() = runBlocking {
        val fake =
            FakeAmazonCatalogApi(
                searchResult =
                    AmazonSearchResult(
                        query = "Starboy The Weeknd",
                        tracks =
                            listOf(
                                AmazonTrack(
                                    id = "amzn:track:B01MSTAR",
                                    videoId = "",
                                    title = "Starboy",
                                    artists = listOf(AmazonArtistRef("The Weeknd")),
                                    album = AmazonAlbumRef("Starboy", "amzn:album:B01MALBUM"),
                                    releaseDate = null,
                                    rawAsin = "B01MSTAR",
                                ),
                            ),
                    ),
                albumResult =
                    AmazonAlbum(
                        id = "amzn:album:B01MALBUM",
                        title = "Starboy",
                        releaseDate = "2016-11-25",
                        releaseYear = 2016,
                    ),
            )
        val resolver = AmazonTrackCreditsResolver(fake)

        val res = resolver.resolve("vid-6", "Starboy", "The Weeknd")

        assertNull(res.error)
        assertNotNull(res.credits)
        assertEquals("B01MALBUM", fake.lastAlbumArg)
    }

    @Test
    fun skipsNetworkCallForBlankVideoIdOrTitle() = runBlocking {
        val fake = FakeAmazonCatalogApi()
        val resolver = AmazonTrackCreditsResolver(fake)

        val res = resolver.resolve("", "Song", "Artist")

        assertNull(res.credits)
        assertEquals(0, fake.searchCalls)
    }

    private class FakeAmazonCatalogApi(
        private val searchResult: AmazonSearchResult = AmazonSearchResult(query = ""),
        private val albumResult: AmazonAlbum? = null,
        private val searchError: Throwable? = null,
    ) : AmazonCatalogApi {
        var searchCalls = 0
        var albumCalls = 0
        var lastAlbumArg: String? = null

        override suspend fun search(query: String, territory: String, limit: Int): AmazonSearchResult {
            searchCalls++
            searchError?.let { throw it }
            return searchResult
        }

        override suspend fun getAlbum(urlOrAsin: String, territory: String): AmazonAlbum? {
            albumCalls++
            lastAlbumArg = urlOrAsin
            return albumResult
        }

        override fun getTrackCredits(input: AmazonCreditsInput?): AmazonTrackCredits? =
            AmazonCredits.extractTrackCredits(input)

        override suspend fun getHome(territory: String): AmazonHomeResult = error("unused")
        override suspend fun instantSearch(query: String, territory: String, limit: Int, contentTier: String): AmazonInstantSearchResult = error("unused")
        override suspend fun getBrowse(browseId: String, territory: String): AmazonBrowseResult? = error("unused")
        override suspend fun getNext(trackOrAsin: String, territory: String): AmazonNextResult = error("unused")
        override suspend fun getNext(track: AmazonTrack, territory: String): AmazonNextResult = error("unused")
        override fun getThumb(url: String?, size: Int): String = ""
        override suspend fun scrapePlaylist(urlOrAsin: String, territory: String): AmazonPlaylist? = error("unused")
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
        override suspend fun getMusicVideos(artistOrTrack: String): AmazonVideoResult = error("unused")
    }
}
