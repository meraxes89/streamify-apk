package com.streamify.telemetry

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Append-only monthly NDJSON telemetry ledger backed by [BrainSegmentWriter].
 *
 * Stores each month under `telemetry-events-YYYY-MM`, keeping all 4 KMP targets migration-free
 * and enforcing the two-tier gate (sub-1.5s scrub-passes and codec/load errors are never logged).
 */
@OptIn(ExperimentalTime::class)
class MonthlyTelemetryLedger(
    private val segmentWriter: BrainSegmentWriter,
) {
    private val mutex = Mutex()

    suspend fun record(record: TelemetryRecord): Boolean {
        if (record is WrappedPlaybackEvent) {
            if (record.outcome == PlayOutcome.SCRUB_PASS || record.outcome == PlayOutcome.ERROR_ABORT) {
                return false
            }
            if (record.listenedMs < PlayOutcomeClassifier.SCRUB_PASS_MAX_MS) {
                return false
            }
        }
        val segment = segmentForUtc(record.utcMs)
        val line = TelemetryJson.compact.encodeToString(TelemetryRecord.serializer(), record)
        mutex.withLock {
            segmentWriter.appendLine(segment, line)
        }
        return true
    }

    suspend fun readMonth(yearMonth: String): List<TelemetryRecord> = mutex.withLock {
        val segment = "$SEGMENT_PREFIX$yearMonth"
        segmentWriter.readLines(segment).mapNotNull { line ->
            if (line.isBlank()) {
                null
            } else {
                runCatching {
                    TelemetryJson.compact.decodeFromString(TelemetryRecord.serializer(), line)
                }.getOrNull()
            }
        }
    }

    suspend fun clearMonth(yearMonth: String) = mutex.withLock {
        segmentWriter.clearSegment("$SEGMENT_PREFIX$yearMonth")
    }

    companion object {
        const val SEGMENT_PREFIX = "telemetry-events-"

        fun yearMonthForUtc(utcMs: Long): String {
            val dt = Instant.fromEpochMilliseconds(utcMs).toLocalDateTime(TimeZone.UTC)
            val monthStr = dt.month.number.toString().padStart(2, '0')
            return "${dt.year}-$monthStr"
        }

        fun segmentForUtc(utcMs: Long): String = "$SEGMENT_PREFIX${yearMonthForUtc(utcMs)}"
    }
}
