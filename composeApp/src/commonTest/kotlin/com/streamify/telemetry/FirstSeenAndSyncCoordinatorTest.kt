package com.streamify.telemetry

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Phase 8 (#626): first-seen monotonicity (a 2024 favorite replayed in 2026 is never a 2026
 * discovery) and the Plane B sync coordinator's backoff/retry contract — a failed batch must
 * leave the watermark intact so the next sync retries the full window.
 */
class FirstSeenAndSyncCoordinatorTest {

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

    private fun playEvent(
        eventId: String,
        utcMs: Long,
    ): WrappedPlaybackEvent = WrappedPlaybackEvent(
        eventId = eventId,
        utcMs = utcMs,
        tzOffsetMin = 0,
        deviceId = "d_sync",
        platform = DevicePlatform.DESKTOP,
        videoId = "v_sync",
        sessionId = "s_sync",
        sessionSeq = 0,
        outcome = PlayOutcome.COMPLETED,
        exitReason = ExitReason.ENDED,
        listenedMs = 60_000L,
        durationMs = 180_000L,
        qualifiedForCore = true,
    )

    // ── FirstSeenIndex ──

    @Test
    fun firstSeenKeepsTheMonotonicMinimumAcrossOut_ofOrderAndConcurrentObservations() = runTest {
        val writer = InMemorySegmentWriter()
        val index = FirstSeenIndex(writer)

        index.recordObservation("v1", listOf("ch1"), utcMs = 2_000L)
        index.recordObservation("v1", listOf("ch1"), utcMs = 1_000L)
        assertEquals(1_000L, index.firstSeenTrackUtc("v1"), "A later replay must never push first-seen forward")
        index.recordObservation("v1", listOf("ch1"), utcMs = 1_500L)
        assertEquals(1_000L, index.firstSeenTrackUtc("v1"), "Only a strictly earlier observation can lower it")

        // Concurrent observers racing on the same track/artist must converge on the minimum.
        val base = 10_000L
        (0 until 50).map { i ->
            async { index.recordObservation("v_race", listOf("ch_race"), utcMs = base + i.toLong() * 7L) }
        }.awaitAll()
        assertEquals(base, index.firstSeenTrackUtc("v_race"))
        assertEquals(base, index.firstSeenArtistUtc("ch_race"))
    }

    @Test
    fun firstSeenIgnoresBlankIdsAndNonPositiveTimestamps() = runTest {
        val writer = InMemorySegmentWriter()
        val index = FirstSeenIndex(writer)

        // A track-only observation records the track but no artist…
        index.recordObservation("v_track_only", emptyList(), utcMs = 100L)
        assertEquals(100L, index.firstSeenTrackUtc("v_track_only"))
        // …and an artist-only observation (blank videoId) records only the artist.
        index.recordObservation("", listOf("ch_artist_only"), utcMs = 100L)
        assertEquals(100L, index.firstSeenArtistUtc("ch_artist_only"))
        assertNull(index.firstSeenTrackUtc(""))

        // Non-positive timestamps are ignored entirely.
        index.recordObservation("v_zero_ts", listOf("ch_zero"), utcMs = 0L)
        index.recordObservation("v_negative_ts", listOf("ch_negative"), utcMs = -5L)
        assertNull(index.firstSeenTrackUtc("v_zero_ts"))
        assertNull(index.firstSeenArtistUtc("ch_zero"))
        assertNull(index.firstSeenTrackUtc("v_negative_ts"))
        assertNull(index.firstSeenArtistUtc("ch_negative"))
    }

