package com.streamify.wrapped

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Phase 8 (#626): versioned, corruption-safe persistence for Wrapped cloud-year watermarks
 * and album release years. A corrupt snapshot, an app upgrade with a different schema
 * version, or a segment holding the wrong year must all be quarantined and rebuilt — never
 * read back as empty-but-valid data or crash the Wrapped compile.
 */
class WrappedCacheStoreTest {

    private class InMemorySegmentWriter : BrainSegmentWriter {
        val logs = linkedMapOf<String, MutableList<String>>()
        val snapshots = linkedMapOf<String, String>()
        val quarantined = linkedMapOf<String, String>()

        override suspend fun appendLine(segment: String, line: String): Long {
            val list = logs.getOrPut(segment) { mutableListOf() }
            list += line
            return list.size.toLong()
        }

        override suspend fun writeSnapshot(segment: String, json: String) {
            snapshots[segment] = json
        }

        override suspend fun readSnapshot(segment: String): String? = snapshots[segment]

        override suspend fun readLines(segment: String): List<String> = logs[segment]?.toList().orEmpty()

        override suspend fun clearSegment(segment: String) {
            logs.remove(segment)
            snapshots.remove(segment)
        }

        override suspend fun truncateLog(segment: String) {
            logs.remove(segment)
        }

        override suspend fun quarantineCorruptSnapshot(segment: String, raw: String) {
            quarantined[segment] = raw
        }
    }

    // The same decoder settings the production store uses, so hand-written snapshots are exact.
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
    }

    private fun cloudPlay(eventId: String, utcMs: Long): CachedCloudPlay =
        CachedCloudPlay(eventId = eventId, videoId = "v_$eventId", utcMs = utcMs, listenedMs = 60_000L)

    @Test
    fun cloudYearRoundTripsThroughTheSnapshotSegment() = runTest {
        val writer = InMemorySegmentWriter()
        val store = WrappedCacheStore(writer)

        val cache = WrappedCloudYearCache(
            year = 2026,
            cursorPlayedAt = "2026-11-26T01:30:00Z",
            cursorEventId = "cursor-1",
            events = listOf(cloudPlay("ev1", 1_772_323_200_000L), cloudPlay("ev2", 1_772_409_600_000L)),
        )
        store.writeCloudYear(cache)

        val read = store.readCloudYear(2026)
        assertEquals(cache, read, "A written cloud-year watermark must round-trip exactly")
        assertEquals(2, read?.events?.size)
    }

    @Test
    fun corruptCloudYearSnapshotsAreQuarantinedAndCleared() = runTest {
        val writer = InMemorySegmentWriter()
        val store = WrappedCacheStore(writer)

        writer.writeSnapshot("wrapped-cloud-year-2026", "{not_valid_json")
        assertNull(store.readCloudYear(2026))
        assertTrue("wrapped-cloud-year-2026" in writer.quarantined, "Corrupt raw payloads are preserved for diagnosis")
        assertNull(writer.snapshots["wrapped-cloud-year-2026"], "The corrupted segment is cleared, not re-read")

        // A clean rewrite after the quarantine succeeds — recovery is a rebuild, not a dead end.
        val fresh = WrappedCloudYearCache(year = 2026, events = listOf(cloudPlay("ev1", 1L)))
        store.writeCloudYear(fresh)
        assertEquals(fresh, store.readCloudYear(2026))
    }

    @Test
    fun schemaVersionMismatchesFromAppUpgradesAreRejectedNotDecoded() = runTest {
        val writer = InMemorySegmentWriter()
        val store = WrappedCacheStore(writer)

        val futureCloud = WrappedCloudYearCache(year = 2026, schemaVersion = 99, events = listOf(cloudPlay("ev1", 1L)))
        writer.writeSnapshot("wrapped-cloud-year-2026", json.encodeToString(WrappedCloudYearCache.serializer(), futureCloud))
        assertNull(store.readCloudYear(2026), "A v99 cloud cache on a v1 build must be discarded")
        assertTrue("wrapped-cloud-year-2026" in writer.quarantined)

        val futureAlbums = WrappedAlbumYearCache(schemaVersion = 99, albumYears = mapOf("alb" to 1999))
        writer.writeSnapshot("wrapped-album-years", json.encodeToString(WrappedAlbumYearCache.serializer(), futureAlbums))
        assertTrue(store.readAlbumYears().isEmpty(), "A v99 album-year cache on a v1 build must be discarded")
        assertTrue("wrapped-album-years" in writer.quarantined)
    }

    @Test
    fun cloudYearSnapshotsCarryingTheWrongYearAreRejected() = runTest {
        val writer = InMemorySegmentWriter()
        val store = WrappedCacheStore(writer)

        // A 2025 segment that actually holds 2026 data (e.g. a buggy restore) must not be read.
        val mismatched = WrappedCloudYearCache(year = 2026, events = listOf(cloudPlay("ev1", 1L)))
        writer.writeSnapshot("wrapped-cloud-year-2025", json.encodeToString(WrappedCloudYearCache.serializer(), mismatched))
        assertNull(store.readCloudYear(2025))
        assertTrue("wrapped-cloud-year-2025" in writer.quarantined)
        assertNull(writer.snapshots["wrapped-cloud-year-2025"])
    }

    @Test
    fun albumYearsMergeAccumulatesAndSurvivesFreshStoreInstances() = runTest {
        val writer = InMemorySegmentWriter()
        val store = WrappedCacheStore(writer)

        store.mergeAlbumYears(mapOf("alb_a" to 1999))
        store.mergeAlbumYears(mapOf("alb_b" to 2005))
        store.mergeAlbumYears(mapOf("alb_a" to 1999)) // duplicate merge is a no-op

        val merged = WrappedCacheStore(writer).readAlbumYears()
        assertEquals(mapOf("alb_a" to 1999, "alb_b" to 2005), merged, "Merges accumulate across store instances")

        // Empty merges never touch the snapshot.
        val snapshotBefore = writer.snapshots["wrapped-album-years"]
        store.mergeAlbumYears(emptyMap())
        assertEquals(snapshotBefore, writer.snapshots["wrapped-album-years"])

        // A corrupt album-year snapshot reads as empty and is quarantined.
        writer.writeSnapshot("wrapped-album-years", "]]not json[[")
        assertTrue(store.readAlbumYears().isEmpty())
        assertNotNull(writer.quarantined["wrapped-album-years"])
        assertEquals("]]not json[[", writer.quarantined["wrapped-album-years"])
    }
}
