package com.streamify.telemetry

import com.streamify.brain.adapter.BrainSegmentWriter

data class TelemetryRestoreSnapshot(
    val eventsByMonth: Map<String, List<TelemetryRecord>>,
    val frozenCatalog: Map<String, FrozenTrackSnapshot>,
    val firstSeenTracks: Map<String, Long>,
    val firstSeenArtists: Map<String, Long>,
)

/**
 * Deterministic `.backup` restore-merge helper so restoring an older `.backup` archive never
 * overwrites newer local Wrapped telemetry, catalog tiers, or earlier first-seen timestamps.
 */
object TelemetryBackupArchive {
    suspend fun captureBeforeRestore(
        writer: BrainSegmentWriter,
        yearMonths: List<String>,
    ): TelemetryRestoreSnapshot {
        val ledger = MonthlyTelemetryLedger(writer)
        val eventsByMonth = LinkedHashMap<String, List<TelemetryRecord>>()
        for (ym in yearMonths) {
            val records = ledger.readMonth(ym)
            if (records.isNotEmpty()) {
                eventsByMonth[ym] = records
            }
        }
        val frozen = FrozenCatalogStore(writer).snapshotAll()
        val firstSeenRaw = writer.readSnapshot(FirstSeenIndex.SEGMENT)
        val firstSeenState = firstSeenRaw?.let {
            runCatching { TelemetryJson.compact.decodeFromString(FirstSeenState.serializer(), it) }.getOrNull()
        }
        return TelemetryRestoreSnapshot(
            eventsByMonth = eventsByMonth,
            frozenCatalog = frozen,
            firstSeenTracks = firstSeenState?.tracks.orEmpty(),
            firstSeenArtists = firstSeenState?.artists.orEmpty(),
        )
    }

    suspend fun mergeAfterRestore(
        writer: BrainSegmentWriter,
        preRestore: TelemetryRestoreSnapshot,
    ) {
        val ledger = MonthlyTelemetryLedger(writer)
        for ((ym, oldLocalRecords) in preRestore.eventsByMonth) {
            val restoredRecords = ledger.readMonth(ym)
            val mergedById = LinkedHashMap<String, TelemetryRecord>()
            for (r in restoredRecords) mergedById[r.eventId] = r
            for (r in oldLocalRecords) {
                if (r.eventId !in mergedById) mergedById[r.eventId] = r
            }
            val sorted = mergedById.values.sortedBy { it.utcMs }
            ledger.clearMonth(ym)
            for (r in sorted) {
                ledger.record(r)
            }
            // Invalidate any sealed rollup for this month so it recomputes over the merged union.
            writer.clearSegment("${MonthlyRollupEngine.ROLLUP_PREFIX}$ym")
        }

        if (preRestore.frozenCatalog.isNotEmpty()) {
            val frozenStore = FrozenCatalogStore(writer)
            for ((_, snap) in preRestore.frozenCatalog) {
                frozenStore.upsertMonotonic(snap)
            }
            frozenStore.compact()
        }

        if (preRestore.firstSeenTracks.isNotEmpty() || preRestore.firstSeenArtists.isNotEmpty()) {
            val firstSeen = FirstSeenIndex(writer)
            for ((videoId, utcMs) in preRestore.firstSeenTracks) {
                firstSeen.recordObservation(videoId, emptyList(), utcMs)
            }
            for ((artistId, utcMs) in preRestore.firstSeenArtists) {
                firstSeen.recordObservation("", listOf(artistId), utcMs)
            }
        }
    }
}
