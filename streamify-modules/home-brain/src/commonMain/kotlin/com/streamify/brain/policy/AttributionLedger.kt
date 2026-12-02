package com.streamify.brain.policy

import com.streamify.brain.api.TrackKey
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Joins viewport-verified home shelf impressions with subsequent playback/skip/engagement signals
 * within a bounded attribution window ([ATTRIBUTION_WINDOW_MS] = 5 minutes).
 *
 * Unattributed plays (e.g., direct search, library, external deep link, or expired window)
 * resolve to `null` so they never contaminate bandit pool/strategy updates.
 */
internal class AttributionLedger(
    private val windowMs: Long = ATTRIBUTION_WINDOW_MS,
    private val maxEntries: Int = MAX_ENTRIES,
) {
    private data class RecordedImpression(
        val token: AttributionToken,
        val atEpochMs: Long,
    )

    private val mutex = Mutex()
    private val byShelfAndTrack = LinkedHashMap<Pair<String, TrackKey>, RecordedImpression>()
    private val latestByTrack = LinkedHashMap<TrackKey, RecordedImpression>()

    suspend fun recordImpression(
        trackKey: TrackKey,
        token: AttributionToken,
        atEpochMs: Long,
    ) = mutex.withLock {
        val entry = RecordedImpression(token = token, atEpochMs = atEpochMs)
        val compositeKey = token.shelfId to trackKey
        byShelfAndTrack.remove(compositeKey)
        byShelfAndTrack[compositeKey] = entry
        latestByTrack.remove(trackKey)
        latestByTrack[trackKey] = entry
        pruneLocked(atEpochMs)
    }

    suspend fun resolve(
        trackKey: TrackKey,
        shelfId: String?,
        atEpochMs: Long,
    ): AttributionToken? = mutex.withLock {
        val candidate = if (shelfId != null) {
            byShelfAndTrack[shelfId to trackKey] ?: latestByTrack[trackKey]
        } else {
            latestByTrack[trackKey]
        } ?: return@withLock null
        if (atEpochMs - candidate.atEpochMs !in 0L..windowMs) {
            return@withLock null
        }
        candidate.token
    }

    suspend fun clear() = mutex.withLock {
        byShelfAndTrack.clear()
        latestByTrack.clear()
    }

    private fun pruneLocked(nowEpochMs: Long) {
        val cutoff = nowEpochMs - windowMs
        val shelfIter = byShelfAndTrack.entries.iterator()
        while (shelfIter.hasNext()) {
            val entry = shelfIter.next()
            if (entry.value.atEpochMs < cutoff || byShelfAndTrack.size > maxEntries) {
                shelfIter.remove()
            } else {
                break
            }
        }
        val trackIter = latestByTrack.entries.iterator()
        while (trackIter.hasNext()) {
            val entry = trackIter.next()
            if (entry.value.atEpochMs < cutoff || latestByTrack.size > maxEntries) {
                trackIter.remove()
            } else {
                break
            }
        }
    }

    companion object {
        const val ATTRIBUTION_WINDOW_MS: Long = 5 * 60_000L
        const val MAX_ENTRIES: Int = 512
    }
}
