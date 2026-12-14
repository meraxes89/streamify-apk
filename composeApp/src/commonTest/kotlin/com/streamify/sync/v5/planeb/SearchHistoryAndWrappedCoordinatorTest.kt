package com.streamify.sync.v5.planeb

import com.streamify.supabase.v5.PlaneBEventClient
import com.streamify.supabase.v5.RpcResult
import com.streamify.sync.v5.FakeRpcExecutor
import com.streamify.sync.v5.FakeRpcResponse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Search-history coordinator edge cases (#622) beyond the PlaneBV5 basics:
 * queue coalescing (later upsert/delete replaces earlier ops for the same
 * query), CLEAR_ALL discarding every pending op, mid-drain push failure
 * preserving the undrained remainder in order, tombstone-vs-local timestamp
 * comparison, full-reset cache replacement, and the clear-epoch watermark
 * advancing from server data.
 */
class SearchHistoryCoordinatorTest {

    private fun client(
        handler: suspend (String, String) -> FakeRpcResponse,
    ): PlaneBEventClient = PlaneBEventClient(FakeRpcExecutor(handler))

    private val okFetchBody =
        """
        {
          "status": "OK",
          "server_time": "2026-12-02T00:00:00Z",
          "clear_epoch": 3,
          "full_reset_required": false,
          "active_items": [
            {"query_norm":"beatles","query":"The Beatles","result_type":"all","searched_at":"2026-12-01T10:00:00Z","updated_at":"2026-12-01T10:00:00Z"}
          ],
          "tombstones": [
            {"query_norm":"stale","deleted_at":"2026-12-01T00:00:00Z"}
          ]
        }
        """.trimIndent()

    @Test
    fun queueCoalescesSameQueryUpsertThenDelete(): Unit = runBlocking {
        val storage = InMemorySearchHistoryStorage()
        val coordinator = SearchHistoryCoordinator(storage, client { _, _ -> FakeRpcResponse(500, "{}") })

        coordinator.onSearchSubmitted("Never Gonna Give You Up", searchedAtIso = "2026-12-01T10:00:00Z")
        coordinator.onSearchSubmitted("never gonna give you up", searchedAtIso = "2026-12-01T11:00:00Z")
        coordinator.onDeleteQuery("NEVER  gonna  give  you  up", deletedAtIso = "2026-12-01T12:00:00Z")

        val ops = storage.getQueuedOps()
        assertEquals(1, ops.size, "upsert/upsert/delete for one normalized query coalesce to the last op")
        assertTrue(ops.single() is SearchQueueOp.Delete)
    }

    @Test
    fun clearAllDropsEveryPendingOpAndEmptiesTheCache(): Unit = runBlocking {
        val storage = InMemorySearchHistoryStorage()
        val coordinator = SearchHistoryCoordinator(storage, client { _, _ -> FakeRpcResponse(500, "{}") })

        coordinator.onSearchSubmitted("a", searchedAtIso = "t1")
        coordinator.onSearchSubmitted("b", searchedAtIso = "t2")
        coordinator.onDeleteQuery("c", deletedAtIso = "t3")
        coordinator.onClearAll(clearedAtIso = "t4")

        assertEquals(listOf(SearchQueueOp.ClearAll("t4")), storage.getQueuedOps())
        assertTrue(storage.getCachedItems().isEmpty())
    }

    @Test
    fun midDrainPushFailureKeepsTheUndrainedRemainderInOrder(): Unit = runBlocking {
        val storage = InMemorySearchHistoryStorage()
        val coordinator = SearchHistoryCoordinator(storage, client { rpcName, _ ->
            // Every push RPC fails.
            FakeRpcResponse(500, "{}")
        })
        coordinator.onSearchSubmitted("alpha", searchedAtIso = "t1")
        coordinator.onSearchSubmitted("beta", searchedAtIso = "t2")
        coordinator.onDeleteQuery("alpha", deletedAtIso = "t3")

        val ok = coordinator.sync()
        assertEquals(false, ok)
        val remaining = storage.getQueuedOps()
        // The alpha upsert was coalesced away by the later delete: [Upsert(beta), Delete(alpha)] survive.
        assertEquals(2, remaining.size, "both surviving ops stay queued after total drain failure")
        assertTrue(remaining[0] is SearchQueueOp.Upsert && (remaining[0] as SearchQueueOp.Upsert).queryNorm == "beta")
        assertTrue(remaining[1] is SearchQueueOp.Delete && (remaining[1] as SearchQueueOp.Delete).queryNorm == "alpha")
        // Watermark untouched on failure.
        assertEquals(0L, storage.getWatermark().clearEpoch)
    }

    @Test
    fun successfulDrainPullsItemsAppliesTombstonesAndAdvancesWatermark(): Unit = runBlocking {
        val storage = InMemorySearchHistoryStorage()
        // Pre-seed a local item that the server tombstone must remove…
        storage.upsertCacheItem(
            CachedSearchEntry(queryNorm = "stale", query = "stale", searchedAtIso = "2026-11-30T00:00:00Z"),
        )
        // …and one that post-dates the tombstone and must survive.
        storage.upsertCacheItem(
            CachedSearchEntry(queryNorm = "fresh-after", query = "fresh", searchedAtIso = "2026-12-01T23:00:00Z"),
        )
        var pushAttempt = 0
        val coordinator = SearchHistoryCoordinator(
            storage,
            client { rpcName, _ ->
                if (rpcName == "fetch_search_history") {
                    FakeRpcResponse(200, okFetchBody)
                } else if (pushAttempt == 0) {
                    pushAttempt++
                    FakeRpcResponse(500, "{}") // the first push RPC fails: alpha stays queued
                } else {
                    FakeRpcResponse(200, """{"status":"OK","applied_count":1}""")
                }
            },
        )
        coordinator.onSearchSubmitted("alpha", searchedAtIso = "2026-12-01T09:00:00Z")

        val first = coordinator.sync()
        assertEquals(false, first, "push failure must report failure")
        assertEquals(1, storage.getQueuedOps().size, "only the upsert stays queued")
        assertTrue(storage.getQueuedOps().single() is SearchQueueOp.Upsert)

        val second = coordinator.sync()
        assertEquals(true, second)
        assertTrue(storage.getQueuedOps().isEmpty(), "a successful drain empties the queue")

        val byNorm = storage.getCachedItems().associateBy { it.queryNorm }
        assertTrue("beatles" in byNorm, "server item is merged into the cache")
        assertTrue("alpha" in byNorm, "the pushed upsert also lives in the local cache")
        assertEquals(null, byNorm["stale"], "tombstoned older local item is removed")
        assertTrue("fresh-after" in byNorm, "local item newer than the tombstone survives")
        // The fetch op succeeded so the watermark advanced from the server response.
        val wm = storage.getWatermark()
        assertEquals(3L, wm.clearEpoch)
        assertEquals("2026-12-02T00:00:00Z", wm.lastSyncIso)
    }

    @Test
    fun fullResetReplacesTheEntireCacheWithServerTruth(): Unit = runBlocking {
        val storage = InMemorySearchHistoryStorage()
        storage.upsertCacheItem(CachedSearchEntry("old-local", "old", searchedAtIso = "t0"))
        val coordinator = SearchHistoryCoordinator(
            storage,
            client { _, _ -> FakeRpcResponse(200, okFetchBody.replace("\"full_reset_required\": false", "\"full_reset_required\": true")) },
        )

        val ok = coordinator.sync()
        assertEquals(true, ok)
        val norms = storage.getCachedItems().map { it.queryNorm }
        assertEquals(listOf("beatles"), norms, "full reset discards local-only items")
    }

    @Test
    fun normalizeSearchQueryTrimsCollapsesAndLowercases(): Unit = runBlocking {
        assertEquals("never gonna give you up", SearchHistoryCoordinator.normalizeSearchQuery("  NEVER   GONNA\tgive You   UP  "))
        assertEquals("", SearchHistoryCoordinator.normalizeSearchQuery("   "))
        // 256-char clamp keeps the normalized key bounded.
        assertEquals(256, SearchHistoryCoordinator.normalizeSearchQuery("a".repeat(300)).length)
    }
}

/**
 * Wrapped coordinator (#622): checksum dedup suppresses redundant uploads,
 * force overrides the dedup, a failed or non-applied upload keeps returning
 * false (retry stays possible), and fetchOrCompute prefers the cached server
 * snapshot before falling back to server-side compute.
 */
class WrappedSyncCoordinatorTest {

    private val okUpsertBody =
        """
        {"status":"OK","applied":true,"period_key":"2026","updated_at":"2026-12-02T00:00:00Z"}
        """.trimIndent()

    private fun snapshotJson(period: String = "2026") =
        """
        {
          "period_key": "$period",
          "schema_version": 1,
          "source_event_count": 100,
          "total_listening_sec": 3600,
          "summary_json": {},
          "checksum": "abc",
          "is_finalized": false,
          "computed_at": "2026-12-02T00:00:00Z",
          "updated_at": "2026-12-02T00:00:00Z"
        }
        """.trimIndent()

    @Test
    fun checksumDedupSuppressesRedundantUploads(): Unit = runBlocking {
        var upserts = 0
        val coordinator = WrappedSyncCoordinator(
            PlaneBEventClient(FakeRpcExecutor { rpcName, _ ->
                assertEquals("upsert_wrapped_snapshot", rpcName)
                upserts++
                FakeRpcResponse(200, okUpsertBody)
            }),
        )

        val first = coordinator.uploadIfChanged(
            periodKey = "2026", schemaVersion = 1, sourceEventCount = 100,
            totalListeningSec = 3600, checksum = "abc", isFinalized = false,
            summaryJson = Json.parseToJsonElement("{}") as JsonObject,
        )
        assertEquals(true, first)
        assertEquals(1, upserts)

        // Same checksum -> suppressed, reports true ("nothing to do") with no RPC.
        val second = coordinator.uploadIfChanged(
            periodKey = "2026", schemaVersion = 1, sourceEventCount = 100,
            totalListeningSec = 3600, checksum = "abc", isFinalized = false,
            summaryJson = JsonObject(emptyMap()),
        )
        assertEquals(true, second)
        assertEquals(1, upserts, "dedup means no second RPC")

        // force=true bypasses the dedup.
        coordinator.uploadIfChanged(
            periodKey = "2026", schemaVersion = 1, sourceEventCount = 100,
            totalListeningSec = 3600, checksum = "abc", isFinalized = false,
            summaryJson = JsonObject(emptyMap()),
            force = true,
        )
        assertEquals(2, upserts)
    }

    @Test
    fun failedOrNonAppliedUploadReturnsFalseAndStaysRetryable(): Unit = runBlocking {
        var response = FakeRpcResponse(200, okUpsertBody)
        val coordinator = WrappedSyncCoordinator(
            PlaneBEventClient(FakeRpcExecutor { _, _ -> response }),
        )

        val ok = coordinator.uploadIfChanged(
            "2026", 1, 10, 600, "c1", false,
            JsonObject(emptyMap()),
        )
        assertEquals(true, ok)

        // Server says applied=false (e.g. checksum already newer server-side).
        response = FakeRpcResponse(200, """{"status":"OK","applied":false}""")
        val notApplied = coordinator.uploadIfChanged(
            "2026", 1, 10, 600, "c2", false,
            JsonObject(emptyMap()),
        )
        assertEquals(false, notApplied)

        // Hard failure: false again, and the failed checksum is NOT cached as uploaded.
        response = FakeRpcResponse(500, "{}")
        val failed = coordinator.uploadIfChanged(
            "2026", 1, 10, 600, "c3", false,
            JsonObject(emptyMap()),
        )
        assertEquals(false, failed)
    }

    @Test
    fun fetchOrComputePrefersServerSnapshotThenFallsBackToCompute(): Unit = runBlocking {
        var fetches = 0
        var computes = 0
        val coordinator = WrappedSyncCoordinator(
            PlaneBEventClient(FakeRpcExecutor { rpcName, _ ->
                when (rpcName) {
                    "fetch_wrapped_snapshots" -> {
                        fetches++
                        FakeRpcResponse(200, """{"status":"OK","snapshots":[${snapshotJson()}]}""")
                    }
                    "compute_wrapped_snapshot" -> {
                        computes++
                        FakeRpcResponse(200, """{"status":"OK","cached":false,"snapshot":${snapshotJson("2025")}}""")
                    }
                    else -> FakeRpcResponse(500, "{}")
                }
            }),
        )

        val fromFetch = coordinator.fetchOrCompute("2026")
        assertEquals("2026", fromFetch?.periodKey, "server snapshot wins when present")
        assertEquals(0, computes)

        // forceRecompute skips the fetch entirely.
        val computed = coordinator.fetchOrCompute("2025", forceRecompute = true)
        assertEquals("2025", computed?.periodKey)
        assertEquals(1, computes)
        assertEquals(1, fetches)
    }
}