    @Test
    fun seedOnceAppliesOnlyTheFirstSequenceWhileLaterObservationsCanStillLowerTheMinimum() = runTest {
        val writer = InMemorySegmentWriter()
        val index = FirstSeenIndex(writer)

        index.seedOnce(sequenceOf(Triple("v_seed", listOf("ch_seed"), 5_000L)))
        // A second Room seed (e.g. after a re-scan) must be a no-op even with earlier data…
        index.seedOnce(sequenceOf(Triple("v_seed", listOf("ch_seed"), 1_000L)))
        assertEquals(5_000L, index.firstSeenTrackUtc("v_seed"))
        assertEquals(5_000L, index.firstSeenArtistUtc("ch_seed"))

        // …but live telemetry that genuinely predates the seed still wins.
        index.recordObservation("v_seed", listOf("ch_seed"), 900L)
        assertEquals(900L, index.firstSeenTrackUtc("v_seed"))
    }

    @Test
    fun firstSeenStatePersistsAcrossStoreInstances() = runTest {
        val writer = InMemorySegmentWriter()
        FirstSeenIndex(writer).recordObservation("v_persist", listOf("ch_persist"), utcMs = 1_234L)

        val reopened = FirstSeenIndex(writer)
        assertEquals(1_234L, reopened.firstSeenTrackUtc("v_persist"))
        assertEquals(1_234L, reopened.firstSeenArtistUtc("ch_persist"))
    }

    // ── TelemetrySyncCoordinator ──

    private fun readWatermark(writer: InMemorySegmentWriter): TelemetrySyncWatermark? =
        writer.snapshots["telemetry-sync-watermark"]?.let {
            runCatching { TelemetryJson.compact.decodeFromString(TelemetrySyncWatermark.serializer(), it) }.getOrNull()
        }

