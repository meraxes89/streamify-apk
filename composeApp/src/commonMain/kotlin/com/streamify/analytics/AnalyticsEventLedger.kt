package com.streamify.analytics

import com.maxrave.domain.data.entities.analytics.PlaybackEventEntity
import com.maxrave.domain.repository.AnalyticsRepository
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Read-through, watermark-indexed in-memory ledger over `AnalyticsRepository` that provides:
 * - Lazy low-watermark backfill (`DatabaseDao.kt` remains 0-diff)
 * - PK deduplication neutralizing SQL `OFFSET` shift during live playback
 * - `O(1)` incremental delta sync on `AnalyticsInvalidationBus`
 * - `O(log N)` half-open `[startInclusiveMs, endExclusiveMs)` binary-search slicing
 */
@OptIn(ExperimentalTime::class)
class AnalyticsEventLedger(
    private val fetchPageAfter: suspend (offset: Int, limit: Int, cutoff: LocalDateTime) -> List<PlaybackEventEntity>,
    private val pageSize: Int = DEFAULT_PAGE_SIZE,
) {
    constructor(
        analyticsRepository: AnalyticsRepository,
        pageSize: Int = DEFAULT_PAGE_SIZE,
    ) : this(
        fetchPageAfter = { offset, limit, cutoff ->
            analyticsRepository
                .getPlaybackEventsByOffsetAndTimestamp(offset, limit, cutoff)
                .firstOrNull()
                .orEmpty()
        },
        pageSize = pageSize,
    )

    private val mutex = Mutex()
    private val byKey = HashMap<String, PlaybackEventEntity>()
    private var sortedEvents: List<PlaybackEventEntity> = emptyList()
    private var loadedFromMs: Long = Long.MAX_VALUE
    private var highWatermarkMs: Long = 0L

    suspend fun getWindow(
        startInclusiveMs: Long,
        endExclusiveMs: Long,
    ): List<PlaybackEventEntity> = mutex.withLock {
        if (startInclusiveMs < loadedFromMs) {
            backfillToLocked(startInclusiveMs)
        }
        sliceHalfOpen(sortedEvents, startInclusiveMs, endExclusiveMs)
    }

    suspend fun syncDelta() = mutex.withLock {
        if (loadedFromMs == Long.MAX_VALUE) return@withLock
        val deltaCutoffMs = (highWatermarkMs - DELTA_OVERLAP_MS).coerceAtLeast(0L)
        mergePagesLocked(cutoffMs = deltaCutoffMs)
    }

    suspend fun onInvalidated(reason: AnalyticsInvalidationReason) {
        when (reason) {
            AnalyticsInvalidationReason.PLAYBACK_RECORDED -> syncDelta()
            AnalyticsInvalidationReason.CATALOG_HYDRATED -> Unit
            AnalyticsInvalidationReason.SYNC_APPLIED,
            AnalyticsInvalidationReason.HISTORY_DELETED,
            AnalyticsInvalidationReason.FULL_RESET -> reset()
        }
    }

    suspend fun reset() = mutex.withLock {
        byKey.clear()
        sortedEvents = emptyList()
        loadedFromMs = Long.MAX_VALUE
        highWatermarkMs = 0L
    }

    private suspend fun backfillToLocked(targetStartMs: Long) {
        val queryCutoffMs = (targetStartMs - 1L).coerceAtLeast(0L)
        mergePagesLocked(cutoffMs = queryCutoffMs)
        if (targetStartMs < loadedFromMs) {
            loadedFromMs = targetStartMs
        }
    }

    private suspend fun mergePagesLocked(cutoffMs: Long) {
        val cutoffLdt = Instant.fromEpochMilliseconds(cutoffMs).toLocalDateTime(TimeZone.UTC)
        var offset = 0
        var changed = false
        while (true) {
            val page = fetchPageAfter(offset, pageSize, cutoffLdt)
            if (page.isEmpty()) break
            for (event in page) {
                val key = dedupeKey(event)
                val prev = byKey.put(key, event)
                if (prev != event) {
                    changed = true
                }
                val tsMs = AnalyticsWindowBuilder.localDateTimeToKeyMs(event.timestamp)
                if (tsMs > highWatermarkMs) {
                    highWatermarkMs = tsMs
                }
            }
            if (page.size < pageSize) break
            offset += page.size
        }
        if (changed) {
            sortedEvents = byKey.values.sortedBy { AnalyticsWindowBuilder.localDateTimeToKeyMs(it.timestamp) }
        }
    }

    private fun dedupeKey(event: PlaybackEventEntity): String =
        if (event.eventId > 0L) {
            "id:${event.eventId}"
        } else {
            "vt:${event.videoId}:${AnalyticsWindowBuilder.localDateTimeToKeyMs(event.timestamp)}"
        }

    private fun sliceHalfOpen(
        events: List<PlaybackEventEntity>,
        startInclusiveMs: Long,
        endExclusiveMs: Long,
    ): List<PlaybackEventEntity> {
        if (events.isEmpty() || endExclusiveMs <= startInclusiveMs) return emptyList()
        val startIdx = lowerBound(events, startInclusiveMs)
        val endIdx = lowerBound(events, endExclusiveMs)
        if (startIdx >= endIdx) return emptyList()
        return events.subList(startIdx, endIdx)
    }

    private fun lowerBound(
        events: List<PlaybackEventEntity>,
        targetMs: Long,
    ): Int {
        var lo = 0
        var hi = events.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            val midMs = AnalyticsWindowBuilder.localDateTimeToKeyMs(events[mid].timestamp)
            if (midMs < targetMs) {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        return lo
    }

    companion object {
        const val DEFAULT_PAGE_SIZE = 500
        private const val DELTA_OVERLAP_MS = 5_000L
    }
}
