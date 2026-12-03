package com.streamify.telemetry

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Monotonic `min(utcMs)` index for tracks and canonical artists (`telemetry-first-seen`),
 * ensuring a 2024 favorite first replayed in 2026 is never misclassified as a 2026 discovery.
 */
class FirstSeenIndex(
    private val segmentWriter: BrainSegmentWriter,
) {
    private val mutex = Mutex()
    private var loaded = false
    private val trackFirstSeen = HashMap<String, Long>()
    private val artistFirstSeen = HashMap<String, Long>()
    private var seededFromRoom = false

    suspend fun recordObservation(
        videoId: String,
        artistIds: List<String>,
        utcMs: Long,
    ) {
        if (utcMs <= 0L) return
        mutex.withLock {
            ensureLoadedLocked()
            var changed = false
            if (videoId.isNotBlank()) {
                val prev = trackFirstSeen[videoId]
                if (prev == null || utcMs < prev) {
                    trackFirstSeen[videoId] = utcMs
                    changed = true
                }
            }
            for (artistId in artistIds) {
                if (artistId.isBlank()) continue
                val prev = artistFirstSeen[artistId]
                if (prev == null || utcMs < prev) {
                    artistFirstSeen[artistId] = utcMs
                    changed = true
                }
            }
            if (changed) {
                persistLocked()
            }
        }
    }

    suspend fun seedOnce(entries: Sequence<Triple<String, List<String>, Long>>) {
        mutex.withLock {
            ensureLoadedLocked()
            if (seededFromRoom) return
            var changed = false
            for ((videoId, artistIds, utcMs) in entries) {
                if (utcMs <= 0L) continue
                if (videoId.isNotBlank()) {
                    val prev = trackFirstSeen[videoId]
                    if (prev == null || utcMs < prev) {
                        trackFirstSeen[videoId] = utcMs
                        changed = true
                    }
                }
                for (artistId in artistIds) {
                    if (artistId.isBlank()) continue
                    val prev = artistFirstSeen[artistId]
                    if (prev == null || utcMs < prev) {
                        artistFirstSeen[artistId] = utcMs
                        changed = true
                    }
                }
            }
            seededFromRoom = true
            if (changed || !seededFromRoom) {
                persistLocked()
            }
        }
    }

    suspend fun firstSeenTrackUtc(videoId: String): Long? = mutex.withLock {
        ensureLoadedLocked()
        trackFirstSeen[videoId]
    }

    suspend fun firstSeenArtistUtc(artistId: String): Long? = mutex.withLock {
        ensureLoadedLocked()
        artistFirstSeen[artistId]
    }

    private suspend fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        val raw = segmentWriter.readSnapshot(SEGMENT) ?: return
        val state = runCatching {
            TelemetryJson.compact.decodeFromString(FirstSeenState.serializer(), raw)
        }.getOrNull() ?: return
        trackFirstSeen.putAll(state.tracks)
        artistFirstSeen.putAll(state.artists)
        seededFromRoom = state.seededFromRoom
    }

    private suspend fun persistLocked() {
        val state = FirstSeenState(
            tracks = trackFirstSeen.toMap(),
            artists = artistFirstSeen.toMap(),
            seededFromRoom = seededFromRoom,
        )
        segmentWriter.writeSnapshot(SEGMENT, TelemetryJson.compact.encodeToString(FirstSeenState.serializer(), state))
    }

    companion object {
        const val SEGMENT = "telemetry-first-seen"
    }
}
