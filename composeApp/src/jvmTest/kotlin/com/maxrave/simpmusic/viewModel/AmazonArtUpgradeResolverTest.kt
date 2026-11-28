package com.maxrave.simpmusic.viewModel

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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AmazonArtUpgradeResolverTest {
    @Test
    fun skipsGoogleUserContentAndVideoTracks() {
        val fake = FakeCatalogApi()
        val resolver = AmazonArtUpgradeResolver(fake)

        assertFalse(resolver.needsArtUpgrade("https://lh3.googleusercontent.com/abc=w544-h544", isVideo = false))
        assertFalse(resolver.needsArtUpgrade("https://i.ytimg.com/vi/abc/hqdefault.jpg", isVideo = true))
        assertTrue(resolver.needsArtUpgrade("https://i.ytimg.com/vi/abc/hqdefault.jpg", isVideo = false))

        val skipped =
            runBlocking {
                resolver.resolve(
                    videoId = "vid-1",
                    title = "Blinding Lights",
                    artist = "The Weeknd",
                    durationSeconds = 200,
                    currentArtworkUrl = "https://lh3.googleusercontent.com/abc=w544-h544",
                    isVideo = false,
                )
            }
        assertNull(skipped)
        assertEquals(0, fake.searchCalls)
    }

    @Test
    fun upgradesYtImgUrlAndScalesTo600Px() = runBlocking {
        val fake =
            FakeCatalogApi(
                tracks =
                    listOf(
                        AmazonTrack(
                            id = "amzn:track:B088KFFWTJ",
                            videoId = "",
                            title = "Blinding Lights",
                            artists = listOf(AmazonArtistRef("The Weeknd")),
                            durationSeconds = 200,
                            thumbnails = listOf(AmazonThumbnail("https://m.media-amazon.com/images/I/cover._SX200_.jpg")),
                        ),
                    ),
            )
        val resolver = AmazonArtUpgradeResolver(fake)

        val upgraded =
            resolver.resolve(
                videoId = "vid-2",
                title = "Blinding Lights (Official Audio)",
                artist = "The Weeknd - Topic",
                durationSeconds = 201,
                currentArtworkUrl = "https://i.ytimg.com/vi/4NRXx6U8ABQ/maxresdefault.jpg",
                isVideo = false,
            )

        assertEquals("https://m.media-amazon.com/images/I/cover._SX600_.jpg", upgraded)
        assertEquals(upgraded, resolver.getCached("vid-2"))
    }

    @Test
    fun rejectsRemixMismatchToPreventWrongCoverDrift() = runBlocking {
        val fake =
            FakeCatalogApi(
                tracks =
                    listOf(
                        AmazonTrack(
                            id = "amzn:track:REMIX1",
                            videoId = "",
                            title = "Blinding Lights (Chromatics Remix)",
                            artists = listOf(AmazonArtistRef("The Weeknd")),
                            durationSeconds = 200,
                            thumbnails = listOf(AmazonThumbnail("https://m.media-amazon.com/images/I/remix._SX200_.jpg")),
                        ),
                    ),
            )
        val resolver = AmazonArtUpgradeResolver(fake)

        val upgraded =
            resolver.resolve(
                videoId = "vid-3",
                title = "Blinding Lights",
                artist = "The Weeknd",
                durationSeconds = 200,
                currentArtworkUrl = "https://i.ytimg.com/vi/abc/hqdefault.jpg",
                isVideo = false,
            )

        assertNull(upgraded)
    }

    @Test
    fun rejectsDurationDriftOver15Seconds() = runBlocking {
        val fake =
            FakeCatalogApi(
                tracks =
                    listOf(
                        AmazonTrack(
                            id = "amzn:track:LONG1",
                            videoId = "",
                            title = "Blinding Lights",
                            artists = listOf(AmazonArtistRef("The Weeknd")),
                            durationSeconds = 260,
                            thumbnails = listOf(AmazonThumbnail("https://m.media-amazon.com/images/I/long._SX200_.jpg")),
                        ),
                    ),
            )
        val resolver = AmazonArtUpgradeResolver(fake)

        val upgraded =
            resolver.resolve(
                videoId = "vid-4",
                title = "Blinding Lights",
                artist = "The Weeknd",
                durationSeconds = 200,
                currentArtworkUrl = "https://i.ytimg.com/vi/abc/hqdefault.jpg",
                isVideo = false,
            )

        assertNull(upgraded)
    }

    @Test
    fun cachesHitsAndAvoidsDuplicateSearchCalls() = runBlocking {
        val fake =
            FakeCatalogApi(
                tracks =
                    listOf(
                        AmazonTrack(
                            id = "amzn:track:HIT1",
                            videoId = "",
                            title = "Starboy",
                            artists = listOf(AmazonArtistRef("The Weeknd"), AmazonArtistRef("Daft Punk")),
                            durationSeconds = 230,
                            thumbnails = listOf(AmazonThumbnail("https://m.media-amazon.com/images/I/star._SX200_.jpg")),
                        ),
                    ),
            )
        val resolver = AmazonArtUpgradeResolver(fake)

        val first =
            resolver.resolve(
                videoId = "vid-5",
                title = "Starboy",
                artist = "The Weeknd",
                durationSeconds = 230,
                currentArtworkUrl = "https://i.ytimg.com/vi/star/hqdefault.jpg",
                isVideo = false,
            )
        val second =
            resolver.resolve(
                videoId = "vid-5",
                title = "Starboy",
                artist = "The Weeknd",
                durationSeconds = 230,
                currentArtworkUrl = "https://i.ytimg.com/vi/star/hqdefault.jpg",
                isVideo = false,
            )

        assertEquals(first, second)
        assertEquals(1, fake.searchCalls)
    }

    private class FakeCatalogApi(
        private val tracks: List<AmazonTrack> = emptyList(),
    ) : AmazonCatalogApi {
        var searchCalls = 0

        override suspend fun search(query: String, territory: String, limit: Int): AmazonSearchResult {
            searchCalls++
            return AmazonSearchResult(query = query, tracks = tracks)
        }

        override fun getThumb(url: String?, size: Int): String =
            url.orEmpty().replace(Regex("""\._S[XY]\d+_\."""), "._SX${size}_.")

        override suspend fun getHome(territory: String): AmazonHomeResult = error("unused")
        override suspend fun instantSearch(query: String, territory: String, limit: Int, contentTier: String): AmazonInstantSearchResult = error("unused")
        override suspend fun getBrowse(browseId: String, territory: String): AmazonBrowseResult? = error("unused")
        override suspend fun getNext(trackOrAsin: String, territory: String): AmazonNextResult = error("unused")
        override suspend fun getNext(track: AmazonTrack, territory: String): AmazonNextResult = error("unused")
        override suspend fun scrapePlaylist(urlOrAsin: String, territory: String): AmazonPlaylist? = error("unused")
        override suspend fun getLyrics(track: String, artist: String, durationSeconds: Int?): AmazonLyricsResult = error("unused")
        override suspend fun probe(territory: String): AmazonProbeResult = error("unused")
        override suspend fun getAlbum(urlOrAsin: String, territory: String): AmazonAlbum? = error("unused")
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
