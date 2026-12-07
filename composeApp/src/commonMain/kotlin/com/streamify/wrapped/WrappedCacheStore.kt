package com.streamify.wrapped

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class CachedCloudPlay(
    val eventId: String,
    val deviceId: String = "cloud",
    val videoId: String,
    val utcMs: Long,
    val tzOffsetMin: Short = 0,
    val listenedMs: Long,
    val durationMs: Long = 0L,
    val trackTitle: String? = null,
    val artistName: String? = null,
    val albumTitle: String? = null,
    val thumbUrl: String? = null,
)

@Serializable
data class WrappedCloudYearCache(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val year: Int,
    val cursorPlayedAt: String? = null,
    val cursorEventId: String? = null,
    val events: List<CachedCloudPlay> = emptyList(),
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

@Serializable
data class WrappedAlbumYearCache(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val albumYears: Map<String, Int> = emptyMap(),
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

/**
 * Versioned, corruption-safe local cache for Wrapped cloud watermarks and resolved album release years.
 *
 * Uses [BrainSegmentWriter] snapshots with `ignoreUnknownKeys = true` and schema version checks so
 * app upgrades or interrupted writes never corrupt SQLite or crash Wrapped; invalid snapshots are
 * quarantined and rebuilt cleanly.
 */
class WrappedCacheStore(
    private val segmentWriter: BrainSegmentWriter,
) {
    private val mutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
    }

    suspend fun readCloudYear(year: Int): WrappedCloudYearCache? = mutex.withLock {
        val segment = "$CLOUD_SEGMENT_PREFIX$year"
        val raw = segmentWriter.readSnapshot(segment) ?: return@withLock null
        val parsed = runCatching { json.decodeFromString(WrappedCloudYearCache.serializer(), raw) }.getOrNull()
        if (parsed == null || parsed.schemaVersion != WrappedCloudYearCache.CURRENT_SCHEMA_VERSION || parsed.year != year) {
            segmentWriter.quarantineCorruptSnapshot(segment, raw)
            segmentWriter.clearSegment(segment)
            return@withLock null
        }
        parsed
    }

    suspend fun writeCloudYear(cache: WrappedCloudYearCache) = mutex.withLock {
        val segment = "$CLOUD_SEGMENT_PREFIX${cache.year}"
        val encoded = json.encodeToString(WrappedCloudYearCache.serializer(), cache)
        segmentWriter.writeSnapshot(segment, encoded)
    }

    suspend fun readAlbumYears(): Map<String, Int> = mutex.withLock {
        val raw = segmentWriter.readSnapshot(ALBUM_YEARS_SEGMENT) ?: return@withLock emptyMap()
        val parsed = runCatching { json.decodeFromString(WrappedAlbumYearCache.serializer(), raw) }.getOrNull()
        if (parsed == null || parsed.schemaVersion != WrappedAlbumYearCache.CURRENT_SCHEMA_VERSION) {
            segmentWriter.quarantineCorruptSnapshot(ALBUM_YEARS_SEGMENT, raw)
            segmentWriter.clearSegment(ALBUM_YEARS_SEGMENT)
            return@withLock emptyMap()
        }
        parsed.albumYears
    }

    suspend fun mergeAlbumYears(newYears: Map<String, Int>) {
        if (newYears.isEmpty()) return
        mutex.withLock {
            val raw = segmentWriter.readSnapshot(ALBUM_YEARS_SEGMENT)
            val existing = raw?.let {
                runCatching { json.decodeFromString(WrappedAlbumYearCache.serializer(), it) }
                    .getOrNull()
                    ?.takeIf { cache -> cache.schemaVersion == WrappedAlbumYearCache.CURRENT_SCHEMA_VERSION }
                    ?.albumYears
            } ?: emptyMap()
            val merged = existing + newYears
            if (merged != existing) {
                val encoded = json.encodeToString(
                    WrappedAlbumYearCache.serializer(),
                    WrappedAlbumYearCache(albumYears = merged),
                )
                segmentWriter.writeSnapshot(ALBUM_YEARS_SEGMENT, encoded)
            }
        }
    }

    companion object {
        private const val CLOUD_SEGMENT_PREFIX = "wrapped-cloud-year-"
        private const val ALBUM_YEARS_SEGMENT = "wrapped-album-years"
    }
}
