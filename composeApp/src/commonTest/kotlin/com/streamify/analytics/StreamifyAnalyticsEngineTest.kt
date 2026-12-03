package com.streamify.analytics

import com.maxrave.domain.data.entities.AlbumEntity
import com.maxrave.domain.data.entities.ArtistEntity
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.entities.analytics.PlaybackEventEntity
import com.maxrave.simpmusic.viewModel.AnalyticsUiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.atTime
import kotlinx.datetime.minus
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class StreamifyAnalyticsEngineTest {

    private fun testSong(
        videoId: String,
        albumId: String? = null,
        artistIds: List<String> = listOf("ch_1"),
        durationSeconds: Int = 180,
    ) = SongEntity(
        videoId = videoId,
        albumId = albumId,
        artistId = artistIds,
        artistName = listOf("Artist"),
        duration = "3:00",
        durationSeconds = durationSeconds,
        isAvailable = true,
        isExplicit = false,
        likeStatus = "",
        thumbnails = "https://example.com/$videoId.jpg",
        title = "Song $videoId",
        videoType = "SONG",
        category = null,
        resultType = null,
    )

    private fun testAlbum(browseId: String, year: String?) = AlbumEntity(
        browseId = browseId,
        audioPlaylistId = "",
        description = "",
        duration = null,
        durationSeconds = 0,
        thumbnails = null,
        title = "Album $browseId",
        trackCount = 1,
        type = "ALBUM",
        year = year,
    )

    @Test
    fun windowSumIdentityAndMidnightBoundaryAcrossAllRanges() = runTest {
        val today = LocalDate(2026, 12, 2)
        // Events spanning 90 days including exact midnight 00:00:00 boundaries
        val store = mutableListOf(
            PlaybackEventEntity(eventId = 1, timestamp = today.atTime(0, 0, 0), videoId = "v1", listenedSecond = 100),
            PlaybackEventEntity(eventId = 2, timestamp = today.atTime(23, 59, 59), videoId = "v1", listenedSecond = 120),
            PlaybackEventEntity(eventId = 3, timestamp = today.minus(DatePeriod(days = 6)).atTime(0, 0, 0), videoId = "v2", listenedSecond = 90),
            PlaybackEventEntity(eventId = 4, timestamp = today.minus(DatePeriod(days = 29)).atTime(12, 0, 0), videoId = "v3", listenedSecond = 150),
            PlaybackEventEntity(eventId = 5, timestamp = today.minus(DatePeriod(days = 89)).atTime(0, 0, 0), videoId = "v4", listenedSecond = 200),
            PlaybackEventEntity(eventId = 6, timestamp = today.minus(DatePeriod(days = 90)).atTime(23, 59, 59), videoId = "v_out", listenedSecond = 200),
        )

        val ledger = AnalyticsEventLedger(
            fetchPageAfter = { offset, limit, cutoff ->
                val cutoffMs = AnalyticsWindowBuilder.localDateTimeToKeyMs(cutoff)
                store
                    .filter { AnalyticsWindowBuilder.localDateTimeToKeyMs(it.timestamp) > cutoffMs }
                    .sortedByDescending { AnalyticsWindowBuilder.localDateTimeToKeyMs(it.timestamp) }
                    .drop(offset)
                    .take(limit)
            },
        )
        val engine = StreamifyAnalyticsEngine(
            ledger = ledger,
            resolveSong = { testSong(it) },
            resolveArtist = { ArtistEntity(channelId = it, name = "Artist $it", thumbnails = null) },
            resolveAlbum = { null },
            fetchRecentLocalEvents = { store.take(it) },
        )

        for (range in AnalyticsUiState.DayRange.entries) {
            val snap = engine.computeSnapshot(range, offset = 0, today = today)
            val bucketSum = snap.chartBuckets.sumOf { it.second }
            assertEquals(snap.stats.plays, bucketSum, "Bucket sum must equal total plays for $range")
        }

        val snap30 = engine.computeSnapshot(AnalyticsUiState.DayRange.LAST_30_DAYS, offset = 0, today = today)
        assertEquals(4L, snap30.stats.plays) // v1(x2), v2, v3 — day -29 included!
        assertEquals(6, snap30.chartBuckets.size) // 6 x 5-day buckets = full 30 days

        val snap90 = engine.computeSnapshot(AnalyticsUiState.DayRange.LAST_90_DAYS, offset = 0, today = today)
        assertEquals(5L, snap90.stats.plays) // v4 at day -89 included, v_out at day -90 excluded
        assertEquals(9, snap90.chartBuckets.size) // 9 x 10-day buckets = full 90 days
    }

    @Test
    fun ledgerDeduplicatesAndSyncsIncrementalDeltaAndResets() = runTest {
        val today = LocalDate(2026, 12, 2)
        val rows = mutableListOf(
            PlaybackEventEntity(eventId = 10, timestamp = today.atTime(10, 0, 0), videoId = "a", listenedSecond = 60),
            PlaybackEventEntity(eventId = 11, timestamp = today.atTime(11, 0, 0), videoId = "b", listenedSecond = 70),
        )
        val ledger = AnalyticsEventLedger(
            fetchPageAfter = { offset, limit, cutoff ->
                val cutoffMs = AnalyticsWindowBuilder.localDateTimeToKeyMs(cutoff)
                rows
                    .filter { AnalyticsWindowBuilder.localDateTimeToKeyMs(it.timestamp) > cutoffMs }
                    .sortedByDescending { AnalyticsWindowBuilder.localDateTimeToKeyMs(it.timestamp) }
                    .drop(offset)
                    .take(limit)
            },
            pageSize = 1, // Force multi-page fetch to exercise dedupe
        )

        val window = AnalyticsWindowBuilder.build(AnalyticsUiState.DayRange.LAST_7_DAYS, 0, today)
        assertEquals(2, ledger.getWindow(window.startInclusiveMs, window.endExclusiveMs).size)

        // New play arrives -> syncDelta picks it up without duplicating existing rows
        rows += PlaybackEventEntity(eventId = 12, timestamp = today.atTime(12, 0, 0), videoId = "c", listenedSecond = 80)
        ledger.syncDelta()
        assertEquals(3, ledger.getWindow(window.startInclusiveMs, window.endExclusiveMs).size)

        // Full reset clears ledger and re-reads empty DB
        rows.clear()
        ledger.reset()
        assertEquals(0, ledger.getWindow(window.startInclusiveMs, window.endExclusiveMs).size)
    }

    @Test
    fun consistencyFormulaAccountsForSilentDays() {
        fun pct(counts: List<Int>, totalDays: Int): Int {
            val fp = StreamifyAnalyticsEngine.computeFingerprint(
                activeDayCounts = counts,
                totalCalendarDays = totalDays,
                artistPlaysDesc = listOf(counts.sum()),
                newArtists = 1,
                distinctArtists = 1,
                distinctTracks = 1,
                plays = counts.sum(),
            )
            return (fp.consistency * 100f).roundToInt()
        }

        assertEquals(0, pct(emptyList(), 30))
        assertEquals(7, pct(listOf(10, 10), 30)) // 2/30 active days -> ~7%, not 100%!
        assertEquals(50, pct(List(15) { 10 }, 30))
        assertEquals(100, pct(List(30) { 10 }, 30))
    }

    @Test
    fun zeroDropTopTracksEnqueuesMissingHydrationAndFallsBackForLegacyDuration() = runTest {
        val today = LocalDate(2026, 12, 2)
        val events = listOf(
            // Uncached song with legacy listenedSecond = 0
            PlaybackEventEntity(eventId = 1, timestamp = today.atTime(14, 0, 0), videoId = "uncached_1", durationSecond = 150, listenedSecond = 0),
            // Cached song with album year
            PlaybackEventEntity(eventId = 2, timestamp = today.atTime(15, 0, 0), videoId = "cached_1", albumBrowseId = "alb_1", durationSecond = 200, listenedSecond = 0),
        )
        val enqueued = mutableListOf<String>()
        val ledger = AnalyticsEventLedger(
            fetchPageAfter = { offset, limit, _ ->
                if (offset == 0) events.take(limit) else emptyList()
            },
        )
        val engine = StreamifyAnalyticsEngine(
            ledger = ledger,
            resolveSong = { id -> if (id == "cached_1") testSong("cached_1", albumId = "alb_1", durationSeconds = 200) else null },
            resolveArtist = { ArtistEntity(channelId = it, name = "Artist", thumbnails = null) },
            resolveAlbum = { id -> if (id == "alb_1") testAlbum(id, "1994") else null },
            fetchRecentLocalEvents = { events },
            enqueueMissingTrackIds = { enqueued += it },
        )

        val snap = engine.computeSnapshot(AnalyticsUiState.DayRange.LAST_7_DAYS, 0, today)
        assertEquals(2, snap.topTracks.size) // Uncached track is NOT dropped
        assertTrue(snap.topTracks.any { it.first.videoId == "uncached_1" && it.second.title == "Loading track…" })
        assertTrue("uncached_1" in enqueued)
        assertEquals(200L, snap.stats.listenedSeconds) // Legacy 0 listenedSecond fell back to song.durationSeconds=200
        assertEquals(1, snap.stats.datedPlays)
        assertEquals(1990, snap.stats.decades.single().decade)
    }

    @Test
    fun syncAppliedResetsLedgerForBackdatedAndDeletedEvents() = runTest {
        val today = LocalDate(2026, 12, 2)
        val store = mutableListOf(
            PlaybackEventEntity(eventId = 1, timestamp = today.atTime(12, 0, 0), videoId = "v_today", listenedSecond = 100),
            PlaybackEventEntity(eventId = 2, timestamp = today.minus(DatePeriod(days = 5)).atTime(12, 0, 0), videoId = "v_5d", listenedSecond = 100),
        )
        val ledger = AnalyticsEventLedger(
            fetchPageAfter = { offset, limit, cutoff ->
                val cutoffMs = AnalyticsWindowBuilder.localDateTimeToKeyMs(cutoff)
                store
                    .filter { AnalyticsWindowBuilder.localDateTimeToKeyMs(it.timestamp) > cutoffMs }
                    .sortedByDescending { AnalyticsWindowBuilder.localDateTimeToKeyMs(it.timestamp) }
                    .drop(offset)
                    .take(limit)
            },
        )

        val window = AnalyticsWindowBuilder.build(AnalyticsUiState.DayRange.LAST_30_DAYS, 0, today)
        val initial = ledger.getWindow(window.startInclusiveMs, window.endExclusiveMs)
        assertEquals(listOf("v_5d", "v_today"), initial.map { it.videoId })

        // Simulate Sync v5 applying a backdated event (10 days ago) and removing the 5-day-old row.
        store.removeAll { it.eventId == 2L }
        store += PlaybackEventEntity(
            eventId = 3,
            timestamp = today.minus(DatePeriod(days = 10)).atTime(9, 0, 0),
            videoId = "v_10d",
            listenedSecond = 140,
        )
        ledger.onInvalidated(AnalyticsInvalidationReason.SYNC_APPLIED)

        val afterSync = ledger.getWindow(window.startInclusiveMs, window.endExclusiveMs)
        assertEquals(listOf("v_10d", "v_today"), afterSync.map { it.videoId })
    }

    @Test
    fun threeTierArtistFallbackAndUnattributedCount() = runTest {
        val today = LocalDate(2026, 12, 2)
        val events = listOf(
            // Uncached in Room, but present in SongCatalogStore
            PlaybackEventEntity(eventId = 1, timestamp = today.atTime(10, 0, 0), videoId = "cat_1", listenedSecond = 90),
            // Uncached in Room & catalog, but album is cached with artist
            PlaybackEventEntity(eventId = 2, timestamp = today.atTime(11, 0, 0), videoId = "alb_only", albumBrowseId = "alb_art", listenedSecond = 90),
            // Completely unattributed
            PlaybackEventEntity(eventId = 3, timestamp = today.atTime(12, 0, 0), videoId = "unknown_1", listenedSecond = 90),
        )
        val enqueued = mutableListOf<String>()
        val ledger = AnalyticsEventLedger(
            fetchPageAfter = { offset, limit, _ ->
                if (offset == 0) events.take(limit) else emptyList()
            },
        )
        val engine = StreamifyAnalyticsEngine(
            ledger = ledger,
            resolveSong = { null },
            resolveArtist = { ArtistEntity(channelId = it, name = "Album Artist", thumbnails = null) },
            resolveAlbum = { id ->
                if (id == "alb_art") {
                    testAlbum(id, "2020").copy(artistId = listOf("ch_alb"), artistName = listOf("Album Artist"))
                } else {
                    null
                }
            },
            fetchRecentLocalEvents = { emptyList() },
            enqueueMissingTrackIds = { enqueued += it },
            resolveCatalogArtistName = { id -> if (id == "cat_1") "Catalog Artist" else null },
        )

        val snap = engine.computeSnapshot(AnalyticsWindowBuilder.buildCustom(today, today))
        assertEquals(1, snap.unattributedArtistPlays)
        assertEquals(2, snap.topArtists.size)
        assertTrue(snap.topArtists.any { it.second.name == "Catalog Artist" })
        assertTrue(snap.topArtists.any { it.second.name == "Album Artist" })
        assertTrue("unknown_1" in enqueued)
    }
}
