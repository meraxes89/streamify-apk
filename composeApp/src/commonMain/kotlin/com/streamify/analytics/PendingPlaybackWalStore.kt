package com.streamify.analytics

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

@Serializable
data class PendingPlaybackWalEntry(
    val sessionKey: String,
    val videoId: String,
    val durationSecond: Long,
    val listenedSecond: Long,
)

interface PendingPlaybackWalStore {
    suspend fun upsert(entry: PendingPlaybackWalEntry)

    suspend fun remove(sessionKey: String)

    suspend fun readAll(): List<PendingPlaybackWalEntry>

    suspend fun clear()
}

/**
 * Multi-entry keyed WAL backed by [BrainSegmentWriter] (`analytics-wal` segment), bounded to
 * [MAX_ENTRIES] entries under a coroutine [Mutex]. Each session is keyed by `sessionKey` so
 * concurrent or slow DB commits never wipe another track's pending WAL entry.
 */
class SegmentPendingPlaybackWalStore(
    private val segmentWriter: BrainSegmentWriter,
) : PendingPlaybackWalStore {
    private val json = Json { ignoreUnknownKeys = true }
    private val mapSerializer = MapSerializer(String.serializer(), PendingPlaybackWalEntry.serializer())
    private val mutex = Mutex()

    override suspend fun upsert(entry: PendingPlaybackWalEntry) {
        mutex.withLock {
            val current = readMapLocked().toMutableMap()
            current[entry.sessionKey] = entry
            while (current.size > MAX_ENTRIES) {
                val oldestKey = current.keys.firstOrNull() ?: break
                current.remove(oldestKey)
            }
            writeMapLocked(current)
        }
    }

    override suspend fun remove(sessionKey: String) {
        mutex.withLock {
            val current = readMapLocked().toMutableMap()
            if (current.remove(sessionKey) != null) {
                if (current.isEmpty()) {
                    segmentWriter.clearSegment(WAL_SEGMENT)
                } else {
                    writeMapLocked(current)
                }
            }
        }
    }

    override suspend fun readAll(): List<PendingPlaybackWalEntry> = mutex.withLock {
        readMapLocked().values.toList()
    }

    override suspend fun clear() {
        mutex.withLock {
            segmentWriter.clearSegment(WAL_SEGMENT)
        }
    }

    private suspend fun readMapLocked(): Map<String, PendingPlaybackWalEntry> {
        val raw = segmentWriter.readSnapshot(WAL_SEGMENT) ?: return emptyMap()
        runCatching { return json.decodeFromString(mapSerializer, raw) }
        // Backward compatibility: migrate a legacy single-entry WAL snapshot if present.
        val legacy = runCatching { json.decodeFromString(PendingPlaybackWalEntry.serializer(), raw) }.getOrNull()
        return if (legacy != null) mapOf(legacy.sessionKey to legacy) else emptyMap()
    }

    private suspend fun writeMapLocked(map: Map<String, PendingPlaybackWalEntry>) {
        if (map.isEmpty()) {
            segmentWriter.clearSegment(WAL_SEGMENT)
        } else {
            val raw = json.encodeToString(mapSerializer, map)
            segmentWriter.writeSnapshot(WAL_SEGMENT, raw)
        }
    }

    private companion object {
        const val WAL_SEGMENT = "analytics-wal"
        const val MAX_ENTRIES = 32
    }
}
