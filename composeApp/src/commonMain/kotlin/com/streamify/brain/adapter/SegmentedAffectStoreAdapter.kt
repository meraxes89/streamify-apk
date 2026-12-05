package com.streamify.brain.adapter

import com.streamify.brain.affect.PersistedAffectState
import com.streamify.brain.spi.AffectStorePort
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString

/**
 * On-device persistence for the affect layer: one compacted snapshot in the `affect` segment.
 * Never leaves the device; included in `.backup` archives because it is taste memory.
 */
class SegmentedAffectStoreAdapter(
    private val writer: BrainSegmentWriter,
) : AffectStorePort {
    private val mutex = Mutex()

    override suspend fun read(): PersistedAffectState? = mutex.withLock {
        val raw = writer.readSnapshot(BrainSegments.AFFECT) ?: return@withLock null
        runCatching { homeBrainJson.decodeFromString<PersistedAffectState>(raw) }.getOrNull()
    }

    override suspend fun write(state: PersistedAffectState) = mutex.withLock {
        writer.writeSnapshot(BrainSegments.AFFECT, homeBrainJson.encodeToString(state))
    }

    override suspend fun clear() = mutex.withLock {
        writer.clearSegment(BrainSegments.AFFECT)
    }
}
