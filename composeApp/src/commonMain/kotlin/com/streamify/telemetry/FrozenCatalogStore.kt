package com.streamify.telemetry

import com.maxrave.simpmusic.utils.normalizeArtworkUrl
import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * Write-once, monotonically-upgrading track metadata store (`telemetry-frozen-catalog`) so
 * cache evictions, history clears, or deleted YouTube videos never erase historical Wrapped
 * artist/album/year/genre attribution.
 */
class FrozenCatalogStore(
    private val segmentWriter: BrainSegmentWriter,
) {
    private val mutex = Mutex()
    private val mapSerializer = MapSerializer(String.serializer(), FrozenTrackSnapshot.serializer())
    private var loaded = false
    private val cache = LinkedHashMap<String, FrozenTrackSnapshot>()

    suspend fun get(videoId: String): FrozenTrackSnapshot? = mutex.withLock {
        ensureLoadedLocked()
        cache[videoId]
    }

    suspend fun snapshotAll(): Map<String, FrozenTrackSnapshot> = mutex.withLock {
        ensureLoadedLocked()
        cache.toMap()
    }

    suspend fun upsertMonotonic(incoming: FrozenTrackSnapshot): FrozenTrackSnapshot = mutex.withLock {
        ensureLoadedLocked()
        val normalized = incoming.copy(thumbUrl = normalizeArtworkUrl(incoming.thumbUrl) ?: incoming.thumbUrl)
        val existing = cache[normalized.videoId]
        val merged = if (existing == null) {
            normalized
        } else {
            mergeMonotonic(existing, normalized)
        }
        if (merged != existing) {
            cache[normalized.videoId] = merged
            val line = TelemetryJson.compact.encodeToString(FrozenTrackSnapshot.serializer(), merged)
            val lineCount = segmentWriter.appendLine(SEGMENT, line)
            if (lineCount >= COMPACT_THRESHOLD) {
                compactLocked()
            }
        }
        merged
    }

    suspend fun compact() = mutex.withLock {
        ensureLoadedLocked()
        compactLocked()
    }

    private suspend fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        val snapRaw = segmentWriter.readSnapshot(SEGMENT)
        if (!snapRaw.isNullOrBlank()) {
            runCatching {
                TelemetryJson.compact.decodeFromString(mapSerializer, snapRaw)
            }.onSuccess { map ->
                cache.putAll(map)
            }
        }
        val logLines = segmentWriter.readLines(SEGMENT)
        for (line in logLines) {
            if (line.isBlank()) continue
            val entry = runCatching {
                TelemetryJson.compact.decodeFromString(FrozenTrackSnapshot.serializer(), line)
            }.getOrNull() ?: continue
            val prev = cache[entry.videoId]
            cache[entry.videoId] = if (prev == null) entry else mergeMonotonic(prev, entry)
        }
    }

    private suspend fun compactLocked() {
        val raw = TelemetryJson.compact.encodeToString(mapSerializer, cache)
        segmentWriter.writeSnapshot(SEGMENT, raw)
        segmentWriter.truncateLog(SEGMENT)
    }

    private fun mergeMonotonic(
        existing: FrozenTrackSnapshot,
        incoming: FrozenTrackSnapshot,
    ): FrozenTrackSnapshot {
        val winner = if (incoming.metaTier >= existing.metaTier) incoming else existing
        val loser = if (winner === incoming) existing else incoming
        return winner.copy(
            metaTier = maxOf(existing.metaTier, incoming.metaTier),
            title = winner.title.takeIf { it.isNotBlank() && it != "Loading track…" } ?: loser.title,
            canonicalArtistIds = winner.canonicalArtistIds.ifEmpty { loser.canonicalArtistIds },
            artistNames = winner.artistNames.ifEmpty { loser.artistNames },
            albumId = winner.albumId ?: loser.albumId,
            albumTitle = winner.albumTitle ?: loser.albumTitle,
            thumbUrl = winner.thumbUrl ?: loser.thumbUrl,
            durationSec = if (winner.durationSec > 0) winner.durationSec else loser.durationSec,
            releaseYear = winner.releaseYear ?: loser.releaseYear,
            genres = winner.genres.ifEmpty { loser.genres },
            moods = winner.moods.ifEmpty { loser.moods },
            languageTag = winner.languageTag ?: loser.languageTag,
            contentType = if (winner.contentType != ContentType.UNKNOWN) winner.contentType else loser.contentType,
            bpm = winner.bpm ?: loser.bpm,
            loudnessDb = winner.loudnessDb ?: loser.loudnessDb,
            energy = winner.energy ?: loser.energy,
            valence = winner.valence ?: loser.valence,
            popularityLogTier = winner.popularityLogTier ?: loser.popularityLogTier,
            frozenAtUtcMs = minOf(existing.frozenAtUtcMs, incoming.frozenAtUtcMs),
        )
    }

    companion object {
        const val SEGMENT = "telemetry-frozen-catalog"
        private const val COMPACT_THRESHOLD = 200L
    }
}