    @Test
    fun failedPushKeepsTheWatermarkSoTheNextSyncRetriesTheWholeWindow() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)
        val rollupEngine = MonthlyRollupEngine(ledger, FrozenCatalogStore(writer), FirstSeenIndex(writer), writer)

        val aprBase = 1_775_001_600_000L // 2026-04-01
        repeat(5) { i -> assertTrue(ledger.record(playEvent("apr_$i", aprBase + i * 1_000L))) }

        var pushSucceeds = false
        val pushedBatches = mutableListOf<Int>()
        val coordinator = TelemetrySyncCoordinator(
            ledger = ledger,
            rollupEngine = rollupEngine,
            segmentWriter = writer,
            pushEventsBatch = { batch ->
                pushedBatches += batch.size
                pushSucceeds
            },
            upsertRollup = { true },
            pullRemoteRollups = { emptyList() },
        )

        // 1st sync: the push endpoint is down — zero events pushed, watermark must NOT advance.
        assertEquals(0, coordinator.syncPending(currentYearMonth = "2026-04", nowUtcMs = aprBase + 100_000L))
        assertEquals(listOf(5), pushedBatches)
        val watermark = readWatermark(writer)
        assertNotNull(watermark)
        assertEquals(0L, watermark.lastPushedUtcMs, "A failed batch must leave the watermark untouched")

        // 2nd sync: endpoint recovered — the whole window is retried, not just new events.
        pushSucceeds = true
        assertEquals(5, coordinator.syncPending(currentYearMonth = "2026-04", nowUtcMs = aprBase + 200_000L))
        assertEquals(aprBase + 4_000L, readWatermark(writer)?.lastPushedUtcMs, "Watermark advances to the newest pushed event")

        // 3rd sync: nothing new — nothing pushed.
        pushedBatches.clear()
        assertEquals(0, coordinator.syncPending(currentYearMonth = "2026-04", nowUtcMs = aprBase + 300_000L))
        assertTrue(pushedBatches.isEmpty())
    }

    @Test
    fun remotePullFailuresAreToleratedAndOnlyClosedMonthRollupsAreCached() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)
        val rollupEngine = MonthlyRollupEngine(ledger, FrozenCatalogStore(writer), FirstSeenIndex(writer), writer)

        val aprBase = 1_775_001_600_000L // 2026-04-01
        assertTrue(ledger.record(playEvent("apr_only", aprBase)))

        var pullFails = true
        val remotePastRollup = MonthlyTelemetryRollup(
            yearMonth = "2025-12",
            sealedAtUtcMs = 1_767_225_600_000L,
            playCount = 42L,
            totalListenedMs = 420_000L,
        )
        val coordinator = TelemetrySyncCoordinator(
            ledger = ledger,
            rollupEngine = rollupEngine,
            segmentWriter = writer,
            pushEventsBatch = { true },
            upsertRollup = { true },
            pullRemoteRollups = {
                if (pullFails) error("network unreachable") else listOf(remotePastRollup, remotePastRollup.copy(yearMonth = "2026-04"))
            },
        )

        // A crashing remote pull must never lose the already-pushed local events.
        assertEquals(1, coordinator.syncPending(currentYearMonth = "2026-04", nowUtcMs = aprBase + 10_000L))
        assertEquals(aprBase, readWatermark(writer)?.lastPushedUtcMs)

        // With the remote back up: the closed 2025-12 rollup is cached locally and marked pushed,
        // while the rollup for the CURRENT month (2026-04) must not be written as a sealed shard.
        pullFails = false
        assertEquals(0, coordinator.syncPending(currentYearMonth = "2026-04", nowUtcMs = aprBase + 20_000L))

        val cachedPast = writer.snapshots["${MonthlyRollupEngine.ROLLUP_PREFIX}2025-12"]
        assertNotNull(cachedPast, "A remote closed-month rollup must be cached for instant recovery")
        val decodedPast = TelemetryJson.compact.decodeFromString(MonthlyTelemetryRollup.serializer(), cachedPast)
        assertEquals(42L, decodedPast.playCount)
        assertNull(writer.snapshots["${MonthlyRollupEngine.ROLLUP_PREFIX}2026-04"], "Current month must stay live, never sealed remotely")
        val watermark = readWatermark(writer)
        assertNotNull(watermark)
        assertTrue("2025-12" in watermark.pushedRollupMonths)
        assertFalse("2026-04" in watermark.pushedRollupMonths)
    }

    @Test
    fun januaryBoundaryPullsDecemberEventsAndPreviousYearMonthEdgesAreSafe() = runTest {
        // previousYearMonth: normal step, January rollover, and malformed inputs.
        assertEquals("2026-04", TelemetrySyncCoordinator.previousYearMonth("2026-05"))
        assertEquals("2025-12", TelemetrySyncCoordinator.previousYearMonth("2026-01"))
        assertNull(TelemetrySyncCoordinator.previousYearMonth("2026"))
        assertNull(TelemetrySyncCoordinator.previousYearMonth("not-a-month"))
        assertNull(TelemetrySyncCoordinator.previousYearMonth(""))

        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)
        val rollupEngine = MonthlyRollupEngine(ledger, FrozenCatalogStore(writer), FirstSeenIndex(writer), writer)

        val decBase = 1_764_547_200_000L // 2025-12-01
        val janBase = 1_767_225_600_000L // 2026-01-01
        assertTrue(ledger.record(playEvent("dec_event", decBase)))
        assertTrue(ledger.record(playEvent("jan_event", janBase)))

        val pushedIds = mutableListOf<String>()
        val coordinator = TelemetrySyncCoordinator(
            ledger = ledger,
            rollupEngine = rollupEngine,
            segmentWriter = writer,
            pushEventsBatch = { batch ->
                pushedIds += batch.mapNotNull { (it as? WrappedPlaybackEvent)?.eventId }
                true
            },
            upsertRollup = { true },
            pullRemoteRollups = { emptyList() },
        )

        // With the current month in January, December's stragglers must still be pushed.
        assertEquals(2, coordinator.syncPending(currentYearMonth = "2026-01", nowUtcMs = janBase + 50_000L))
        assertTrue("dec_event" in pushedIds)
        assertTrue("jan_event" in pushedIds)

        // December 2025 is now a closed month with a non-empty rollup, so Tier 2 marks it pushed.
        val watermark = readWatermark(writer)
        assertNotNull(watermark)
        assertTrue("2025-12" in watermark.pushedRollupMonths)
    }
}
