package com.streamify.analytics

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * WAL durability suite (#619): entries survive a simulated crash (a fresh
 * store over the same segment reads everything back), one session's
 * upsert never wipes another's (the multi-entry keyed contract that made
 * the single-entry WAL insufficient), the bound evicts the oldest entry
 * when the segment grows past 32, and a legacy single-entry snapshot is
 * migrated on read instead of being dropped.
 */
class PendingPlaybackWalStoreTest {

    /** What the platform side actually persists: a map of segment → raw JSON. */
    private class InMemorySegmentWriter : BrainSegmentWriter {
        val snapshots = linkedMapOf<String, String>()

        override suspend fun appendLine(segment: String, line: String): Long = 0L

        override suspend fun writeSnapshot(segment: String, json: String) {
            snapshots[segment] = json
        }

        override suspend fun readSnapshot(segment: String): String? = snapshots[segment]

        override suspend fun readLines(segment: String): List<String> = emptyList()

        override suspend fun clearSegment(segment: String) {
            snapshots.remove(segment)
        }

        override suspend fun truncateLog(segment: String) {}
    }

    private fun entry(
        sessionKey: String,
        videoId: String = "vid-$sessionKey",
        listened: Long = 100L,
    ) = PendingPlaybackWalEntry(
        sessionKey = sessionKey,
        videoId = videoId,
        durationSecond = 200L,
        listenedSecond = listened,
    )

    @Test
    fun writtenEntriesSurviveAFreshStoreOverTheSameSegment(): Unit = runTest {
        // The crash-recovery contract: after a restart, a new store over
        // the same segment replays exactly what was pending.
        val writer = InMemorySegmentWriter()
        SegmentPendingPlaybackWalStore(writer).apply {
            upsert(entry("s-1"))
            upsert(entry("s-2", listened = 55L))
            upsert(entry("s-3"))
        }

        val recovered = SegmentPendingPlaybackWalStore(writer).readAll()
        assertEquals(3, recovered.size)
        assertEquals(setOf("s-1", "s-2", "s-3"), recovered.map { it.sessionKey }.toSet())
        assertEquals(55L, recovered.first { it.sessionKey == "s-2" }.listenedSecond)
        // remove() of a recovered entry must still work — the restarted
        // store owns the same data it wrote before the crash.
        SegmentPendingPlaybackWalStore(writer).apply {
            remove("s-2")
        }
        assertEquals(setOf("s-1", "s-3"), SegmentPendingPlaybackWalStore(writer).readAll().map { it.sessionKey }.toSet())
    }

    @Test
    fun upsertingOneSessionNeverWipesAnother(): Unit = runTest {
        val writer = InMemorySegmentWriter()
        val store = SegmentPendingPlaybackWalStore(writer)

        store.upsert(entry("s-1"))
        store.upsert(entry("s-2"))
        // A slow DB commit for s-1's playback writes again after s-2 landed.
        store.upsert(entry("s-1", listened = 150L))

        val all = store.readAll()
        assertEquals(2, all.size)
        assertEquals(150L, all.first { it.sessionKey == "s-1" }.listenedSecond)
        // s-2 survived the concurrent-commit write.
        assertTrue(all.any { it.sessionKey == "s-2" })
    }

    @Test
    fun removingTheLastEntryClearsTheSegmentEntirely(): Unit = runTest {
        val writer = InMemorySegmentWriter()
        val store = SegmentPendingPlaybackWalStore(writer)

        store.upsert(entry("s-1"))
        assertTrue(writer.snapshots.isNotEmpty())
        store.remove("s-1")
        // An empty WAL must not leave a stale `{}` snapshot behind — the
        // segment is cleared, so a read sees a true empty, not a leftover.
        assertNull(writer.snapshots["analytics-wal"])
        assertEquals(0, store.readAll().size)
    }

    @Test
    fun removeOfAnUnknownSessionIsANoOp(): Unit = runTest {
        val writer = InMemorySegmentWriter()
        val store = SegmentPendingPlaybackWalStore(writer)
        store.upsert(entry("s-1"))

        store.remove("never-existed")
        assertEquals(1, store.readAll().size)
    }

