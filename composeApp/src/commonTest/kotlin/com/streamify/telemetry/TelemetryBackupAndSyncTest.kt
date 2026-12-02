package com.streamify.telemetry

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TelemetryBackupAndSyncTest {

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
    fun backupRestoreMergePreservesNewerLocalEvents_maxMetaTier_andMinFirstSeen() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)
        val frozen = FrozenCatalogStore(writer)
        val firstSeen = FirstSeenIndex(writer)

        // Newer local state before restore: event "ev_new", metaTier 3 catalog, 2024 first-seen.
        ledger.record(
            WrappedPlaybackEvent(
                eventId = "ev_new",
                utcMs = 1_772_409_600_000L, // 2026-03-02
                tzOffsetMin = 0,
                deviceId = "d1",
                platform = DevicePlatform.ANDROID,
                videoId = "v1",
                sessionId = "s1",
                sessionSeq = 0,
                outcome = PlayOutcome.COMPLETED,
                exitReason = ExitReason.ENDED,
                listenedMs = 180_000L,
                durationMs = 180_000L,
                qualifiedForCore = true,
            ),
        )
        frozen.upsertMonotonic(
            FrozenTrackSnapshot(
                videoId = "v1",
                metaTier = 3,
                title = "Rich Local",
                releaseYear = 2020,
                genres = listOf("rock"),
                frozenAtUtcMs = 1_772_409_600_000L,
            ),
        )
        firstSeen.recordObservation("v1", listOf("ch_1"), 1_704_067_200_000L) // 2024

        val preRestore = TelemetryBackupArchive.captureBeforeRestore(writer, listOf("2026-03"))

        // Simulate older .backup overwriting home-brain/ with only "ev_old", metaTier 1, 2025 first-seen.
        writer.clearSegment("telemetry-events-2026-03")
        writer.clearSegment(FrozenCatalogStore.SEGMENT)
        writer.clearSegment(FirstSeenIndex.SEGMENT)
        ledger.record(
            WrappedPlaybackEvent(
                eventId = "ev_old",
                utcMs = 1_772_323_200_000L, // 2026-03-01
                tzOffsetMin = 0,
                deviceId = "d1",
                platform = DevicePlatform.ANDROID,
                videoId = "v1",
                sessionId = "s0",
                sessionSeq = 0,
                outcome = PlayOutcome.COMPLETED,
                exitReason = ExitReason.ENDED,
                listenedMs = 180_000L,
                durationMs = 180_000L,
                qualifiedForCore = true,
            ),
        )
        writer.writeSnapshot("${MonthlyRollupEngine.ROLLUP_PREFIX}2026-03", "{\"stale\":true}")
        FrozenCatalogStore(writer).upsertMonotonic(
            FrozenTrackSnapshot(
                videoId = "v1",
                metaTier = 1,
                title = "Old Stub",
                frozenAtUtcMs = 1_735_689_600_000L, // 2025
            ),
        )
        FirstSeenIndex(writer).recordObservation("v1", listOf("ch_1"), 1_735_689_600_000L) // 2025

        TelemetryBackupArchive.mergeAfterRestore(writer, preRestore)

        val mergedEvents = MonthlyTelemetryLedger(writer).readMonth("2026-03")
        assertEquals(listOf("ev_old", "ev_new"), mergedEvents.map { it.eventId })
        assertNull(writer.snapshots["${MonthlyRollupEngine.ROLLUP_PREFIX}2026-03"])

        val mergedCatalog = FrozenCatalogStore(writer).get("v1")
        assertNotNull(mergedCatalog)
        assertEquals(3, mergedCatalog.metaTier)
        assertEquals("Rich Local", mergedCatalog.title)
        assertEquals(2020, mergedCatalog.releaseYear)

        val mergedFirstSeen = FirstSeenIndex(writer)
        assertEquals(1_704_067_200_000L, mergedFirstSeen.firstSeenTrackUtc("v1"))
        assertEquals(1_704_067_200_000L, mergedFirstSeen.firstSeenArtistUtc("ch_1"))
    }

    @Test
    fun syncCoordinatorBatchesAt50_syncsClosedRollup_andCachesRemoteRollups() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)
        val frozen = FrozenCatalogStore(writer)
        val firstSeen = FirstSeenIndex(writer)
        val rollupEngine = MonthlyRollupEngine(ledger, frozen, firstSeen, writer)

        // Seed 65 events in 2026-03 (closed) and 10 in 2026-04 (current).
        val marBase = 1_772_323_200_000L // 2026-03-01
        repeat(65) { i ->
            ledger.record(
                WrappedPlaybackEvent(
                    eventId = "mar_$i",
                    utcMs = marBase + i * 1_000L,
                    tzOffsetMin = 0,
                    deviceId = "d1",
                    platform = DevicePlatform.ANDROID,
                    videoId = "v1",
                    sessionId = "s_mar",
                    sessionSeq = i,
                    outcome = PlayOutcome.COMPLETED,
                    exitReason = ExitReason.ENDED,
                    listenedMs = 60_000L,
                    durationMs = 180_000L,
                    qualifiedForCore = true,
                ),
            )
        }
        val aprBase = 1_775_001_600_000L // 2026-04-01
        repeat(10) { i ->
            ledger.record(
                WrappedPlaybackEvent(
                    eventId = "apr_$i",
                    utcMs = aprBase + i * 1_000L,
                    tzOffsetMin = 0,
                    deviceId = "d1",
                    platform = DevicePlatform.ANDROID,
                    videoId = "v1",
                    sessionId = "s_apr",
                    sessionSeq = i,
                    outcome = PlayOutcome.COMPLETED,
                    exitReason = ExitReason.ENDED,
                    listenedMs = 60_000L,
                    durationMs = 180_000L,
                    qualifiedForCore = true,
                ),
            )
        }

        val batchSizes = mutableListOf<Int>()
        val pushedRollups = mutableListOf<String>()
        val coordinator = TelemetrySyncCoordinator(
            ledger = ledger,
            rollupEngine = rollupEngine,
            segmentWriter = writer,
            pushEventsBatch = { batch ->
                batchSizes += batch.size
                true
            },
            upsertRollup = { rollup ->
                pushedRollups += rollup.yearMonth
                true
            },
            pullRemoteRollups = {
                listOf(
                    MonthlyTelemetryRollup(
                        yearMonth = "2025-12",
                        sealedAtUtcMs = 1_767_225_600_000L,
                        playCount = 42L,
                        totalListenedMs = 420_000L,
                    ),
                )
            },
        )

        val pushed = coordinator.syncPending(currentYearMonth = "2026-04", nowUtcMs = aprBase + 100_000L)
        assertEquals(75, pushed)
        assertTrue(batchSizes.all { it <= TelemetrySyncCoordinator.MAX_BATCH_SIZE })
        assertEquals(listOf(50, 15, 10), batchSizes)
        assertEquals(listOf("2026-03"), pushedRollups)
        assertNotNull(writer.snapshots["${MonthlyRollupEngine.ROLLUP_PREFIX}2025-12"])

        // Running syncPending again with no new events pushes 0 events and 0 rollups.
        batchSizes.clear()
        pushedRollups.clear()
        val secondPass = coordinator.syncPending(currentYearMonth = "2026-04", nowUtcMs = aprBase + 200_000L)
        assertEquals(0, secondPass)
        assertTrue(batchSizes.isEmpty())
        assertTrue(pushedRollups.isEmpty())
    }
}
