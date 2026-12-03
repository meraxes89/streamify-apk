package com.streamify.telemetry

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class MonthlyRollupEngineTest {

    private class InMemorySegmentWriter : BrainSegmentWriter {
        val logs = linkedMapOf<String, MutableList<String>>()
        val snapshots = linkedMapOf<String, String>()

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

    @Test
    fun sealsClosedMonths_excludesUtilityLoops_andComputesAnnualWrappedMetrics() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)
        val frozen = FrozenCatalogStore(writer)
        val firstSeen = FirstSeenIndex(writer)
        val engine = MonthlyRollupEngine(ledger, frozen, firstSeen, writer)

        // Freeze catalog metadata: one music track (2026 discovery) and one 6-hour rain utility loop.
        frozen.upsertMonotonic(
            FrozenTrackSnapshot(
                videoId = "v_music",
                metaTier = 3,
                title = "Neon Nights",
                canonicalArtistIds = listOf("ch_a"),
                artistNames = listOf("Synth Artist"),
                genres = listOf("synthwave"),
                languageTag = "en",
                contentType = ContentType.MUSIC,
                popularityLogTier = 6,
                frozenAtUtcMs = 1_772_323_200_000L, // 2026-03-01
            ),
        )
        frozen.upsertMonotonic(
            FrozenTrackSnapshot(
                videoId = "v_rain",
                metaTier = 3,
                title = "Rain Sounds 10 Hours",
                canonicalArtistIds = listOf("ch_rain"),
                artistNames = listOf("Rain"),
                contentType = ContentType.AMBIENT_UTILITY,
                frozenAtUtcMs = 1_772_323_200_000L,
            ),
        )
        firstSeen.recordObservation("v_music", listOf("ch_a"), 1_772_323_200_000L) // 2026-03-01

        // Closed month 2026-03: 3 consecutive days of music + 1 rain loop + 1 bounce skip + 1 jam play.
        val mar1 = 1_772_323_200_000L // 2026-03-01T00:00:00Z
        val dayMs = 86_400_000L
        ledger.record(
            WrappedPlaybackEvent(
                eventId = "e1",
                utcMs = mar1,
                tzOffsetMin = 0,
                deviceId = "d1",
                platform = DevicePlatform.ANDROID,
                videoId = "v_music",
                canonicalArtistIds = listOf("ch_a"),
                sessionId = "s1",
                sessionSeq = 0,
                outcome = PlayOutcome.COMPLETED,
                exitReason = ExitReason.ENDED,
                listenedMs = 180_000L,
                durationMs = 180_000L,
                qualifiedForCore = true,
                seekBackCount = 3,
                lyricsActiveMs = 60_000L,
                jamRoomId = "jam_1",
                jamPeerIds = listOf("friend_1"),
            ),
        )
        ledger.record(
            WrappedPlaybackEvent(
                eventId = "e2",
                utcMs = mar1 + dayMs,
                tzOffsetMin = 0,
                deviceId = "d1",
                platform = DevicePlatform.ANDROID,
                videoId = "v_music",
                canonicalArtistIds = listOf("ch_a"),
                sessionId = "s2",
                sessionSeq = 0,
                outcome = PlayOutcome.COMPLETED,
                exitReason = ExitReason.ENDED,
                listenedMs = 180_000L,
                durationMs = 180_000L,
                qualifiedForCore = true,
                consecutiveLoopIndex = 4,
            ),
        )
        ledger.record(
            WrappedPlaybackEvent(
                eventId = "e3",
                utcMs = mar1 + 2 * dayMs,
                tzOffsetMin = 0,
                deviceId = "d1",
                platform = DevicePlatform.ANDROID,
                videoId = "v_rain",
                canonicalArtistIds = listOf("ch_rain"),
                sessionId = "s_rain",
                sessionSeq = 0,
                outcome = PlayOutcome.COMPLETED,
                exitReason = ExitReason.ENDED,
                listenedMs = 21_600_000L, // 6 hours — must be excluded!
                durationMs = 21_600_000L,
                qualifiedForCore = true,
            ),
        )
        ledger.record(
            WrappedPlaybackEvent(
                eventId = "e4",
                utcMs = mar1 + 2 * dayMs + 10_000L,
                tzOffsetMin = 0,
                deviceId = "d1",
                platform = DevicePlatform.ANDROID,
                videoId = "v_music",
                canonicalArtistIds = listOf("ch_a"),
                sessionId = "s3",
                sessionSeq = 0,
                outcome = PlayOutcome.BOUNCE_SKIP,
                exitReason = ExitReason.USER_NEXT,
                listenedMs = 4_000L,
                durationMs = 180_000L,
                qualifiedForCore = false,
            ),
        )

        // Compute annual summary while current month is 2026-04 -> 2026-03 gets sealed, 2026-04 stays unsealed.
        val annual = engine.computeAnnualSummary(
            year = 2026,
            currentYearMonth = "2026-04",
            nowUtcMs = mar1 + 35 * dayMs,
        )

        assertNotNull(writer.snapshots["telemetry-rollup-2026-03"])
        assertNull(writer.snapshots["telemetry-rollup-2026-04"])

        assertEquals(2L, annual.totalPlays)
        assertEquals(360_000L, annual.totalListenedMs) // 6h rain excluded!
        assertEquals(2, annual.longestDayStreak)
        assertEquals(60_000L, annual.singAlongMs)
        assertEquals(4, annual.maxLoopStreak)
        assertEquals("v_music", annual.mostRewoundVideoId)
        assertEquals("friend_1", annual.topJamPartnerId)
        assertEquals(180_000L, annual.topJamPartnerMs)
        assertEquals(1, annual.newArtistDiscoveries)
        assertEquals("synthwave", annual.topGenres.single().first)
        assertEquals("ch_a", annual.seasons[0].topArtistId) // Q1
        assertEquals(6.0f, annual.averagePopularityLogTier)

        // Verify invalidateMonth clears sealed snapshot so backdated sync recomputes cleanly.
        engine.invalidateMonth("2026-03")
        assertNull(writer.snapshots["telemetry-rollup-2026-03"])
    }
}
