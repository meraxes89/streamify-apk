package com.streamify.brain.candidate

import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TrackKey
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlin.concurrent.Volatile
import kotlin.math.exp

@Serializable
enum class HarvestSource {
    RDAMVM_HOP1,
    RDAMVM_HOP2,
    CO_OCCURRENCE_PLAYLIST,
    RDEM_ARTIST,
}

@Serializable
data class ProvenanceEdge(
    val seedTrackId: String,
    val sourceType: HarvestSource,
    val hopDistance: Int,
    val rankPosition: Int,
    val seedClusterId: Int,
    val observedAtEpochMs: Long,
)

@Serializable
data class BufferedCandidate(
    val track: CandidateItem,
    val edges: List<ProvenanceEdge>,
    val firstSeenMs: Long,
    val lastImpressedMs: Long? = null,
    val impressionCount: Int = 0,
) {
    fun triangulationScore(nowEpochMs: Long): Double {
        val base = edges.sumOf { edge ->
            val hopDecay = when (edge.hopDistance) {
                1 -> 1.0
                2 -> 0.68
                else -> 0.46
            }
            val rankDecay = exp(-0.04 * edge.rankPosition.coerceAtLeast(0))
            val sourceMult = when (edge.sourceType) {
                HarvestSource.RDAMVM_HOP1 -> 1.0
                HarvestSource.CO_OCCURRENCE_PLAYLIST -> 0.85
                HarvestSource.RDAMVM_HOP2 -> 0.75
                HarvestSource.RDEM_ARTIST -> 0.60
            }
            hopDecay * rankDecay * sourceMult
        }
        val ageDays = ((nowEpochMs - firstSeenMs).coerceAtLeast(0L) / 86_400_000.0)
        val timeDecay = if (ageDays > 7.0) exp(-0.15 * (ageDays - 7.0)) else 1.0
        return base * timeDecay
    }
}

@Serializable
data class DiscoveryRingBufferSnapshot(
    val updatedAtEpochMs: Long = 0L,
    val entries: List<BufferedCandidate> = emptyList(),
)

/**
 * Pure-KMP bounded (max [maxCapacity] nodes) discovery graph storing unplayed candidates
 * with multi-seed provenance edges for zero-audio vibe propagation and K5 backfill.
 */
