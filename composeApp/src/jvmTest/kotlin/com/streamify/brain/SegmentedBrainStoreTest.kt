package com.streamify.brain

import com.streamify.brain.adapter.BrainSegments
import com.streamify.brain.adapter.BrainSegmentWriter
import com.streamify.brain.adapter.BufferedExposureStoreAdapter
import com.streamify.brain.adapter.JvmBrainSegmentWriter
import com.streamify.brain.api.TrackKey
import com.streamify.brain.adapter.SegmentedCandidateCacheAdapter
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.ArtistId
import com.streamify.brain.adapter.SegmentedSignalLogAdapter
import com.streamify.brain.adapter.SegmentedTasteStoreAdapter
import com.streamify.brain.adapter.isExportableHomeBrainEntry
import com.streamify.brain.adapter.prepareHomeBrainAfterBackupRestore
import com.streamify.brain.spi.ExposureKind
import com.streamify.brain.spi.ExposureRecord
import com.streamify.brain.spi.PersistedTasteState
import com.streamify.brain.spi.StoredTasteModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SegmentedBrainStoreTest {
    private class InMemoryWriter : BrainSegmentWriter {
        val logs = HashMap<String, StringBuilder>()
        val snapshots = HashMap<String, String>()
        val snapshotWrites = HashMap<String, Int>()
        val logAppends = HashMap<String, Int>()

        override suspend fun appendLine(segment: String, line: String): Long {
            val sb = logs.getOrPut(segment) { StringBuilder() }
            sb.append(line).append('\n')
            logAppends[segment] = (logAppends[segment] ?: 0) + 1
            return sb.count { it == '\n' }.toLong()
        }

        override suspend fun writeSnapshot(segment: String, json: String) {
            snapshots[segment] = json
            snapshotWrites[segment] = (snapshotWrites[segment] ?: 0) + 1
        }

        override suspend fun readSnapshot(segment: String): String? = snapshots[segment]

        override suspend fun readLines(segment: String): List<String> =
            logs[segment]?.toString()?.split('\n')?.filter { it.isNotBlank() }.orEmpty()

        override suspend fun clearSegment(segment: String) {
            logs.remove(segment)
            snapshots.remove(segment)
        }

        override suspend fun truncateLog(segment: String) {
            logs.remove(segment)
        }
    }

    @Test
    fun signalLogAppendsIncrementallyAndSnapshotsAfterThreshold() = runBlocking {
        val writer = InMemoryWriter()
        val adapter = SegmentedSignalLogAdapter(writer, onBootstrapRequired = { emptyList() })

        val first = adapter.append(
            Signal.Played(
                id = "p1",
                atEpochMs = 1_000L,
                localHourOfDay = 10,
                trackKey = TrackKey("v1"),
                artistIds = listOf(ArtistId("a1")),
                playedMs = 100_000L,
                durationMs = 120_000L,
            ),
        )
        assertEquals(1L, first)
        assertEquals(1L, adapter.latestCursor())

        // Before the snapshot threshold, appends only grow the log — no snapshot rewrite.
        repeat(10) { idx ->
            adapter.append(
                Signal.Played(
                    id = "p_$idx",
                    atEpochMs = 2_000L + idx,
                    localHourOfDay = 10,
                    trackKey = TrackKey("v_${idx + 2}"),
                    playedMs = 100_000L,
                    durationMs = 120_000L,
                ),
            )
        }
        assertTrue(
            (writer.snapshotWrites[BrainSegments.SIGNALS] ?: 0) == 1,
            "only the one-time bootstrap snapshot should exist before SNAPSHOT_EVERY appends",
        )
        assertEquals(11, writer.logAppends[BrainSegments.SIGNALS] ?: 0)

        // Crossing SNAPSHOT_EVERY appends compacts into a snapshot and truncates the log.
        repeat(SegmentedSignalLogAdapter.SNAPSHOT_EVERY + 5) { idx ->
            adapter.append(
                Signal.Played(
                    id = "bulk_$idx",
                    atEpochMs = 3_000L + idx,
                    localHourOfDay = 11,
                    trackKey = TrackKey("bulk_$idx"),
                    playedMs = 100_000L,
                    durationMs = 120_000L,
                ),
            )
        }
        val snap = writer.snapshots[BrainSegments.SIGNALS]
        assertTrue(!snap.isNullOrBlank(), "snapshot must be written after threshold")
        assertEquals(2, writer.snapshotWrites[BrainSegments.SIGNALS] ?: 0)
        val logLines = writer.logs[BrainSegments.SIGNALS]?.toString()?.count { it == '\n' } ?: 0
        assertEquals(16, logLines, "compaction must truncate log after SNAPSHOT_EVERY and keep only tail appends")

        // Fresh adapter reload merges the compacted snapshot + remaining tail log lines from storage.
        val reloaded = SegmentedSignalLogAdapter(writer, onBootstrapRequired = { emptyList() })
        val entries = reloaded.readAfter(0L, limit = 10_000)
        assertEquals(reloaded.latestCursor().toInt(), entries.size)
        assertEquals(216, entries.size)
        assertTrue(entries.zipWithNext().all { (a, b) -> a.cursor < b.cursor }, "cursors must stay monotonic")
    }

    @Test
    fun exposureAppendBatchesBehindDebounceAndFlushesOnDemand() = runBlocking {
        val writer = InMemoryWriter()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val adapter = BufferedExposureStoreAdapter(
            writer = writer,
            flushScope = scope,
            flushDelayMs = 60_000L,
        )

        // Impressions buffer in memory only — no disk write per tile.
        repeat(10) { idx ->
            adapter.append(
                ExposureRecord(TrackKey("t_$idx"), emptyList(), "quick_picks", idx, 1_000L + idx, ExposureKind.IMPRESSED),
            )
        }
        assertTrue(writer.snapshots[BrainSegments.EXPOSURES].isNullOrBlank())

        // Fresh impressions are visible to the next refresh immediately (read folds the buffer).
        val recent = adapter.readRecent(0L)
        assertEquals(10, recent.size)

        // Explicit lifecycle-stop flush persists the batch.
        adapter.flush()
        val persisted = writer.snapshots[BrainSegments.EXPOSURES]
        assertTrue(!persisted.isNullOrBlank(), "flush must persist the buffered batch")
        assertEquals(1, writer.snapshotWrites[BrainSegments.EXPOSURES] ?: 0)

        // Debounced auto-flush also lands once the quiet window completes.
        val lateGates = Channel<CompletableDeferred<Unit>>(Channel.UNLIMITED)
        val lateAdapter = BufferedExposureStoreAdapter(
            writer = writer,
            flushScope = scope,
            flushDelayMs = 2_000L,
            delayFn = {
                val gate = CompletableDeferred<Unit>()
                lateGates.trySend(gate)
                gate.await()
            },
        )
        lateAdapter.append(ExposureRecord(TrackKey("t_late"), emptyList(), "quick_picks", 0, 9_000L, ExposureKind.PLAYED))
        val gate = withTimeout(2_000L) { lateGates.receive() }
        gate.complete(Unit)
        withTimeout(2_000L) {
            while ((writer.snapshotWrites[BrainSegments.EXPOSURES] ?: 0) < 2) {
                yield()
            }
        }
        val afterDebounce = lateAdapter.readRecent(0L)
        assertEquals(11, afterDebounce.size)

        scope.cancel()
    }

    @Test
    fun exposureDebounceCoalescesBurstsWithoutRedundantLogWrites() = runBlocking {
        val writer = InMemoryWriter()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val timers = Channel<Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>>(Channel.UNLIMITED)
        val adapter = BufferedExposureStoreAdapter(
            writer = writer,
            flushScope = scope,
            flushDelayMs = 2_000L,
            delayFn = {
                val gate = CompletableDeferred<Unit>()
                val cancelled = CompletableDeferred<Unit>()
                timers.trySend(gate to cancelled)
                try {
                    gate.await()
                } catch (ce: CancellationException) {
                    cancelled.complete(Unit)
                    throw ce
                }
            },
        )

        adapter.append(ExposureRecord(TrackKey("t_1"), emptyList(), "quick_picks", 0, 1_000L, ExposureKind.IMPRESSED))
        val (_, firstCancelled) = withTimeout(2_000L) { timers.receive() }
        assertEquals(0, writer.snapshotWrites[BrainSegments.EXPOSURES] ?: 0)

        // Second append must cancel the first timer and hold until the second timer completes.
        adapter.append(ExposureRecord(TrackKey("t_2"), emptyList(), "quick_picks", 1, 2_500L, ExposureKind.IMPRESSED))
        withTimeout(2_000L) { firstCancelled.await() }
        val (secondGate, _) = withTimeout(2_000L) { timers.receive() }
        assertEquals(0, writer.snapshotWrites[BrainSegments.EXPOSURES] ?: 0)

        // Completing the second quiet timer writes one compacted snapshot and zero redundant log appends.
        secondGate.complete(Unit)
        withTimeout(2_000L) {
            while ((writer.snapshotWrites[BrainSegments.EXPOSURES] ?: 0) < 1) {
                yield()
            }
        }
        assertEquals(1, writer.snapshotWrites[BrainSegments.EXPOSURES] ?: 0)
        assertEquals(0, writer.logAppends[BrainSegments.EXPOSURES] ?: 0)
        assertEquals(2, adapter.readRecent(0L).size)

        scope.cancel()
    }

    @Test
    fun exposurePruneBeforeDropsOldRecordsOnly() = runBlocking {
        val writer = InMemoryWriter()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val adapter = BufferedExposureStoreAdapter(writer = writer, flushScope = scope, flushDelayMs = 60_000L)

        adapter.append(ExposureRecord(TrackKey("t_old"), emptyList(), "quick_picks", 0, 1_000L, ExposureKind.IMPRESSED))
        adapter.append(ExposureRecord(TrackKey("t_new"), emptyList(), "quick_picks", 1, 5_000L, ExposureKind.PLAYED))
        adapter.flush()

        adapter.pruneBefore(3_000L)
        val recent = adapter.readRecent(0L)
        assertEquals(listOf(TrackKey("t_new")), recent.map { it.trackKey })
        scope.cancel()
    }

    @Test
    fun exposureStoreCapsPersistedRecords() = runBlocking {
        val writer = InMemoryWriter()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val adapter = BufferedExposureStoreAdapter(writer = writer, flushScope = scope, flushDelayMs = 60_000L)

        repeat(BufferedExposureStoreAdapter.MAX_EXPOSURES + 50) { idx ->
            adapter.append(
                ExposureRecord(TrackKey("t_$idx"), emptyList(), "quick_picks", 0, idx * 10L, ExposureKind.IMPRESSED),
            )
        }
        adapter.flush()
        assertTrue(adapter.readRecent(0L).size <= BufferedExposureStoreAdapter.MAX_EXPOSURES)
        scope.cancel()
    }

    @Test
    fun tasteAndCandidateCacheRoundTripThroughSegments() = runBlocking {
        val writer = InMemoryWriter()
        val taste = SegmentedTasteStoreAdapter(writer)
        val stored = StoredTasteModel(version = 1, cursor = 42L, state = PersistedTasteState(cursor = 42L))
        taste.write(stored)
        assertEquals(42L, taste.read()?.cursor)

        val cache = SegmentedCandidateCacheAdapter(writer)
        cache.write(
            com.streamify.brain.spi.CachedCandidatePool(
                cachedAtEpochMs = 10_000L,
                regionCode = "US",
                candidates = listOf(
                    CandidateItem(
                        trackKey = TrackKey("c1"),
                        videoId = "c1",
                        title = "Cached",
                        sourcePool = SlotPool.DISCOVERY,
                        originTag = OriginTag.RELATED_ARTIST_TOP,
                    ),
                ),
            ),
        )
        assertNotNull(cache.read(maxAgeMs = 5_000L, nowEpochMs = 12_000L))
        assertNull(cache.read(maxAgeMs = 5_000L, nowEpochMs = 20_000L))

        taste.clear()
        assertNull(taste.read())
    }

    @Test
    fun clearDismissedRemovesVetoedRecordsAcrossPersistedAndBufferedExposures() = runBlocking {
        val writer = InMemoryWriter()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val adapter = BufferedExposureStoreAdapter(writer = writer, flushScope = scope, flushDelayMs = 60_000L)

        // Persisted track dismissal + buffered artist dismissal + unrelated impression.
        adapter.append(ExposureRecord(TrackKey("t_veto"), listOf(ArtistId("a1")), "veto", 0, 1_000L, ExposureKind.DISMISSED))
        adapter.flush()
        adapter.append(ExposureRecord(TrackKey(""), listOf(ArtistId("a_bad"), ArtistId("nm:bad artist")), "veto", 0, 2_000L, ExposureKind.DISMISSED))
        adapter.append(ExposureRecord(TrackKey("t_keep"), listOf(ArtistId("a1")), "quick_picks", 0, 3_000L, ExposureKind.IMPRESSED))

        adapter.clearDismissed(trackKey = TrackKey("t_veto"), artistIds = listOf(ArtistId("nm:bad artist")))

        val remaining = adapter.readRecent(0L)
        assertEquals(listOf(TrackKey("t_keep")), remaining.map { it.trackKey })
        scope.cancel()
    }

    @Test
    fun legacyBackupRestoreClearsStaleBrainAndRealignsFromRoomWithoutStaleDataStore() = runBlocking {
        val writer = InMemoryWriter()
        val staleAdapter = SegmentedSignalLogAdapter(
            writer = writer,
            onBootstrapRequired = {
                listOf(
                    Signal.Played(
                        id = "old_play",
                        atEpochMs = 1_000L,
                        localHourOfDay = 10,
                        trackKey = TrackKey("old_trk"),
                        artistIds = listOf(ArtistId("old_art")),
                        playedMs = 60_000L,
                        durationMs = 120_000L,
                    ),
                )
            },
        )
        assertEquals(listOf(TrackKey("old_trk")), staleAdapter.readAfter(0L).map { (it.signal as Signal.Played).trackKey })
        SegmentedTasteStoreAdapter(writer).write(StoredTasteModel(version = 1, cursor = 1L, state = PersistedTasteState(cursor = 1L)))
        SegmentedCandidateCacheAdapter(writer).write(
            com.streamify.brain.spi.CachedCandidatePool(cachedAtEpochMs = 1_000L, regionCode = "US"),
        )

        prepareHomeBrainAfterBackupRestore(writer = writer, restoredHomeBrainFromArchive = false)
        assertNotNull(writer.readSnapshot(BrainSegments.RESTORE_PENDING))
        assertNull(SegmentedTasteStoreAdapter(writer).read())
        assertNull(SegmentedCandidateCacheAdapter(writer).read(maxAgeMs = Long.MAX_VALUE, nowEpochMs = 2_000L))

        var legacyCalled = 0
        var restoreMinerCalled = 0
        val restartedAdapter = SegmentedSignalLogAdapter(
            writer = writer,
            onBootstrapRequired = {
                legacyCalled++
                emptyList()
            },
            onRestoreBootstrapRequired = {
                restoreMinerCalled++
                listOf(
                    Signal.Liked(
                        id = "restored_like",
                        atEpochMs = 5_000L,
                        localHourOfDay = 18,
                        trackKey = TrackKey("restored_trk"),
                        artistIds = listOf(ArtistId("restored_art")),
                        isLiked = true,
                    ),
                )
            },
        )

        val entries = restartedAdapter.readAfter(0L)
        assertEquals(0, legacyCalled)
        assertEquals(1, restoreMinerCalled)
        assertNull(writer.readSnapshot(BrainSegments.RESTORE_PENDING))
        assertEquals(listOf(TrackKey("restored_trk")), entries.map { (it.signal as Signal.Liked).trackKey })

        // Subsequent launch must read the persisted restored signals directly without re-mining.
        val nextBootAdapter = SegmentedSignalLogAdapter(
            writer = writer,
            onBootstrapRequired = {
                legacyCalled++
                emptyList()
            },
            onRestoreBootstrapRequired = {
                restoreMinerCalled++
                emptyList()
            },
        )
        assertEquals(1, nextBootAdapter.readAfter(0L).size)
        assertEquals(0, legacyCalled)
        assertEquals(1, restoreMinerCalled)
    }

    @Test
    fun backupRestoreWithHomeBrainPreservesSignalsClearsCandidatesAndValidatesEntries() = runBlocking {
        val writer = InMemoryWriter()
        val existing = SegmentedSignalLogAdapter(
            writer = writer,
            onBootstrapRequired = { emptyList() },
        )
        existing.append(
            Signal.Liked(
                id = "kept_like",
                atEpochMs = 2_000L,
                localHourOfDay = 12,
                trackKey = TrackKey("kept_trk"),
                isLiked = true,
            ),
        )
        SegmentedCandidateCacheAdapter(writer).write(
            com.streamify.brain.spi.CachedCandidatePool(cachedAtEpochMs = 1_000L, regionCode = "US"),
        )

        prepareHomeBrainAfterBackupRestore(writer = writer, restoredHomeBrainFromArchive = true)
        assertNull(writer.readSnapshot(BrainSegments.RESTORE_PENDING))
        assertNull(SegmentedCandidateCacheAdapter(writer).read(maxAgeMs = Long.MAX_VALUE, nowEpochMs = 2_000L))
        assertEquals(1, SegmentedSignalLogAdapter(writer = writer, onBootstrapRequired = { emptyList() }).readAfter(0L).size)

        assertTrue(isExportableHomeBrainEntry("signals/snapshot.json"))
        assertTrue(isExportableHomeBrainEntry("signals/signals.log"))
        assertTrue(isExportableHomeBrainEntry("exposures/snapshot.json"))
        assertTrue(isExportableHomeBrainEntry("taste/snapshot.json"))
        assertTrue(isExportableHomeBrainEntry("taste__work/snapshot.json"))
        assertTrue(isExportableHomeBrainEntry("signals__work/signals.log"))
        assertFalse(isExportableHomeBrainEntry("candidates/snapshot.json"))
        assertFalse(isExportableHomeBrainEntry("restore_pending/snapshot.json"))
        assertFalse(isExportableHomeBrainEntry("../secret.json"))
        assertFalse(isExportableHomeBrainEntry("signals\\snapshot.json"))
        assertFalse(isExportableHomeBrainEntry("signals/sub/snapshot.json"))
    }

    @Test
    fun jvmBrainSegmentWriterSatisfiesAppendSnapshotTruncateAndClearContract() = runBlocking {
        val segment = "contract_test_${System.nanoTime()}"
        val kvBacking = HashMap<String, String>()
        val kvWriter = com.streamify.brain.adapter.KeyValueBrainSegmentWriter(
            storage = object : com.streamify.brain.adapter.BrainKeyValueStorage {
                override fun getItem(key: String): String? = kvBacking[key]
                override fun setItem(key: String, value: String) { kvBacking[key] = value }
                override fun removeItem(key: String) { kvBacking.remove(key) }
            },
        )
        val writers: List<BrainSegmentWriter> = listOf(InMemoryWriter(), JvmBrainSegmentWriter(), kvWriter)
        for (writer in writers) {
            try {
                writer.clearSegment(segment)
                assertNull(writer.readSnapshot(segment))
                assertTrue(writer.readLines(segment).isEmpty())

                assertEquals(1L, writer.appendLine(segment, """{"n":1}"""))
                assertEquals(2L, writer.appendLine(segment, """{"n":2}"""))
                assertEquals(listOf("""{"n":1}""", """{"n":2}"""), writer.readLines(segment))

                writer.writeSnapshot(segment, """{"cursor":2}""")
                assertEquals("""{"cursor":2}""", writer.readSnapshot(segment))

                writer.truncateLog(segment)
                assertTrue(writer.readLines(segment).isEmpty())
                assertEquals("""{"cursor":2}""", writer.readSnapshot(segment))

                writer.clearSegment(segment)
                assertNull(writer.readSnapshot(segment))
                assertTrue(writer.readLines(segment).isEmpty())
            } finally {
                writer.clearSegment(segment)
            }
        }
    }

    @Test
    fun flushPreservesBufferWhenWriteSnapshotThrowsAndSucceedsOnRetry() = runBlocking {
        val delegate = InMemoryWriter()
        var failWrite = true
        val failingWriter = object : BrainSegmentWriter by delegate {
            override suspend fun writeSnapshot(segment: String, json: String) {
                if (failWrite) throw IllegalStateException("disk full")
                delegate.writeSnapshot(segment, json)
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val adapter = BufferedExposureStoreAdapter(
                writer = failingWriter,
                flushScope = scope,
                flushDelayMs = 60_000L,
            )
            val record = ExposureRecord(
                atEpochMs = 1_000L,
                trackKey = TrackKey("trk_flush_retry"),
                artistIds = listOf(ArtistId("art_1")),
                shelfId = "quick_picks",
                slotIndex = 0,
                kind = ExposureKind.IMPRESSED,
            )
            adapter.append(record)

            val thrown = runCatching { adapter.flush() }.exceptionOrNull()
            assertNotNull(thrown)
            // Buffer must still hold the record in memory after the failed flush.
            assertEquals(listOf(record), adapter.readRecent(0L))
            assertNull(delegate.readSnapshot(BrainSegments.EXPOSURES))

            // Retrying once disk recovers must persist the preserved buffer.
            failWrite = false
            adapter.flush()
            assertNotNull(delegate.readSnapshot(BrainSegments.EXPOSURES))
            assertEquals(listOf(record), adapter.readRecent(0L))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun dayOneBootstrapFailureRetriesOnNextReadInsteadOfMarkingBootstrapped() = runBlocking {
        val writer = InMemoryWriter()
        var attempts = 0
        val seed = Signal.Liked(
            id = "seed_1",
            atEpochMs = 1_000L,
            localHourOfDay = 10,
            trackKey = TrackKey("trk_seed"),
            isLiked = true,
        )
        val adapter = SegmentedSignalLogAdapter(
            writer = writer,
            onBootstrapRequired = {
                attempts++
                if (attempts == 1) throw IllegalStateException("Room DB locked")
                listOf(seed)
            },
        )

        // First attempt fails: returns empty without persisting bootstrapped = true.
        assertTrue(adapter.readAfter(0L).isEmpty())
        assertNull(writer.readSnapshot(BrainSegments.SIGNALS))

        // Second attempt retries and succeeds.
        val recovered = adapter.readAfter(0L)
        assertEquals(1, recovered.size)
        assertEquals(seed.id, recovered.first().signal.id)
        assertEquals(2, attempts)
    }

    @Test
    fun restoreBootstrapFailureKeepsPendingMarkerAndRetriesOnNextRead() = runBlocking {
        val writer = InMemoryWriter()
        prepareHomeBrainAfterBackupRestore(writer = writer, restoredHomeBrainFromArchive = false)
        assertNotNull(writer.readSnapshot(BrainSegments.RESTORE_PENDING))

        var attempts = 0
        val restoredSeed = Signal.Liked(
            id = "restored_seed",
            atEpochMs = 2_000L,
            localHourOfDay = 14,
            trackKey = TrackKey("trk_restored"),
            isLiked = true,
        )
        val adapter = SegmentedSignalLogAdapter(
            writer = writer,
            onBootstrapRequired = { emptyList() },
            onRestoreBootstrapRequired = {
                attempts++
                if (attempts == 1) throw IllegalStateException("Room DB temporarily unavailable")
                listOf(restoredSeed)
            },
        )

        assertTrue(adapter.readAfter(0L).isEmpty())
        assertNotNull(writer.readSnapshot(BrainSegments.RESTORE_PENDING))

        val recovered = adapter.readAfter(0L)
        assertEquals(1, recovered.size)
        assertEquals(restoredSeed.id, recovered.first().signal.id)
        assertNull(writer.readSnapshot(BrainSegments.RESTORE_PENDING))
        assertEquals(2, attempts)
    }

    @Test
    fun exposureAdapterClearCancelsPendingDebounceAndDropsCacheAndSegment() = runBlocking {
        val writer = InMemoryWriter()
        val debounceGate = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val adapter = BufferedExposureStoreAdapter(
                writer = writer,
                flushScope = scope,
                flushDelayMs = 1_000L,
                delayFn = { debounceGate.await() },
            )
            val preRestore = ExposureRecord(
                atEpochMs = 1_000L,
                trackKey = TrackKey("pre_restore_trk"),
                artistIds = listOf(ArtistId("pre_art")),
                shelfId = "quick_picks",
                slotIndex = 0,
                kind = ExposureKind.IMPRESSED,
            )
            adapter.append(preRestore)
            // Clear while the debounce timer is armed; the timer must be cancelled and
            // must not write pre-restore data even if the gate completes afterwards.
            adapter.clear()
            debounceGate.complete(Unit)
            yield()

            assertTrue(adapter.readRecent(0L).isEmpty())
            assertNull(writer.readSnapshot(BrainSegments.EXPOSURES))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun restorePendingMarkerClearsStaleExposuresSegment() = runBlocking {
        val writer = InMemoryWriter()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val exposures = BufferedExposureStoreAdapter(
                writer = writer,
                flushScope = scope,
                flushDelayMs = 60_000L,
            )
            exposures.append(
                ExposureRecord(
                    atEpochMs = 1_000L,
                    trackKey = TrackKey("stale_trk"),
                    artistIds = listOf(ArtistId("stale_art")),
                    shelfId = "quick_picks",
                    slotIndex = 0,
                    kind = ExposureKind.DISMISSED,
                ),
            )
            exposures.flush()
            assertNotNull(writer.readSnapshot(BrainSegments.EXPOSURES))

            // Simulate marker-only restore path.
            writer.writeSnapshot(BrainSegments.RESTORE_PENDING, "room")
            val signals = SegmentedSignalLogAdapter(
                writer = writer,
                onBootstrapRequired = { emptyList() },
                onRestoreBootstrapRequired = { emptyList() },
            )
            signals.readAfter(0L)

            assertNull(writer.readSnapshot(BrainSegments.EXPOSURES))
            assertNull(writer.readSnapshot(BrainSegments.RESTORE_PENDING))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun keyValueWriterPropagatesWriteFailuresLogsWarningAndKeepsInMemoryFallback() = runBlocking {
        val backing = HashMap<String, String>()
        val warnings = ArrayList<String>()
        var failWrites = true
        val storage = object : com.streamify.brain.adapter.BrainKeyValueStorage {
            override fun getItem(key: String): String? = backing[key]
            override fun setItem(key: String, value: String) {
                if (failWrites) throw IllegalStateException("QuotaExceededError")
                backing[key] = value
            }
            override fun removeItem(key: String) {
                backing.remove(key)
            }
        }
        val writer = com.streamify.brain.adapter.KeyValueBrainSegmentWriter(
            storage = storage,
            onPersistFailure = { msg, _ -> warnings.add(msg) },
        )

        val snapError = runCatching { writer.writeSnapshot("taste", """{"v":1}""") }.exceptionOrNull()
        assertNotNull(snapError)
        assertTrue(writer.isStorageDegraded)
        assertEquals(1, warnings.size)
        // In-memory fallback still serves the session read.
        assertEquals("""{"v":1}""", writer.readSnapshot("taste"))

        val appendError = runCatching { writer.appendLine("signals", """{"id":1}""") }.exceptionOrNull()
        assertNotNull(appendError)
        assertEquals(listOf("""{"id":1}"""), writer.readLines("signals"))

        // Once storage recovers, writes succeed and clear the degraded flag.
        failWrites = false
        writer.writeSnapshot("taste", """{"v":2}""")
        assertFalse(writer.isStorageDegraded)
        assertEquals("""{"v":2}""", backing["hb_taste_snap"])
    }

    @Test
    fun segmentedSignalLogRetainsPinnedAnchorAndVetoAcross2100Signals() = runBlocking {
        val writer = InMemoryWriter()
        val adapter = SegmentedSignalLogAdapter(
            writer = writer,
            onBootstrapRequired = { emptyList() },
        )
        adapter.append(
            Signal.Anchor(
                id = "seg_anc",
                atEpochMs = 1_000L,
                localHourOfDay = 9,
                artists = listOf(
                    com.streamify.brain.api.AnchorArtist(
                        artistId = ArtistId("a_pin"),
                        name = "Pinned Artist",
                    ),
                ),
                genres = emptyList(),
            ),
        )
        adapter.append(
            Signal.Vetoed(
                id = "seg_veto",
                atEpochMs = 1_100L,
                localHourOfDay = 9,
                subject = com.streamify.brain.api.SubjectRef.Track(TrackKey("seg_blocked")),
            ),
        )

        repeat(2_100) { idx ->
            adapter.append(
                Signal.Played(
                    id = "seg_p_$idx",
                    atEpochMs = 2_000L + idx * 1_000L,
                    localHourOfDay = 12,
                    trackKey = TrackKey("seg_t_$idx"),
                    playedMs = 180_000L,
                    durationMs = 180_000L,
                ),
            )
        }

        val reloaded = SegmentedSignalLogAdapter(
            writer = writer,
            onBootstrapRequired = { emptyList() },
        )
        val retained = reloaded.readAfter(0L, limit = 5_000)
        assertEquals(2_000, retained.size)
        assertTrue(retained.any { it.signal is Signal.Anchor })
        assertTrue(
            retained.any {
                val s = it.signal
                s is Signal.Vetoed && s.subject == com.streamify.brain.api.SubjectRef.Track(TrackKey("seg_blocked"))
            },
        )
    }

    @Test
    fun jvmWriterOverwritesExistingSnapshotAtomically() = runBlocking {
        val segment = "atomic_overwrite_${System.nanoTime()}"
        val writer = JvmBrainSegmentWriter()
        try {
            writer.writeSnapshot(segment, """{"version":1}""")
            assertEquals("""{"version":1}""", writer.readSnapshot(segment))

            writer.writeSnapshot(segment, """{"version":2}""")
            assertEquals("""{"version":2}""", writer.readSnapshot(segment))
        } finally {
            writer.clearSegment(segment)
        }
    }

    @Test
    fun corruptSignalAndExposureSnapshotsAreQuarantinedInsteadOfSilentlyIgnored() = runBlocking {
        val writer = InMemoryWriter()
        val corruptSignals = "{corrupt_signals_json"
        val corruptExposures = "[corrupt_exposures_json"
        writer.writeSnapshot(BrainSegments.SIGNALS, corruptSignals)
        writer.writeSnapshot(BrainSegments.EXPOSURES, corruptExposures)

        val signalAdapter = SegmentedSignalLogAdapter(
            writer = writer,
            onBootstrapRequired = { emptyList() },
        )
        signalAdapter.readAfter(0L)
        assertEquals(corruptSignals, writer.readSnapshot("${BrainSegments.SIGNALS}_corrupt"))

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val exposureAdapter = BufferedExposureStoreAdapter(
                writer = writer,
                flushScope = scope,
                flushDelayMs = 60_000L,
            )
            assertTrue(exposureAdapter.readRecent(0L).isEmpty())
            assertEquals(corruptExposures, writer.readSnapshot("${BrainSegments.EXPOSURES}_corrupt"))
        } finally {
            scope.cancel()
        }
    }
}
