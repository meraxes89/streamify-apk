package com.maxrave.simpmusic.viewModel

import com.maxrave.simpmusic.extension.parseRichSyncWords
import com.streamify.amazon.catalog.AmazonAlbum
import com.streamify.amazon.catalog.AmazonArtist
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
import com.streamify.amazon.catalog.AmazonTrack
import com.streamify.amazon.catalog.AmazonTrackCredits
import com.streamify.amazon.catalog.AmazonVideoResult
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YtAtvSlyrLyricsPipelineTest {
    @Test
    fun fetchesByVideoIdCompilesViaSlyrAndSynthesizesRichSyncWords() = runBlocking {
        val fake =
            FakeCatalogApi(
                syncedLrc =
                    """
                    [00:13.52]Yeah
                    [00:27.33]I've been tryna call
                    [00:30.18]I've been on my own for long enough
                    """.trimIndent(),
            )
        val pipeline = YtAtvSlyrLyricsPipeline(fake)

        val lyrics =
            pipeline.fetchAndCompile(
                videoId = "4NRXx6U8ABQ",
                title = "Blinding Lights",
                artist = "The Weeknd",
                durationSeconds = 200,
            )

        assertEquals("4NRXx6U8ABQ", fake.lastVideoId)
        val result = assertNotNull(lyrics)
        assertEquals("RICH_SYNCED", result.syncType)
        val lines = assertNotNull(result.lines)
        assertEquals(3, lines.size)

        // Line 1: 13520ms -> 27330ms
        assertEquals("13520", lines[0].startTimeMs)
        assertEquals("27330", lines[0].endTimeMs)

        // Verify RichSyncParser round-trip on line 2 ("I've been tryna call")
        val parsed =
            assertNotNull(
                parseRichSyncWords(
                    words = lines[1].words,
                    lineStartTimeMs = lines[1].startTimeMs,
                    lineEndTimeMs = lines[1].endTimeMs,
                ),
            )
        assertEquals(4, parsed.words.size)
        assertTrue(parsed.words.zipWithNext().all { (a, b) -> a.startTimeMs <= b.startTimeMs })
        assertTrue(parsed.words.all { it.startTimeMs in 27330L..30180L })
    }

    @Test
    fun normalizesOutOfOrderTimestampsMonotonicallyViaSlyr() {
        val pipeline = YtAtvSlyrLyricsPipeline(FakeCatalogApi())
        val outOfOrderLrc =
            """
            [00:20.00]Second line
            [00:10.00]First line
            """.trimIndent()

        val lyrics = assertNotNull(pipeline.compileToRichSyncedLyrics(outOfOrderLrc))
        val lines = assertNotNull(lyrics.lines)
        assertEquals(2, lines.size)
        assertEquals("10000", lines[0].startTimeMs)
        assertEquals("20000", lines[1].startTimeMs)
        assertTrue(lines[0].words.contains("First"))
        assertTrue(lines[1].words.contains("Second"))
    }

    @Test
    fun returnsNullForUnsyncedOrBlankLyrics() = runBlocking {
        val unsyncedFake = FakeCatalogApi(syncedLrc = "Plain line without timestamps\nAnother line")
        val pipeline = YtAtvSlyrLyricsPipeline(unsyncedFake)

        val result = pipeline.fetchAndCompile("vid-1", "Song", "Artist", 180)

        assertNull(result)
    }

    @Test
    fun returnsNullGracefullyWhenProviderThrows() = runBlocking {
        val failingFake = FakeCatalogApi(error = IllegalStateException("Network timeout"))
        val pipeline = YtAtvSlyrLyricsPipeline(failingFake)

        val result = pipeline.fetchAndCompile("vid-2", "Song", "Artist", 180)

        assertNull(result)
    }

    private class FakeCatalogApi(
        private val syncedLrc: String? = null,
        private val error: Throwable? = null,
    ) : AmazonCatalogApi {
        var lastVideoId: String? = null

        override suspend fun getLyrics(
            track: String,
            artist: String,
            durationSeconds: Int?,
            videoId: String?,
        ): AmazonLyricsResult {
            lastVideoId = videoId
            error?.let { throw it }
            return AmazonLyricsResult(
                track = track,
                artist = artist,
                durationSeconds = durationSeconds,
                syncedLyrics = syncedLrc,
                source = "ytm-atv",
            )
        }

        override suspend fun getLyrics(track: String, artist: String, durationSeconds: Int?): AmazonLyricsResult =
            getLyrics(track, artist, durationSeconds, null)

        override suspend fun getHome(territory: String): AmazonHomeResult = error("unused")
        override suspend fun search(query: String, territory: String, limit: Int): AmazonSearchResult = error("unused")
        override suspend fun instantSearch(query: String, territory: String, limit: Int, contentTier: String): AmazonInstantSearchResult = error("unused")
        override suspend fun getBrowse(browseId: String, territory: String): AmazonBrowseResult? = error("unused")
        override suspend fun getNext(trackOrAsin: String, territory: String): AmazonNextResult = error("unused")
        override suspend fun getNext(track: AmazonTrack, territory: String): AmazonNextResult = error("unused")
        override fun getThumb(url: String?, size: Int): String = ""
        override suspend fun scrapePlaylist(urlOrAsin: String, territory: String): AmazonPlaylist? = error("unused")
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
