package com.streamify.sync.v5

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Write fencing + session-epoch lifecycle invariants (#622): the coroutine-context
 * write guard must suppress local echoes while remote apply runs; account switches
 * must wipe state and advance the epoch monotonically; sign-out must fence every
 * later write to null-user; backup restores must run their payload under the
 * remote-apply guard and advance the epoch by two (fence + post-restore); and the
 * epoch id must never regress or reuse across transitions.
 *
 * The [CoreSyncBridge] boundary is exercised against a fake [CoreSyncSource]:
 * rows drain into the v5 outbox with normalized entity types/ops, core rows are
 * deleted only after server acks of the (random-UUID) mutation ids, and
 * re-drains never double-enqueue.
 */
class SyncWriteGuardAndLifecycleTest {

    /** Guard that mirrors the platform actuals (context element), no reflection. */
    private class ContextSyncWriteGuard : SyncWriteGuard {
        override suspend fun <T> withRemoteApply(block: suspend () -> T): T =
            withContext(StreamifyRemoteApplyContext) { block() }

        override suspend fun isRemoteApplying(): Boolean = hasRemoteApplyContext()
    }

    /**
     * Store double over [InMemorySyncV5Store] that records wipe calls and every
     * enqueued row's mutation id (the ids [CoreSyncBridge.onMutationsAcked] keys
     * on — random UUIDs, not core row ids).
     */
    private class RecordingStore(
        private val base: InMemorySyncV5Store = InMemorySyncV5Store(),
    ) : SyncV5Store by base {
        var wipeCalls = 0
        val enqueuedMutationIds = mutableListOf<String>()

        override suspend fun enqueueOrCoalesce(row: SyncOutboxRow) {
            enqueuedMutationIds.add(row.mutationId)
            base.enqueueOrCoalesce(row)
        }

        override suspend fun wipeAllForAccountSwitch() {
            wipeCalls++
        }
    }

    private fun newLifecycle(
        store: RecordingStore,
        legacyOutboxClears: MutableList<Int>,
    ): DefaultSyncSessionLifecycle =
        DefaultSyncSessionLifecycle(
            store = store,
            writeGuard = ContextSyncWriteGuard(),
            clearLegacyCoreOutbox = { legacyOutboxClears.add(1) },
        )

    // ── Write guard semantics ───────────────────────────────────────────────────

    @Test
    fun remoteApplyFlagIsVisibleOnlyInsideTheGuard(): Unit = runBlocking {
        val guard = ContextSyncWriteGuard()

        assertFalse(guard.isRemoteApplying(), "outside remote apply the guard must read false")

        val seenInside = guard.withRemoteApply { guard.isRemoteApplying() }
        assertTrue(seenInside, "inside withRemoteApply the context element must be present")

        assertFalse(guard.isRemoteApplying(), "after the block the flag must drop again")
    }

    @Test
    fun guardPropagatesThroughChildCoroutinesAndAcrossDispatcherSwitches(): Unit = runBlocking {
        val guard = ContextSyncWriteGuard()

        // A top-level coroutine OUTSIDE the guard never sees the marker.
        val outside = async { hasRemoteApplyContext() }
        assertFalse(outside.await(), "coroutines outside withRemoteApply must not see the marker")

        guard.withRemoteApply {
            // child coroutine inherits the context element
            coroutineScope {
                val child = launch { assertTrue(hasRemoteApplyContext()) }
                child.join()
            }
            // withContext keeps coroutine context elements: the guard survives a dispatcher hop
            val across = withContext(Dispatchers.Default) { hasRemoteApplyContext() }
            assertTrue(across, "withRemoteApply must survive a dispatcher switch")
        }
        assertFalse(guard.isRemoteApplying(), "the marker drops once the guarded block returns")
    }

    // ── Epoch monotonicity & fencing ────────────────────────────────────────────

    @Test
    fun authenticateAdvancesEpochAndNeverRegresses(): Unit = runBlocking {
        val store = RecordingStore()
        val clears = mutableListOf<Int>()
        val lifecycle = newLifecycle(store, clears)

        assertEquals(0L, lifecycle.activeEpoch.value.epochId)
        assertNull(lifecycle.activeEpoch.value.userId)

        lifecycle.onUserAuthenticated("user-A")
        val e1 = lifecycle.activeEpoch.value
        assertEquals(1L, e1.epochId)
        assertEquals("user-A", e1.userId)
        assertTrue(e1.scope != null, "authenticated epochs must own a scope")

        lifecycle.onUserAuthenticated("user-A") // same user, existing scope: no-op
        assertEquals(1L, lifecycle.activeEpoch.value.epochId)

        lifecycle.onUserSignedOut(SignOutReason.USER_SIGN_OUT)
        val e2 = lifecycle.activeEpoch.value
        assertEquals(2L, e2.epochId)
        assertNull(e2.userId)
        assertNull(e2.scope)
        assertEquals(1, store.wipeCalls, "sign-out must wipe the v5 store")
        assertEquals(1, clears.size, "sign-out must drain the legacy outbox")

        // Re-auth after sign-out goes through the plain path: epoch advances but
        // the store is NOT re-wiped (it was already wiped at sign-out).
        lifecycle.onUserAuthenticated("user-B")
        assertEquals(3L, lifecycle.activeEpoch.value.epochId)
        assertEquals("user-B", lifecycle.activeEpoch.value.userId)
        assertEquals(1, store.wipeCalls, "post-sign-out auth is not an account switch")
        assertEquals(1, clears.size)
    }

    @Test
    fun directAccountSwitchWipesAndCancelsTheStaleScope(): Unit = runBlocking {
        val store = RecordingStore()
        val clears = mutableListOf<Int>()
        val lifecycle = newLifecycle(store, clears)

        lifecycle.onUserAuthenticated("user-A")
        val staleScope = lifecycle.activeEpoch.value.scope!!
        staleScope.launch {
            kotlinx.coroutines.delay(Long.MAX_VALUE)
        }

        // A -> B without signing out first: account-switch branch.
        lifecycle.onUserAuthenticated("user-B")
        delay(50) // let the cancelled scope settle

        assertEquals(1, store.wipeCalls, "A->B switch must wipe the v5 store")
        assertEquals(1, clears.size, "A->B switch must drain the legacy outbox")
        val newEpoch = lifecycle.activeEpoch.value
        assertEquals(2L, newEpoch.epochId)
        assertEquals("user-B", newEpoch.userId)
        assertTrue(newEpoch.scope !== staleScope, "the new epoch must own a fresh scope")
    }

    @Test
    fun signOutReasonsAllFenceToNullUserAndAdvanceTheEpoch(): Unit = runBlocking {
        for (reason in SignOutReason.entries) {
            val store = RecordingStore()
            val lifecycle = newLifecycle(store, mutableListOf())
            lifecycle.onUserAuthenticated("u-$reason")
            val before = lifecycle.activeEpoch.value.epochId

            lifecycle.onUserSignedOut(reason)
            val after = lifecycle.activeEpoch.value
            assertEquals(before + 1L, after.epochId, "$reason must advance the epoch")
            assertNull(after.userId, "$reason must fence to null user")
            assertEquals(1, store.wipeCalls, "$reason must wipe the store")
        }
    }

    // ── Backup-restore fence ─────────────────────────────────────────────────────

    @Test
    fun backupRestoreFenceWipesSurroundingBlockAndDoublesTheEpoch(): Unit = runBlocking {
        val store = RecordingStore()
        val clears = mutableListOf<Int>()
        val lifecycle = newLifecycle(store, clears)

        lifecycle.onUserAuthenticated("user-A")
        val baseEpoch = lifecycle.activeEpoch.value.epochId

        var sawRemoteApplyInsideFence = false
        val result = lifecycle.withBackupRestoreFence {
            sawRemoteApplyInsideFence = hasRemoteApplyContext()
            "restored"
        }

        assertEquals("restored", result)
        assertTrue(sawRemoteApplyInsideFence, "restore payload must run under the write guard")
        // Fenced epoch + post-restore epoch = +2 from the base, no scope leak in between.
        assertEquals(baseEpoch + 2L, lifecycle.activeEpoch.value.epochId)
        assertEquals("user-A", lifecycle.activeEpoch.value.userId, "restore preserves the user")
        assertTrue(lifecycle.activeEpoch.value.scope != null, "post-restore epoch re-arms a scope")
        // The restore payload wipes once (after the block) plus the legacy-outbox clear.
        assertEquals(1, store.wipeCalls)
        assertEquals(1, clears.size)
    }

    // ── CoreSyncBridge boundary (issue deliverable 1) ────────────────────────────

    private class FakeCoreSource(
        var rows: MutableList<CorePendingMutation>,
        val deleted: MutableList<List<Long>> = mutableListOf(),
    ) : CoreSyncSource {
        override suspend fun readPendingBatch(limit: Int): List<CorePendingMutation> = rows.take(limit)
        override suspend fun deleteConsumed(rowIds: List<Long>) {
            deleted.add(rowIds)
            rows.removeAll { it.coreRowId in rowIds }
        }
        override suspend fun clearAll() {
            rows.clear()
        }
    }

    @Test
    fun coreSyncBridgeDrainsNormalizesAndDefersDeletionUntilAck(): Unit = runBlocking {
        val mutations =
            listOf(
                CorePendingMutation(coreRowId = 1L, entityType = "like", entityKey = "trk-1", op = "D", payloadJson = "{}"),
                CorePendingMutation(coreRowId = 2L, entityType = "library_track", entityKey = "trk-2", op = "insert", payloadJson = "{}"),
                CorePendingMutation(coreRowId = 3L, entityType = "unknown_kind", entityKey = "x", op = "insert", payloadJson = "{}"),
            )
        val source = FakeCoreSource(mutations.toMutableList())
        val store = RecordingStore()
        val bridge = CoreSyncBridge(source, store) { "dev-1" }

        val enqueued = bridge.drainCoreMutationsIntoV5()
        assertEquals(2, enqueued, "unknown entity type must be dropped, the other two drained")
        assertEquals(2, store.enqueuedMutationIds.size)
        assertEquals(0, source.deleted.size, "core rows must survive until the server acks")

        // Re-drain before ack: the same core rows must not double-enqueue.
        val again = bridge.drainCoreMutationsIntoV5()
        assertEquals(0, again, "already-drained rows are filtered by the in-flight map")
        assertEquals(2, store.enqueuedMutationIds.size)
    }

    @Test
    fun coreSyncBridgeDeletesOnlyAckedRowsAndKeepsUnknownAcksNoOp(): Unit = runBlocking {
        val mutations =
            listOf(
                CorePendingMutation(coreRowId = 10L, entityType = "playlist", entityKey = "pl-1", op = "upsert", payloadJson = "{}"),
                CorePendingMutation(coreRowId = 11L, entityType = "setting", entityKey = "theme", op = "upsert", payloadJson = "{}"),
            )
        val source = FakeCoreSource(mutations.toMutableList())
        val store = RecordingStore()
        val bridge = CoreSyncBridge(source, store) { "dev-1" }

        bridge.drainCoreMutationsIntoV5()
        // Ack of an unknown id is a no-op…
        bridge.onMutationsAcked(listOf("never-enqueued"))
        assertEquals(0, source.deleted.size)

        // …and the real ack (a random-UUID mutation id) deletes exactly its core row.
        val ackId = store.enqueuedMutationIds.first()
        bridge.onMutationsAcked(listOf(ackId))
        assertEquals(1, source.deleted.size)
        assertEquals(listOf(10L), source.deleted.single())
    }

    @Test
    fun coreSyncBridgeClearAllWipesBothSides(): Unit = runBlocking {
        val source = FakeCoreSource(mutableListOf(CorePendingMutation(1L, "like", "t", "upsert", "{}")))
        val store = RecordingStore()
        val bridge = CoreSyncBridge(source, store) { "d" }

        bridge.drainCoreMutationsIntoV5()
        bridge.clearAll()
        assertTrue(source.rows.isEmpty(), "clearAll must drain core source rows")
        assertEquals(0, source.deleted.size, "clearAll is not an ack — no deleteConsumed call")
    }

    @Test
    fun coreSyncBridgeOpNormalizationMapsLegacySpelling(): Unit = runBlocking {
        val mutations =
            listOf(
                CorePendingMutation(coreRowId = 5L, entityType = "like", entityKey = "t1", op = "delete", payloadJson = "{}"),
                CorePendingMutation(coreRowId = 6L, entityType = "like", entityKey = "t2", op = "D", payloadJson = "{}"),
                CorePendingMutation(coreRowId = 7L, entityType = "like", entityKey = "t3", op = "insert", payloadJson = "{}"),
            )
        val source = FakeCoreSource(mutations.toMutableList())
        val store = RecordingStore()
        val bridge = CoreSyncBridge(source, store) { "d" }

        assertEquals(3, bridge.drainCoreMutationsIntoV5())
        // delete/D normalize to "delete", insert to "upsert" — observable via the
        // store's outbox contents.
        val pending = store.claimPendingBatch(10)
        val opsById = pending.associate { it.entityKey to it.op }
        assertEquals("delete", opsById["t1"])
        assertEquals("delete", opsById["t2"])
        assertEquals("upsert", opsById["t3"])
    }
}
