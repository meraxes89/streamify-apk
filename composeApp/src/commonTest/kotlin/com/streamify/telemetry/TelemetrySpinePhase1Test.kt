package com.streamify.telemetry

import com.maxrave.domain.data.entities.AlbumEntity
import com.maxrave.domain.data.entities.SongEntity
import com.streamify.analytics.AnalyticsInvalidationBus
import com.streamify.analytics.PendingPlaybackWalEntry
import com.streamify.analytics.PendingPlaybackWalStore
import com.streamify.analytics.PlaybackAnalyticsRecorder
import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TelemetrySpinePhase1Test {

    private class InMemorySegmentWriter : BrainSegmentWriter {
        private val logs = linkedMapOf<String, MutableList<String>>()
        private val snapshots = linkedMapOf<String, String>()

        override suspend fun appendLine(segment: String, line: String): Long {
            val list = logs.getOrPut(segment) { mutableListOf() }
            list += line
            return list.size.toLong()
        }

        override suspend fun writeSnapshot(segment: String, json: String) {
            snapshots[segment] = json
        }

        override suspend fun readSnapshot(segment: String): String? = snapshots[segment]

        override suspend fun readLines(segment: String): List<String> = logs[segment]?.toList().orEmpty()

        override suspend fun clearSegment(segment: String) {
            logs.remove(segment)
            snapshots.remove(segment)
        }

        override suspend fun truncateLog(segment: String) {
            logs.remove(segment)
        }
    }

    private class NoopWalStore : PendingPlaybackWalStore {
        private val entries = linkedMapOf<String, PendingPlaybackWalEntry>()
        override suspend fun upsert(entry: PendingPlaybackWalEntry) {
            entries[entry.sessionKey] = entry
        }
        override suspend fun remove(sessionKey: String) {
            entries.remove(sessionKey)
        }
        override suspend fun readAll(): List<PendingPlaybackWalEntry> = entries.values.toList()
        override suspend fun clear() {
            entries.clear()
        }
    }

    private fun testSong(videoId: String) = SongEntity(
        videoId = videoId,
        albumId = "alb_1",
        albumName = "Album 1",
        artistId = listOf("ch_1"),
        artistName = listOf("Artist 1"),
        duration = "3:00",
        durationSeconds = 180,
        isAvailable = true,
        isExplicit = false,
        likeStatus = "",
        thumbnails = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
        title = "Title $videoId",
        videoType = "SONG",
        category = null,
        resultType = null,
    )

    private fun testAlbum(browseId: String) = AlbumEntity(
        browseId = browseId,
        audioPlaylistId = "",
        description = "",
        duration = null,
        durationSeconds = 0,
        thumbnails = null,
        title = "Album Title",
        trackCount = 1,
        type = "ALBUM",
        year = "2021",
    )

    @Test
    fun twoTierGateDropsScrubPasses_logsSkipsToShardOnly_andFreezesQualifiedPlays() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)
        val frozen = FrozenCatalogStore(writer)
        val firstSeen = FirstSeenIndex(writer)
        var monoMs = 1_000L
        val utcMs = 1_764_720_000_000L // 2025-12-03T00:00:00Z -> 2025-12
        val contextTracker = PlaybackContextTracker(monotonicNowMs = { monoMs })

        val spine = ListeningTelemetrySpine(
            ledger = ledger,
            frozenCatalog = frozen,
            firstSeen = firstSeen,
            contextTracker = contextTracker,
            lookupSong = { testSong(it) },
            lookupAlbum = { testAlbum(it) },
            deviceIdProvider = { "dev_test" },
            platformProvider = { DevicePlatform.ANDROID },
        )

        val coreInserts = mutableListOf<String>()
        val recorder = PlaybackAnalyticsRecorder(
            isTrackingEnabled = { true },
            lookupSong = { testSong(it) },
            insertEvent = { videoId, _, _, _, _ -> coreInserts += videoId },
            invalidationBus = AnalyticsInvalidationBus(),
            walStore = NoopWalStore(),
            scope = this,
            monotonicNowMs = { monoMs },
            walIntervalMs = 60_000L,
            telemetrySpine = spine,
            wallClockUtcMs = { utcMs },
        )

        // 1. Sub-1.5s scrub-pass -> dropped from BOTH core/ and monthly shard.
        contextTracker.markUserInitiatedPlay("scrub_vid", SourceSurface.SEARCH)
        recorder.onTrackChanged("scrub_vid", 180_000L)
        recorder.onIsPlayingChanged(true, 180_000L)
        monoMs += 900L

        // 2. 5s bounce skip -> NOT in core/, YES in monthly shard (BOUNCE_SKIP, isAutoplay=false).
        contextTracker.markUserInitiatedPlay("bounce_vid", SourceSurface.SEARCH)
        recorder.onTrackChanged("bounce_vid", 180_000L)
        monoMs += 5_000L

        // 3. 45s qualified play (autoplay from SEARCH queue) with seekBack + lyrics.
        recorder.onTrackChanged("qual_vid", 180_000L)
        contextTracker.recordSeek(forward = false)
        contextTracker.addLyricsActiveMs(12_000L)
        contextTracker.recordLyricsLineSeek()
        monoMs += 45_000L
        recorder.onTrackEnded("qual_vid", 180_000L)

        // 4. Immediate replay of qual_vid -> consecutiveLoopIndex == 2 in same session.
        monoMs += 1_000L
        recorder.onIsPlayingChanged(true, 180_000L)
        monoMs += 35_000L
        recorder.onTrackEnded("qual_vid", 180_000L)

        // 5. Joining a Jam room starts a new session with JAM surface and isAutoplay=false.
        monoMs += 1_000L
        contextTracker.updateJamState("room_42", listOf("peer_a"), JamRole.HOST)
        recorder.onTrackChanged("jam_vid", 180_000L)
        recorder.onIsPlayingChanged(true, 180_000L)
        monoMs += 35_000L
        recorder.onTrackEnded("jam_vid", 180_000L)
        advanceUntilIdle()

        assertEquals(listOf("qual_vid", "qual_vid", "jam_vid"), coreInserts)

        val records = ledger.readMonth(MonthlyTelemetryLedger.yearMonthForUtc(utcMs))
            .filterIsInstance<WrappedPlaybackEvent>()
        assertEquals(4, records.size)

        val bounce = records[0]
        assertEquals("bounce_vid", bounce.videoId)
        assertEquals(PlayOutcome.BOUNCE_SKIP, bounce.outcome)
        assertFalse(bounce.qualifiedForCore)
        assertEquals(SourceSurface.SEARCH, bounce.sourceSurface)
        assertFalse(bounce.isAutoplay)

        val firstQual = records[1]
        assertEquals("qual_vid", firstQual.videoId)
        assertTrue(firstQual.qualifiedForCore)
        assertEquals(SourceSurface.SEARCH, firstQual.sourceSurface)
        assertTrue(firstQual.isAutoplay)
        assertEquals(1, firstQual.seekBackCount)
        assertEquals(12_000L, firstQual.lyricsActiveMs)
        assertEquals(1, firstQual.lyricsLineSeekCount)
        assertEquals(1, firstQual.consecutiveLoopIndex)

        val replayQual = records[2]
        assertEquals(2, replayQual.consecutiveLoopIndex)
        assertEquals(firstQual.sessionId, replayQual.sessionId)
        assertEquals(firstQual.sessionSeq + 1, replayQual.sessionSeq)

        val jamPlay = records[3]
        assertEquals("jam_vid", jamPlay.videoId)
        assertEquals(SourceSurface.JAM, jamPlay.sourceSurface)
        assertFalse(jamPlay.isAutoplay)
        assertEquals("room_42", jamPlay.jamRoomId)
        assertEquals(JamRole.HOST, jamPlay.jamRole)
        assertNotEquals(firstQual.sessionId, jamPlay.sessionId)

        val frozenSnap = frozen.get("qual_vid")
        assertNotNull(frozenSnap)
        assertEquals(2021, frozenSnap.releaseYear)
        assertEquals("https://i.ytimg.com/vi/qual_vid/mqdefault.jpg", frozenSnap.thumbUrl)
        assertEquals(utcMs, firstSeen.firstSeenTrackUtc("qual_vid"))
        assertEquals(utcMs, firstSeen.firstSeenArtistUtc("ch_1"))
    }

    @Test
    fun frozenCatalogEnforcesMonotonicMetaTierUpgrades() = runTest {
        val writer = InMemorySegmentWriter()
        val store = FrozenCatalogStore(writer)

        store.upsertMonotonic(
            FrozenTrackSnapshot(
                videoId = "v1",
                metaTier = 3,
                title = "Rich Title",
                canonicalArtistIds = listOf("ch_1"),
                artistNames = listOf("Artist"),
                releaseYear = 2019,
                genres = listOf("indie rock"),
                moods = listOf("chill"),
                languageTag = "en",
                popularityLogTier = 7,
                frozenAtUtcMs = 1_000L,
            ),
        )

        // Lower-tier birth-time stub must NOT clobber metaTier 3 fields.
        val after = store.upsertMonotonic(
            FrozenTrackSnapshot(
                videoId = "v1",
                metaTier = 1,
                title = "Stub Title",
                frozenAtUtcMs = 2_000L,
            ),
        )

        assertEquals(3, after.metaTier)
        assertEquals("Rich Title", after.title)
        assertEquals(2019, after.releaseYear)
        assertEquals(listOf("indie rock"), after.genres)
        assertEquals(1_000L, after.frozenAtUtcMs)
    }

    @Test
    fun firstSeenSeedsOnceAndPreservesEarliestTimestamp() = runTest {
        val writer = InMemorySegmentWriter()
        val index = FirstSeenIndex(writer)

        index.seedOnce(sequenceOf(Triple("old_song", listOf("ch_old"), 1_704_067_200_000L))) // 2024-01-01
        index.recordObservation("old_song", listOf("ch_old"), 1_767_225_600_000L) // 2026-01-01

        assertEquals(1_704_067_200_000L, index.firstSeenTrackUtc("old_song"))
        assertEquals(1_704_067_200_000L, index.firstSeenArtistUtc("ch_old"))
    }

    @Test
    fun outOfBandInteractionWritesToMonthlyShard() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)
        val spine = ListeningTelemetrySpine(
            ledger = ledger,
            frozenCatalog = FrozenCatalogStore(writer),
            firstSeen = FirstSeenIndex(writer),
            contextTracker = PlaybackContextTracker(),
            lookupSong = { null },
            lookupAlbum = { null },
            deviceIdProvider = { "dev_1" },
            platformProvider = { DevicePlatform.DESKTOP },
        )

        spine.recordInteraction("shared_vid", InteractionKind.SHARED, SourceSurface.ALBUM)
        val nowYm = MonthlyTelemetryLedger.yearMonthForUtc(kotlin.time.Clock.System.now().toEpochMilliseconds())
        val interactions = ledger.readMonth(nowYm).filterIsInstance<WrappedInteractionEvent>()
        assertEquals(1, interactions.size)
        assertEquals("shared_vid", interactions[0].videoId)
        assertEquals(InteractionKind.SHARED, interactions[0].kind)
        assertEquals(SourceSurface.ALBUM, interactions[0].sourceSurface)
    }
}
