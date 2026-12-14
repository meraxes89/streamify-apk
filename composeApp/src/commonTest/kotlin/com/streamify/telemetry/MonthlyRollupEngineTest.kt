package com.streamify.telemetry

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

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

    // ── Phase 8 (#626): timezone & month-boundary rollups ──

    private fun play(
        eventId: String,
        utcMs: Long,
        tzOffsetMin: Int,
        qualifiedForCore: Boolean = true,
        outcome: PlayOutcome = PlayOutcome.COMPLETED,
        listenedMs: Long = 180_000L,
        sessionId: String = "s_tz",
        videoId: String = "v_tz",
    ): WrappedPlaybackEvent = WrappedPlaybackEvent(
        eventId = eventId,
        utcMs = utcMs,
        tzOffsetMin = tzOffsetMin.toShort(),
        deviceId = "d_tz",
        platform = DevicePlatform.ANDROID,
        videoId = videoId,
        sessionId = sessionId,
        sessionSeq = 0,
        outcome = outcome,
        exitReason = ExitReason.ENDED,
        listenedMs = listenedMs,
        durationMs = 180_000L,
        qualifiedForCore = qualifiedForCore,
    )

    @Test
    fun rollupAttributesPlaysToLocalDatesAcrossMonthAndYearBoundaries() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)
        val engine = MonthlyRollupEngine(ledger, FrozenCatalogStore(writer), FirstSeenIndex(writer), writer)

        // +60 min: UTC Mar 31 23:30 → local Apr 1 00:30 — March shard, April local day, hour 0.
        val mar31Late = 1_774_999_800_000L // 2026-03-31T23:30:00Z
        assertTrue(ledger.record(play("tz_apr_fool", mar31Late, tzOffsetMin = 60)))
        // -120 min: UTC Mar 1 00:30 → local Feb 28 22:30 — March shard, February local day, hour 22.
        val mar1Early = 1_772_325_000_000L // 2026-03-01T00:30:00Z
        assertTrue(ledger.record(play("tz_feb_rollback", mar1Early, tzOffsetMin = -120)))

        val march = engine.getOrComputeRollup(yearMonth = "2026-03", currentYearMonth = "2026-04", nowUtcMs = 1_772_600_000_000L)
        assertEquals(2L, march.playCount)
        assertEquals(setOf("2026-04-01", "2026-02-28"), march.activeDays, "activeDays must use the listener's local timezone")
        assertEquals(1, march.playsByHour[0])
        assertEquals(1, march.playsByHour[22])

        // -120 min: UTC Jan 1 00:30 → local Dec 31 22:30 of the PREVIOUS year — hour 22.
        val jan1Early = 1_767_227_400_000L // 2026-01-01T00:30:00Z
        assertTrue(ledger.record(play("tz_prev_year", jan1Early, tzOffsetMin = -120)))
        val january = engine.getOrComputeRollup(yearMonth = "2026-01", currentYearMonth = "2026-02", nowUtcMs = 1_767_500_000_000L)
        assertEquals(1L, january.playCount)
        assertEquals(setOf("2025-12-31"), january.activeDays, "A January shard can attribute to the previous year")
        assertEquals(1, january.playsByHour[22])
    }

    // ── Phase 8 (#626): zero-duration / skip filtering & idempotent re-aggregation ──

    @Test
    fun zeroDurationPlaysNeverReachTheShardAndSkipsStayOutOfPlayAggregation() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)
        val engine = MonthlyRollupEngine(ledger, FrozenCatalogStore(writer), FirstSeenIndex(writer), writer)

        val base = 1_772_323_200_000L // 2026-03-01
        assertTrue(ledger.record(play("p_qualified", base, tzOffsetMin = 0)))
        // The two-tier gate: zero-duration and sub-1.5s listens are never even logged.
        assertFalse(ledger.record(play("p_zero_ms", base + 1_000L, tzOffsetMin = 0, listenedMs = 0L)), "Zero-duration plays must be rejected by the ledger gate")
        assertFalse(ledger.record(play("p_scrub", base + 1_500L, tzOffsetMin = 0, listenedMs = 1_000L)), "Scrub passes must be rejected by the ledger gate")
        // Unqualified skips ARE logged to the shard, but must not count as plays: a 4s bounce
        // skip (< 15s) vs a 20s mid skip.
        assertTrue(ledger.record(play("skip_bounce", base + 2_000L, tzOffsetMin = 0, qualifiedForCore = false, outcome = PlayOutcome.BOUNCE_SKIP, listenedMs = 4_000L)))
        assertTrue(ledger.record(play("skip_mid", base + 3_000L, tzOffsetMin = 0, qualifiedForCore = false, outcome = PlayOutcome.MID_SKIP, listenedMs = 20_000L)))

        val rollup = engine.getOrComputeRollup("2026-03", currentYearMonth = "2026-04", nowUtcMs = 1_772_600_000_000L)
        assertEquals(1L, rollup.playCount, "Only qualified plays count")
        assertEquals(180_000L, rollup.totalListenedMs, "Skips add no listening time")
        assertEquals(2L, rollup.skipCount, "Both unqualified plays are skips")
        assertEquals(1L, rollup.bounceSkipCount, "Only the <15s skip is a bounce")
        assertEquals(1L, rollup.trackPlays["v_tz"], "Skips must not inflate track plays")
    }

    @Test
    fun sealedMonthsAreServedFromCacheAndRecomputeOnlyAfterInvalidation() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)
        val engine = MonthlyRollupEngine(ledger, FrozenCatalogStore(writer), FirstSeenIndex(writer), writer)

        val base = 1_772_323_200_000L // 2026-03-01
        assertTrue(ledger.record(play("seal_a", base, tzOffsetMin = 0)))

        val sealed = engine.getOrComputeRollup("2026-03", currentYearMonth = "2026-04", nowUtcMs = 1_000L)
        assertEquals(1L, sealed.playCount)
        assertEquals(1_000L, sealed.sealedAtUtcMs)
        assertNotNull(writer.snapshots["telemetry-rollup-2026-03"])

        // A backdated event arriving AFTER sealing must NOT change the cached rollup…
        assertTrue(ledger.record(play("seal_backdated", base + 5_000L, tzOffsetMin = 0)))
        val stillCached = engine.getOrComputeRollup("2026-03", currentYearMonth = "2026-04", nowUtcMs = 2_000L)
        assertEquals(sealed, stillCached, "A closed month is served from the sealed snapshot")

        // …until the month is explicitly invalidated, at which point it re-aggregates losslessly.
        engine.invalidateMonth("2026-03")
        val recomputed = engine.getOrComputeRollup("2026-03", currentYearMonth = "2026-04", nowUtcMs = 3_000L)
        assertEquals(2L, recomputed.playCount)
        assertEquals(3_000L, recomputed.sealedAtUtcMs)
    }

    @Test
    fun longestSessionAggregatesAcrossPlaysSharingASessionId() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)
        val engine = MonthlyRollupEngine(ledger, FrozenCatalogStore(writer), FirstSeenIndex(writer), writer)

        val base = 1_772_323_200_000L
        assertTrue(ledger.record(play("ls_1", base, tzOffsetMin = 0, listenedMs = 60_000L, sessionId = "long_session")))
        assertTrue(ledger.record(play("ls_2", base + 70_000L, tzOffsetMin = 0, listenedMs = 30_000L, sessionId = "long_session")))
        assertTrue(ledger.record(play("ls_3", base + 120_000L, tzOffsetMin = 0, listenedMs = 40_000L, sessionId = "short_session")))

        val rollup = engine.getOrComputeRollup("2026-03", currentYearMonth = "2026-04", nowUtcMs = 1_772_600_000_000L)
        assertEquals(90_000L, rollup.longestSessionMs, "Session duration sums every play of the same sessionId")
    }

    @Test
    fun computeLongestDayStreakCoversEmptySingleGapAndCrossYearRuns() {
        assertEquals(0, MonthlyRollupEngine.computeLongestDayStreak(emptySet()))
        assertEquals(0, MonthlyRollupEngine.computeLongestDayStreak(setOf("not-a-date")), "Unparsable days are ignored")
        assertEquals(1, MonthlyRollupEngine.computeLongestDayStreak(setOf("2026-03-05")))
        assertEquals(2, MonthlyRollupEngine.computeLongestDayStreak(setOf("2026-03-05", "2026-03-06", "2026-03-08")))
        assertEquals(5, MonthlyRollupEngine.computeLongestDayStreak(setOf("2026-03-05", "2026-03-06", "2026-03-07", "2026-03-08", "2026-03-09")))
        // A streak crossing the Dec 31 → Jan 1 calendar boundary is still consecutive.
        assertEquals(2, MonthlyRollupEngine.computeLongestDayStreak(setOf("2025-12-31", "2026-01-01")))
        assertEquals(1, MonthlyRollupEngine.computeLongestDayStreak(setOf("2025-12-31", "2026-01-02")))
    }
}