internal class DiscoveryRingBuffer(
    val maxCapacity: Int = DEFAULT_MAX_CAPACITY,
) {
    private val lock = Mutex()
    private val entriesByKey = LinkedHashMap<TrackKey, BufferedCandidate>()
    @Volatile
    private var snapshotMap: Map<TrackKey, BufferedCandidate> = emptyMap()
    @Volatile
    var updatedAtEpochMs: Long = 0L
        private set
    @Volatile
    private var restoredFromCache: Boolean = false

    private fun publishSnapshotLocked() {
        snapshotMap = entriesByKey.toMap()
    }

    fun size(): Int = snapshotMap.size

    fun entries(): List<BufferedCandidate> = snapshotMap.values.toList()

    fun get(trackKey: TrackKey): BufferedCandidate? = snapshotMap[trackKey]

    fun candidates(): List<CandidateItem> = snapshotMap.values.map { it.track }

    fun unplayedCount(
        localHistoryKeys: Set<TrackKey>,
        vetoedKeys: Set<TrackKey>,
    ): Int = snapshotMap.keys.count { it !in localHistoryKeys && it !in vetoedKeys }

    suspend fun restoreIfNeeded(snapshot: DiscoveryRingBufferSnapshot) {
        if (restoredFromCache || snapshot.entries.isEmpty()) return
        lock.withLock {
            if (restoredFromCache) return@withLock
            for (entry in snapshot.entries.take(maxCapacity)) {
                if (entry.track.trackKey !in entriesByKey) {
                    entriesByKey[entry.track.trackKey] = entry
                }
            }
            updatedAtEpochMs = maxOf(updatedAtEpochMs, snapshot.updatedAtEpochMs)
            restoredFromCache = true
            publishSnapshotLocked()
        }
    }

    suspend fun restore(snapshot: DiscoveryRingBufferSnapshot) {
        lock.withLock {
            entriesByKey.clear()
            for (entry in snapshot.entries.take(maxCapacity)) {
                entriesByKey[entry.track.trackKey] = entry
            }
            updatedAtEpochMs = snapshot.updatedAtEpochMs
            restoredFromCache = true
            publishSnapshotLocked()
        }
    }

    fun snapshot(nowEpochMs: Long): DiscoveryRingBufferSnapshot = DiscoveryRingBufferSnapshot(
        updatedAtEpochMs = maxOf(updatedAtEpochMs, nowEpochMs),
        entries = snapshotMap.values.toList(),
    )

    suspend fun upsertAll(
        items: List<CandidateItem>,
        sourceType: HarvestSource,
        seedTrackId: String,
        hopDistance: Int,
        seedClusterId: Int,
        nowEpochMs: Long,
        localHistoryKeys: Set<TrackKey> = emptySet(),
        vetoedKeys: Set<TrackKey> = emptySet(),
    ): Int = lock.withLock {
        var addedOrUpdated = 0
        items.forEachIndexed { idx, raw ->
            if (raw.trackKey in localHistoryKeys || raw.trackKey in vetoedKeys) return@forEachIndexed
            val normalized = raw.copy(
                sourcePool = SlotPool.DISCOVERY,
                originTag = if (raw.originTag == OriginTag.GENRE_MIX) OriginTag.GENRE_MIX else OriginTag.RELATED_ARTIST_TOP,
            )
            upsertLocked(
                track = normalized,
                edge = ProvenanceEdge(
                    seedTrackId = seedTrackId,
                    sourceType = sourceType,
                    hopDistance = hopDistance,
                    rankPosition = idx,
                    seedClusterId = seedClusterId,
                    observedAtEpochMs = nowEpochMs,
                ),
                nowEpochMs = nowEpochMs,
            )
            addedOrUpdated++
        }
        evictIfNeededLocked(localHistoryKeys = localHistoryKeys, vetoedKeys = vetoedKeys, nowEpochMs = nowEpochMs)
        publishSnapshotLocked()
        addedOrUpdated
    }

    suspend fun upsert(
        track: CandidateItem,
        edge: ProvenanceEdge,
        nowEpochMs: Long,
    ) {
        lock.withLock {
            upsertLocked(track, edge, nowEpochMs)
            publishSnapshotLocked()
        }
    }

    private fun upsertLocked(
        track: CandidateItem,
        edge: ProvenanceEdge,
        nowEpochMs: Long,
    ) {
        val existing = entriesByKey[track.trackKey]
        val mergedEdges = if (existing == null) {
            listOf(edge)
        } else {
            val byKey = LinkedHashMap<Pair<String, HarvestSource>, ProvenanceEdge>()
            for (e in existing.edges) {
                byKey[e.seedTrackId to e.sourceType] = e
            }
            val key = edge.seedTrackId to edge.sourceType
            val prev = byKey[key]
            if (prev == null || edge.observedAtEpochMs >= prev.observedAtEpochMs) {
                byKey[key] = edge
            }
            byKey.values
                .sortedWith(compareBy<ProvenanceEdge> { it.hopDistance }.thenBy { it.rankPosition }.thenByDescending { it.observedAtEpochMs })
                .take(MAX_EDGES_PER_TRACK)
        }
        val mergedTrack = if (existing != null) {
            existing.track.copy(
                originLabel = existing.track.originLabel ?: track.originLabel,
                thumbnailUrl = existing.track.thumbnailUrl ?: track.thumbnailUrl,
                genres = if (existing.track.genres.isNotEmpty()) existing.track.genres else track.genres,
                audioFeatures = existing.track.audioFeatures ?: track.audioFeatures,
            )
        } else {
            track
        }
        entriesByKey[track.trackKey] = BufferedCandidate(
            track = mergedTrack,
            edges = mergedEdges,
            firstSeenMs = existing?.firstSeenMs ?: nowEpochMs,
            lastImpressedMs = existing?.lastImpressedMs,
            impressionCount = existing?.impressionCount ?: 0,
        )
        updatedAtEpochMs = maxOf(updatedAtEpochMs, nowEpochMs)
    }

    suspend fun recordImpression(trackKey: TrackKey, nowEpochMs: Long) {
        lock.withLock {
            val existing = entriesByKey[trackKey] ?: return@withLock
            entriesByKey[trackKey] = existing.copy(
                lastImpressedMs = nowEpochMs,
                impressionCount = existing.impressionCount + 1,
            )
            publishSnapshotLocked()
        }
    }

    suspend fun evictIfNeeded(
        localHistoryKeys: Set<TrackKey>,
        vetoedKeys: Set<TrackKey>,
        nowEpochMs: Long,
    ) {
        lock.withLock {
            evictIfNeededLocked(localHistoryKeys, vetoedKeys, nowEpochMs)
            publishSnapshotLocked()
        }
    }

    private fun evictIfNeededLocked(
        localHistoryKeys: Set<TrackKey>,
        vetoedKeys: Set<TrackKey>,
        nowEpochMs: Long,
    ) {
        // 1. Remove any track that has entered local history or been vetoed
        val iterator = entriesByKey.entries.iterator()
        while (iterator.hasNext()) {
            val key = iterator.next().key
            if (key in localHistoryKeys || key in vetoedKeys) {
                iterator.remove()
            }
        }
        if (entriesByKey.size <= maxCapacity) return

        // 2. Remove high-impression / zero-tap tracks (impressionCount >= 4)
        val highImpr = entriesByKey.entries
            .filter { it.value.impressionCount >= HIGH_IMPRESSION_EVICT_THRESHOLD }
            .sortedByDescending { it.value.impressionCount }
        for (entry in highImpr) {
            if (entriesByKey.size <= maxCapacity) return
            entriesByKey.remove(entry.key)
        }
        if (entriesByKey.size <= maxCapacity) return

        // 3. Evict lowest multiSeedTriangulationScore * timeDecay(age > 7d)
        val excess = entriesByKey.size - maxCapacity
        val victims = entriesByKey.values
            .sortedBy { it.triangulationScore(nowEpochMs) }
            .take(excess)
        for (victim in victims) {
            entriesByKey.remove(victim.track.trackKey)
        }
    }

    companion object {
        const val DEFAULT_MAX_CAPACITY: Int = 500
        const val MAX_EDGES_PER_TRACK: Int = 6
        const val HIGH_IMPRESSION_EVICT_THRESHOLD: Int = 4
    }
}
