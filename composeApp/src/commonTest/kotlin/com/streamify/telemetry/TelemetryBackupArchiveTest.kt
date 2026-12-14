package com.streamify.telemetry

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Phase 8 (#626): `.backup` archive semantics for the telemetry spine — export/import
 * round-trips, idempotent re-merges, and corruption rejection. A restore must be a
 * lossless union that never overwrites newer local data, and malformed shards must be
 * rejected (dropped / quarantined) rather than crashing the merge.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TelemetryBackupArchiveTest {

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
        videoId: String = "v_backup",
    ): WrappedPlaybackEvent = WrappedPlaybackEvent(
        eventId = eventId,
        utcMs = utcMs,
        tzOffsetMin = 0,
        deviceId = "d_backup",
        platform = DevicePlatform.ANDROID,
        videoId = videoId,
        sessionId = "s_backup",
        sessionSeq = 0,
        outcome = PlayOutcome.COMPLETED,
        exitReason = ExitReason.ENDED,
        listenedMs = 180_000L,
        durationMs = 180_000L,
        qualifiedForCore = true,
    )

    @Test
    fun backupRoundTripMergesLosslesslyAndIsIdempotentAcrossReRestores() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)

        // Local (newer) state: two events, a frozen catalog entry, and 2024-era first-seen marks.
        ledger.record(playEvent("ev_local_new", utcMs = 1_772_409_600_000L)) // 2026-03-02
        ledger.record(playEvent("ev_local_old", utcMs = 1_772_323_200_000L)) // 2026-03-01
        FrozenCatalogStore(writer).upsertMonotonic(
            FrozenTrackSnapshot(
                videoId = "v_backup",
                metaTier = 3,
                title = "Keep Local Title",
                frozenAtUtcMs = 1_772_409_600_000L,
            ),
        )
        FirstSeenIndex(writer).recordObservation("v_backup", listOf("ch_backup"), 1_704_067_200_000L) // 2024

        val preRestore = TelemetryBackupArchive.captureBeforeRestore(writer, listOf("2026-03"))
        assertEquals(2, preRestore.eventsByMonth["2026-03"]?.size)
        assertEquals(1_704_067_200_000L, preRestore.firstSeenTracks["v_backup"])

        // Simulate the restore overwriting home-brain/ with a strictly OLDER archive.
        writer.clearSegment("telemetry-events-2026-03")
        writer.clearSegment(FrozenCatalogStore.SEGMENT)
        writer.clearSegment(FirstSeenIndex.SEGMENT)
        ledger.record(playEvent("ev_archive_only", utcMs = 1_772_323_200_000L))
        writer.writeSnapshot("${MonthlyRollupEngine.ROLLUP_PREFIX}2026-03", "{\"stale\":true}")

        TelemetryBackupArchive.mergeAfterRestore(writer, preRestore)
        val merged = MonthlyTelemetryLedger(writer).readMonth("2026-03")
        assertEquals(
            listOf("ev_archive_only", "ev_local_old", "ev_local_new"),
            merged.map { it.eventId },
            "Merge must union by eventId, sorted by utcMs",
        )
        assertNull(writer.snapshots["${MonthlyRollupEngine.ROLLUP_PREFIX}2026-03"], "Stale sealed rollups must be invalidated")

        // A second restore cycle with the same snapshot must not duplicate or reorder anything.
        TelemetryBackupArchive.mergeAfterRestore(writer, preRestore)
        val mergedTwice = MonthlyTelemetryLedger(writer).readMonth("2026-03")
        assertEquals(merged, mergedTwice, "Re-merging the same pre-restore snapshot is idempotent")

        // Newer local metadata and earlier first-seen marks survive the older archive.
        val mergedCatalog = FrozenCatalogStore(writer).get("v_backup")
        assertNotNull(mergedCatalog)
        assertEquals("Keep Local Title", mergedCatalog.title)
        assertEquals(1_704_067_200_000L, FirstSeenIndex(writer).firstSeenTrackUtc("v_backup"))
    }

    @Test
    fun corruptSegmentsAreRejectedInsteadOfCrashingCaptureOrMerge() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)

        // One valid line plus garbage lines (truncated write, half-encoded row) in the month log.
        ledger.record(playEvent("ev_valid", utcMs = 1_772_323_200_000L))
        writer.appendLine("telemetry-events-2026-03", "{not json at all")
        writer.appendLine("telemetry-events-2026-03", "")
        // A corrupt first-seen snapshot (interrupted write) and a corrupt rollup snapshot.
        writer.writeSnapshot(FirstSeenIndex.SEGMENT, "}}}corrupt{{{")
        writer.writeSnapshot("${MonthlyRollupEngine.ROLLUP_PREFIX}2026-03", "garbage")

        val preRestore = TelemetryBackupArchive.captureBeforeRestore(writer, listOf("2026-03"))
        assertEquals(
            listOf("ev_valid"),
            preRestore.eventsByMonth["2026-03"]?.map { it.eventId },
            "Corrupt NDJSON lines must be skipped, valid rows kept",
        )
        assertTrue(preRestore.firstSeenTracks.isEmpty(), "An undecodable first-seen snapshot reads as empty")

        // The merge itself must survive a fully broken local state and restore the captured data.
        writer.clearSegment("telemetry-events-2026-03")
        writer.appendLine("telemetry-events-2026-03", "{\"type\":\"play\",\"eventId\":\"ev_archive\"")
        TelemetryBackupArchive.mergeAfterRestore(writer, preRestore)

        val restored = MonthlyTelemetryLedger(writer).readMonth("2026-03")
        assertEquals(listOf("ev_valid"), restored.map { it.eventId })
        assertNull(writer.snapshots["${MonthlyRollupEngine.ROLLUP_PREFIX}2026-03"])
    }

    @Test
    fun captureOfAnEmptyBrainIsASafeNoOpSnapshot() = runTest {
        val writer = InMemorySegmentWriter()

        val preRestore = TelemetryBackupArchive.captureBeforeRestore(writer, listOf("2026-03", "bogus-month"))
        assertTrue(preRestore.eventsByMonth.isEmpty())
        assertTrue(preRestore.frozenCatalog.isEmpty())
        assertTrue(preRestore.firstSeenTracks.isEmpty())
        assertTrue(preRestore.firstSeenArtists.isEmpty())

        // Merging an empty snapshot over an empty brain must stay empty and not throw.
        TelemetryBackupArchive.mergeAfterRestore(writer, preRestore)
        assertTrue(MonthlyTelemetryLedger(writer).readMonth("2026-03").isEmpty())
    }
}
