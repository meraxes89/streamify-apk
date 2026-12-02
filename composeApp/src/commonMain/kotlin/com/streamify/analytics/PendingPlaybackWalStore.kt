package com.streamify.analytics

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class PendingPlaybackWalEntry(
    val sessionKey: String,
    val videoId: String,
    val durationSecond: Long,
    val listenedSecond: Long,
)

interface PendingPlaybackWalStore {
    suspend fun read(): PendingPlaybackWalEntry?

    suspend fun write(entry: PendingPlaybackWalEntry)

    suspend fun clear()
}

/**
 * Reuses the existing multiplatform [BrainSegmentWriter] (`analytics-wal` segment) so crash-safe
 * WAL persistence works identically on Android, Desktop, iOS, and WasmJS with zero extra
 * platform file-I/O boilerplate.
 */
class SegmentPendingPlaybackWalStore(
    private val segmentWriter: BrainSegmentWriter,
) : PendingPlaybackWalStore {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun read(): PendingPlaybackWalEntry? {
        val raw = segmentWriter.readSnapshot(WAL_SEGMENT) ?: return null
        return runCatching { json.decodeFromString(PendingPlaybackWalEntry.serializer(), raw) }.getOrNull()
    }

    override suspend fun write(entry: PendingPlaybackWalEntry) {
        val raw = json.encodeToString(PendingPlaybackWalEntry.serializer(), entry)
        segmentWriter.writeSnapshot(WAL_SEGMENT, raw)
    }

    override suspend fun clear() {
        segmentWriter.clearSegment(WAL_SEGMENT)
    }

    private companion object {
        const val WAL_SEGMENT = "analytics-wal"
    }
}