    @Test
    fun theBoundEvictsTheOldestEntryBeyondThirtyTwo(): Unit = runTest {
        val writer = InMemorySegmentWriter()
        val store = SegmentPendingPlaybackWalStore(writer)

        // 40 sessions in arrival order: s-0 … s-39. The first 8 must be
        // evicted (FIFO — the oldest key leaves first), keeping the last 32.
        (0 until 40).forEach { i -> store.upsert(entry("s-$i")) }

        val all = store.readAll()
        assertEquals(32, all.size)
        assertEquals(
            (8 until 40).map { "s-$it" }.toSet(),
            all.map { it.sessionKey }.toSet(),
        )
    }

    @Test
    fun upsertRefreshesAnExistingSessionWithoutGrowingTheSegment(): Unit = runTest {
        val writer = InMemorySegmentWriter()
        val store = SegmentPendingPlaybackWalStore(writer)

        (0 until 32).forEach { i -> store.upsert(entry("s-$i")) }
        // Re-upserting the oldest session must not evict anything — it is
        // the same key, and the map stays at 32 entries.
        store.upsert(entry("s-0", listened = 999L))
        val all = store.readAll()
        assertEquals(32, all.size)
        assertEquals(999L, all.first { it.sessionKey == "s-0" }.listenedSecond)
        assertTrue(all.map { it.sessionKey }.toSet().contains("s-31"))
    }

    @Test
    fun clearWipesEverything(): Unit = runTest {
        val writer = InMemorySegmentWriter()
        val store = SegmentPendingPlaybackWalStore(writer)
        store.upsert(entry("s-1"))
        store.upsert(entry("s-2"))

        store.clear()
        assertEquals(0, store.readAll().size)
        assertNull(writer.snapshots["analytics-wal"])
    }

    @Test
    fun legacySingleEntrySnapshotIsMigratedOnRead(): Unit = runTest {
        // Older builds wrote one entry (not a map). Reading such a segment
        // must surface that entry rather than discarding it as garbage.
        val writer = InMemorySegmentWriter()
        val legacy =
            """
                {"sessionKey":"s-legacy","videoId":"vid-x","durationSecond":200,
                 "listenedSecond":77}
            """.trimIndent()
        writer.snapshots["analytics-wal"] = legacy

        val store = SegmentPendingPlaybackWalStore(writer)
        val all = store.readAll()
        assertEquals(1, all.size)
        assertEquals("s-legacy", all.single().sessionKey)
        assertEquals(77L, all.single().listenedSecond)

        // And the migrated store keeps working: an upsert rewrites the
        // segment as a map, and the legacy entry survives it.
        store.upsert(entry("s-new"))
        val after = SegmentPendingPlaybackWalStore(writer).readAll()
        assertEquals(setOf("s-legacy", "s-new"), after.map { it.sessionKey }.toSet())
    }

    @Test
    fun corruptSnapshotReadsAsEmptyInsteadOfThrowing(): Unit = runTest {
        val writer = InMemorySegmentWriter()
        writer.snapshots["analytics-wal"] = "not json at all"

        val store = SegmentPendingPlaybackWalStore(writer)
        assertEquals(0, store.readAll().size)
        // And the store recovers: an upsert replaces the garbage.
        store.upsert(entry("s-1"))
        assertEquals(1, store.readAll().size)
    }

    @Test
    fun concurrentUpsertsOfDistinctSessionsAllLand(): Unit = runTest {
        val writer = InMemorySegmentWriter()
        val store = SegmentPendingPlaybackWalStore(writer)

        // The mutex exists so concurrent slow commits serialize; the data
        // contract is that all sessions survive regardless of interleaving.
        (0 until 20).map { i ->
            async {
                store.upsert(entry("s-$i"))
            }
        }.awaitAll()

        val all = store.readAll()
        assertEquals(20, all.size)
        assertEquals((0 until 20).map { "s-$it" }.toSet(), all.map { it.sessionKey }.toSet())
    }
}
