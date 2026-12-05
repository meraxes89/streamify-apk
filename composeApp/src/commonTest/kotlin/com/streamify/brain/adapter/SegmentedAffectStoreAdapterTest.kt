package com.streamify.brain.adapter

import com.streamify.brain.affect.AffectEntity
import com.streamify.brain.affect.PersistedAffectState
import com.streamify.brain.api.TrackKey
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SegmentedAffectStoreAdapterTest {
    private class InMemoryWriter : BrainSegmentWriter {
        private val snapshots = mutableMapOf<String, String>()
        private val logs = mutableMapOf<String, MutableList<String>>()

        override suspend fun appendLine(segment: String, line: String): Long {
            val lines = logs.getOrPut(segment) { mutableListOf() }
            lines.add(line)
            return lines.size.toLong()
        }

        override suspend fun writeSnapshot(segment: String, json: String) {
            snapshots[segment] = json
        }

        override suspend fun readSnapshot(segment: String): String? = snapshots[segment]

        override suspend fun readLines(segment: String): List<String> = logs[segment].orEmpty()

        override suspend fun clearSegment(segment: String) {
            snapshots.remove(segment)
            logs.remove(segment)
        }

        override suspend fun truncateLog(segment: String) {
            logs[segment]?.clear()
        }
    }

    @Test
    fun roundTripsAndClearsThroughTheAffectSegment() = runTest {
        val writer = InMemoryWriter()
        val store = SegmentedAffectStoreAdapter(writer)

        assertNull(store.read())

        val state = PersistedAffectState(
            entities = listOf(AffectEntity(trackKey = TrackKey("track"), liking = 0.7, wanting = 0.2)),
            totalSignals = 3,
        )
        store.write(state)
        assertEquals(state, store.read())

        store.clear()
        assertNull(store.read())
    }
}
