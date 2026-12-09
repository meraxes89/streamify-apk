package com.maxrave.simpmusic.data.bestpart

import com.streamify.brain.adapter.BrainSegmentWriter
import com.streamify.brain.adapter.createPlatformBrainSegmentWriter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.time.Clock

/**
 * Resolves where a track's best part starts, for the player's Best Part pill.
 *
 * Curves are kept per video id, in memory and — when a [writer] is given, as
 * the process-wide [shared] instance has — in a versioned on-disk snapshot
 * ([SEGMENT_HEATS], same whole-snapshot pattern as `WrappedCacheStore`). A
 * successful answer, curve or no curve, is reused until it ages out (30 days
 * with a curve, 7 without); a failed fetch is kept nowhere, so being offline
 * never pins a song to "no best part" after the network comes back. A stale
 * curve beats nothing when the network won't answer. The start itself is
 * recomputed per call from curve + whatever synced lyrics the player already
 * loaded.
 *
 * Only YouTube video ids have a curve to fetch. Any other track (SoundCloud,
 * local files) resolves from its synced lyrics' chorus alone, with no fetch.
 *
 * The pill's on/off setting ([showPill], default on) persists in
 * [SEGMENT_SETTINGS] on the same writer, so Settings can gate the pill
 * without a `core/` DataStore key. The [BestPartPick.source] FALLBACK result
 * is reported as null: the pill never guesses.
 */
class BestPartRepository(
    private val fetchNext: suspend (String) -> JsonObject?,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val writer: BrainSegmentWriter? = null,
) {
    constructor(
        source: WebNextHeatmapSource,
        writer: BrainSegmentWriter? = null,
    ) : this(
        fetchNext = { videoId -> source.fetchNext(videoId) },
        writer = writer,
    )

    private data class CachedHeat(
        val heat: ReplayHeat?,
        val fetchedAtMs: Long,
    )

    private val lock = Mutex()
    private val cache = mutableMapOf<String, CachedHeat>()
    private var loaded = false

    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    private val _showPill = MutableStateFlow(true)

    /** Whether the Best Part pill is offered at all; persisted, default on. */
    val showPill: StateFlow<Boolean> = _showPill.asStateFlow()

    /** Loads the persisted curves and setting once; safe to call repeatedly. */
    suspend fun ensureLoaded() =
        lock.withLock {
            if (loaded) return@withLock
            loaded = true
            loadHeatsLocked()
            loadSettingsLocked()
        }

    /** Persists the pill setting and applies it immediately. */
    suspend fun setShowPill(show: Boolean) {
        ensureLoaded()
        _showPill.value = show
        lock.withLock { persistSettingsLocked() }
    }

    /**
     * Where [videoId]'s best part starts in ms, or null when the pill is off,
     * the id is blank, or nothing reliable is known. [durationMs] is the track
     * length when the player knows it (0 when it doesn't — the curve's own
     * length stands in). [lines] are the player's synced lyrics, already
     * filtered to synced entries by the caller.
     */
    suspend fun startFor(
        videoId: String?,
        durationMs: Long,
        lines: List<TimedLyric>,
    ): Long? {
        ensureLoaded()
        if (!_showPill.value) return null
        val id = videoId?.takeIf { it.isNotBlank() } ?: return null
        val heat = if (YOUTUBE_VIDEO_ID.matches(id)) heatmapFor(id) else null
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
            persistHeatsLocked()
        }
        return heat
    }

    // ── Disk ────────────────────────────────────────────────────────────────

    private suspend fun loadHeatsLocked() {
        val raw =
            runCatching { writer?.readSnapshot(SEGMENT_HEATS) }.getOrNull()
                ?: return
        val parsed =
            runCatching { json.decodeFromString(PersistedHeats.serializer(), raw) }.getOrNull()
        if (parsed == null || parsed.version != PersistedHeats.CURRENT_VERSION) {
            runCatching { writer?.quarantineCorruptSnapshot(SEGMENT_HEATS, raw) }
            runCatching { writer?.clearSegment(SEGMENT_HEATS) }
            return
        }
        parsed.heats.forEach { (videoId, stored) ->
            cache[videoId] = CachedHeat(stored.heatmap(), stored.fetchedAtMs)
        }
    }

    private suspend fun loadSettingsLocked() {
        val raw =
            runCatching { writer?.readSnapshot(SEGMENT_SETTINGS) }.getOrNull()
                ?: return
        val parsed =
            runCatching { json.decodeFromString(PersistedSettings.serializer(), raw) }.getOrNull()
        if (parsed == null) {
            runCatching { writer?.quarantineCorruptSnapshot(SEGMENT_SETTINGS, raw) }
            runCatching { writer?.clearSegment(SEGMENT_SETTINGS) }
            return
        }
        _showPill.value = parsed.showPill
    }

    private suspend fun persistHeatsLocked() {
        val target = writer ?: return
        val snapshot =
            PersistedHeats(
                heats =
                    cache.mapValues { (_, kept) ->
                        PersistedHeat(
                            segmentMs = kept.heat?.segmentMs ?: 0L,
                            intensity = kept.heat?.intensity.orEmpty(),
                            fetchedAtMs = kept.fetchedAtMs,
                        )
                    },
            )
        runCatching {
            target.writeSnapshot(
                SEGMENT_HEATS,
                json.encodeToString(PersistedHeats.serializer(), snapshot),
            )
        }
    }

    private suspend fun persistSettingsLocked() {
        val target = writer ?: return
        runCatching {
            target.writeSnapshot(
                SEGMENT_SETTINGS,
                json.encodeToString(
                    PersistedSettings.serializer(),
                    PersistedSettings(showPill = _showPill.value),
                ),
            )
        }
    }

    companion object {
        /** Process-wide instance used by the player shell and Settings. */
        val shared: BestPartRepository by lazy {
            runCatching {
                BestPartRepository(WebNextHeatmapSource(), createPlatformBrainSegmentWriter())
            }.getOrElse { BestPartRepository(WebNextHeatmapSource()) }
        }

        internal val YOUTUBE_VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

        /** Snapshot segment holding the persisted heat curves. */
        internal const val SEGMENT_HEATS = "bestpart_heats"

        /** Snapshot segment holding the persisted pill setting. */
        internal const val SEGMENT_SETTINGS = "bestpart_settings"

        private const val FETCH_TIMEOUT_MS = 8_000L
        private const val POSITIVE_TTL_MS = 30L * 24 * 3600 * 1000
        private const val NEGATIVE_TTL_MS = 7L * 24 * 3600 * 1000
        private const val MAX_KEPT = 500
    }
}

@Serializable
private data class PersistedHeats(
    val version: Int = CURRENT_VERSION,
    val heats: Map<String, PersistedHeat> = emptyMap(),
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

/** A curve as fetched. An empty [intensity] means the video has none. */
@Serializable
private data class PersistedHeat(
    val segmentMs: Long,
    val intensity: List<Float>,
    val fetchedAtMs: Long,
) {
    fun heatmap(): ReplayHeat? =
        if (segmentMs > 0L && intensity.isNotEmpty()) {
            ReplayHeat(segmentMs, intensity)
        } else {
            null
        }
}

@Serializable
private data class PersistedSettings(
    val showPill: Boolean = true,
)