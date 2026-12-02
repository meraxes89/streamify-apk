package com.streamify.telemetry

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

@Serializable
data class TelemetrySyncWatermark(
    val v: Int = 1,
    val lastPushedUtcMs: Long = 0L,
    val pushedRollupMonths: Set<String> = emptySet(),
)

/**
 * Two-Tier Sync v5 Plane B coordinator (works over **any** network — Wi-Fi or mobile data):
 * - Tier 1: Batches up to [MAX_BATCH_SIZE] (50) raw telemetry events to `sync_push_telemetry_v5`.
 * - Tier 2: Syncs sealed `YYYY-MM` rollups to `wrapped_snapshots` and pulls remote rollups for
 *   instant recovery on fresh reinstalls or WasmJS web sessions.
 */
class TelemetrySyncCoordinator(
    private val ledger: MonthlyTelemetryLedger,
    private val rollupEngine: MonthlyRollupEngine,
    private val segmentWriter: BrainSegmentWriter,
    private val pushEventsBatch: suspend (List<TelemetryRecord>) -> Boolean,
    private val upsertRollup: suspend (MonthlyTelemetryRollup) -> Boolean,
    private val pullRemoteRollups: suspend () -> List<MonthlyTelemetryRollup>,
) {
    private val mutex = Mutex()

    suspend fun syncPending(
        currentYearMonth: String,
        nowUtcMs: Long,
    ): Int = mutex.withLock {
        val watermark = readWatermarkLocked()
        var latestUtcMs = watermark.lastPushedUtcMs
        var pushedEvents = 0

        val candidateMonths = listOfNotNull(
            previousYearMonth(currentYearMonth),
            currentYearMonth,
        ).distinct()

        for (ym in candidateMonths) {
            val pending = ledger.readMonth(ym)
                .filter { it.utcMs > latestUtcMs }
                .sortedBy { it.utcMs }
            if (pending.isEmpty()) continue

            for (batch in pending.chunked(MAX_BATCH_SIZE)) {
                val ok = runCatching { pushEventsBatch(batch) }.getOrDefault(false)
                if (!ok) break
                pushedEvents += batch.size
                latestUtcMs = maxOf(latestUtcMs, batch.maxOf { it.utcMs })
                writeWatermarkLocked(watermark.copy(lastPushedUtcMs = latestUtcMs))
            }
        }

        // Tier 2: Ensure closed months are sealed and pushed, and cache any remote rollups locally.
        val pushedRollups = watermark.pushedRollupMonths.toMutableSet()
        val prevMonth = previousYearMonth(currentYearMonth)
        if (prevMonth != null && prevMonth !in pushedRollups) {
            val rollup = rollupEngine.getOrComputeRollup(prevMonth, currentYearMonth, nowUtcMs)
            if (rollup.playCount > 0L || rollup.skipCount > 0L) {
                val ok = runCatching { upsertRollup(rollup) }.getOrDefault(false)
                if (ok) {
                    pushedRollups += prevMonth
                }
            }
        }

        val remoteRollups = runCatching { pullRemoteRollups() }.getOrElse { emptyList() }
        for (remote in remoteRollups) {
            if (remote.yearMonth < currentYearMonth) {
                val existing = segmentWriter.readSnapshot("${MonthlyRollupEngine.ROLLUP_PREFIX}${remote.yearMonth}")
                if (existing.isNullOrBlank()) {
                    segmentWriter.writeSnapshot(
                        "${MonthlyRollupEngine.ROLLUP_PREFIX}${remote.yearMonth}",
                        TelemetryJson.compact.encodeToString(MonthlyTelemetryRollup.serializer(), remote),
                    )
                }
                pushedRollups += remote.yearMonth
            }
        }

        writeWatermarkLocked(
            TelemetrySyncWatermark(
                lastPushedUtcMs = latestUtcMs,
                pushedRollupMonths = pushedRollups,
            ),
        )
        pushedEvents
    }

    private suspend fun readWatermarkLocked(): TelemetrySyncWatermark {
        val raw = segmentWriter.readSnapshot(WATERMARK_SEGMENT) ?: return TelemetrySyncWatermark()
        return runCatching {
            TelemetryJson.compact.decodeFromString(TelemetrySyncWatermark.serializer(), raw)
        }.getOrElse { TelemetrySyncWatermark() }
    }

    private suspend fun writeWatermarkLocked(watermark: TelemetrySyncWatermark) {
        segmentWriter.writeSnapshot(
            WATERMARK_SEGMENT,
            TelemetryJson.compact.encodeToString(TelemetrySyncWatermark.serializer(), watermark),
        )
    }

    companion object {
        const val MAX_BATCH_SIZE = 50
        private const val WATERMARK_SEGMENT = "telemetry-sync-watermark"

        fun encodeTelemetryBatchRpcBody(events: List<TelemetryRecord>): String {
            val arr = buildJsonArray {
                for (record in events) {
                    when (record) {
                        is WrappedPlaybackEvent -> add(
                            buildJsonObject {
                                put("event_id", record.eventId)
                                put("record_type", "play")
                                put("utc_ms", record.utcMs)
                                put("tz_offset_min", record.tzOffsetMin.toInt())
                                put("video_id", record.videoId)
                                put("listened_ms", record.listenedMs)
                                put("outcome", record.outcome.name)
                                put("platform", record.platform.name)
                                put("qualified_for_core", record.qualifiedForCore)
                                put(
                                    "ext",
                                    buildJsonObject {
                                        put("session_id", record.sessionId)
                                        put("session_seq", record.sessionSeq)
                                        put("source_surface", record.sourceSurface.name)
                                        put("is_autoplay", record.isAutoplay)
                                        put("is_offline", record.isOffline)
                                        put("output_route", record.outputRoute.name)
                                        if (record.seekBackCount > 0) put("seek_back", record.seekBackCount)
                                        if (record.seekForwardCount > 0) put("seek_fwd", record.seekForwardCount)
                                        if (record.lyricsActiveMs > 0L) put("lyrics_ms", record.lyricsActiveMs)
                                        if (record.consecutiveLoopIndex > 1) put("loop_idx", record.consecutiveLoopIndex)
                                        if (record.jamRoomId != null) put("jam_room", record.jamRoomId)
                                    },
                                )
                            },
                        )
                        is WrappedInteractionEvent -> add(
                            buildJsonObject {
                                put("event_id", record.eventId)
                                put("record_type", "interact")
                                put("utc_ms", record.utcMs)
                                put("tz_offset_min", record.tzOffsetMin.toInt())
                                put("video_id", record.videoId)
                                put("listened_ms", 0L)
                                put("outcome", record.kind.name)
                                put("platform", record.platform.name)
                                put("qualified_for_core", false)
                                put(
                                    "ext",
                                    buildJsonObject {
                                        put("source_surface", record.sourceSurface.name)
                                        record.relatedPlayEventId?.let { put("related_play_id", it) }
                                    },
                                )
                            },
                        )
                    }
                }
            }
            return TelemetryJson.compact.encodeToString(
                buildJsonObject {
                    put("p_events", arr)
                },
            )
        }

        fun rollupToSummaryJson(rollup: MonthlyTelemetryRollup): JsonObject =
            TelemetryJson.compact.encodeToJsonElement(MonthlyTelemetryRollup.serializer(), rollup).jsonObject

        fun rollupFromSummaryJson(summary: JsonObject): MonthlyTelemetryRollup? =
            runCatching {
                TelemetryJson.compact.decodeFromJsonElement<MonthlyTelemetryRollup>(summary)
            }.getOrNull()

        fun previousYearMonth(ym: String): String? {
            val parts = ym.split("-")
            if (parts.size != 2) return null
            val year = parts[0].toIntOrNull() ?: return null
            val month = parts[1].toIntOrNull() ?: return null
            return if (month > 1) {
                "$year-${(month - 1).toString().padStart(2, '0')}"
            } else {
                "${year - 1}-12"
            }
        }
    }
}
