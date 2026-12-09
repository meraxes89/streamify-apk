package com.maxrave.simpmusic.data.bestpart

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlin.time.Clock

/**
 * Resolves where a track's best part starts, for the player's Best Part pill.
 *
 * Only this run's memory is kept (curve per video id): a successful answer —
 * curve or no curve — is reused until it ages out, while a failed fetch is
 * kept nowhere, so being offline never pins a song to "no best part" after the
 * network comes back. A stale curve beats nothing when the network won't
 * answer. The start itself is recomputed per call from curve + whatever
 * synced lyrics the player already loaded, exactly like the picker input.
 *
 * The [BestPartPick.source] FALLBACK result is reported as null: the pill
 * never guesses, only the Replay-style fixed point would, and that is not
 * offered here.
 */
class BestPartRepository(
    private val fetchNext: suspend (String) -> JsonObject?,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    constructor(source: WebNextHeatmapSource = WebNextHeatmapSource()) : this(
        fetchNext = { videoId -> source.fetchNext(videoId) },
    )

    private data class CachedHeat(
        val heat: ReplayHeat?,
        val fetchedAtMs: Long,
    )

    private val lock = Mutex()
    private val cache = mutableMapOf<String, CachedHeat>()

    /**
     * Where [videoId]'s best part starts in ms, or null when it is not a
     * YouTube video id or nothing reliable is known about it. [durationMs] is
     * the track length when the player knows it (0 when it doesn't — the
     * curve's own length stands in). [lines] are the player's synced lyrics,
     * already filtered to synced entries by the caller.
     */
    suspend fun startFor(
        videoId: String?,
        durationMs: Long,
        lines: List<TimedLyric>,
    ): Long? {
        val id = videoId?.takeIf { YOUTUBE_VIDEO_ID.matches(it) } ?: return null
        val heat = heatmapFor(id)
        val effectiveDuration = durationMs.takeIf { it > 0L } ?: heat?.durationMs ?: 0L
        val result = BestPartPicker.pick(heat, lines, effectiveDuration)
        return result.startMs.takeIf { result.source != BestPartSource.FALLBACK }
    }

    private suspend fun heatmapFor(videoId: String): ReplayHeat? {
        val now = nowMs()
        lock.withLock { cache[videoId] }?.let { kept ->
            val fresh =
                now - kept.fetchedAtMs <
                    if (kept.heat != null) POSITIVE_TTL_MS else NEGATIVE_TTL_MS
            if (fresh) return kept.heat
        }
        val answer =
            withTimeoutOrNull(FETCH_TIMEOUT_MS) {
                runCatching { fetchNext(videoId) }.getOrNull()
            } ?: return lock.withLock { cache[videoId] }?.heat
        val heat = BestPartPicker.parseHeatmap(answer)
        lock.withLock {
            cache[videoId] = CachedHeat(heat, nowMs())
            if (cache.size > MAX_KEPT) {
                cache.entries
                    .sortedBy { it.value.fetchedAtMs }
                    .take(cache.size - MAX_KEPT)
                    .forEach { cache.remove(it.key) }
            }
        }
        return heat
    }

    companion object {
        /** Process-wide instance used by the player shell. */
        val shared: BestPartRepository by lazy { BestPartRepository() }

        internal val YOUTUBE_VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

        private const val FETCH_TIMEOUT_MS = 8_000L
        private const val POSITIVE_TTL_MS = 30L * 24 * 3600 * 1000
        private const val NEGATIVE_TTL_MS = 7L * 24 * 3600 * 1000
        private const val MAX_KEPT = 500
    }
}