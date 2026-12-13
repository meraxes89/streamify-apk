package com.streamify.sync.v5.planeb

import com.streamify.supabase.v5.PlaneBEventClient
import com.streamify.sync.v5.FakeRpcExecutor
import com.streamify.sync.v5.FakeRpcResponse
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Plane B pipeline durability suite (#619): event buffering, flush ordering
 * under a scripted [nowMs] clock, dedup of coalesced checkpoints, and the
 * crash-recovery replay semantics — a rate-limited or transient failure
 * parks the batch PENDING behind a `nextRetryAtMs` gate so a restart
 * replays exactly the un-acked remainder, nothing twice and nothing lost.
 *
 * All RPCs run through the fake executor the sibling Plane B suites use
 * (FakeRpcExecutor) — no network, no Media3, deterministic time.
 */
class PlaybackEventPipelineTest {

    private fun okBody(vararg results: String) =
        """
            {
              "status": "OK",
              "results": [
                ${results.joinToString(",") { r -> "{\"client_event_id\": \"$r\", \"status\": \"inserted\", \"accepted_duration_sec\": 30}" }}
              ]
            }
        """.trimIndent()

    private fun event(
        id: String,
        listenedSec: Int = 30,
        playedAt: String = "2026-12-01T00:00:00Z",
    ) = PendingPlaybackEvent(
        clientEventId = id,
        trackId = "trk-$id",
        playedAtIso = playedAt,
        listenedSec = listenedSec,
    )

    @Test
    fun checkpointsBufferUntilFlushAndCoalesceByClientEventId(): Unit = runBlocking {
        val storage = InMemoryPlaybackEventStorage()
        val client = PlaneBEventClient(FakeRpcExecutor { _, _ -> error("no flush expected") })
        val pipeline = PlaybackEventPipeline(storage, client) { 1000L }

        // 30s → 60s checkpoints for one playback event: one row, the max
        // duration, the playedAt of the first write (immutable).
        pipeline.recordCheckpoint(event("evt-1", listenedSec = 30))
        pipeline.recordCheckpoint(event("evt-1", listenedSec = 60))
        // A late, out-of-order checkpoint never rewinds the max.
        pipeline.recordCheckpoint(event("evt-1", listenedSec = 45))

        assertEquals(1, storage.pendingCount())
        val buffered = storage.getById("evt-1")!!
        assertEquals(60, buffered.listenedSec)
        assertEquals("2026-12-01T00:00:00Z", buffered.playedAtIso)
        assertEquals(PlaybackQueueState.PENDING, buffered.state)

        // Threshold helper reports false under the flush threshold.
        assertTrue(!pipeline.shouldFlushImmediately())
    }

    @Test
    fun flushThresholdTriggersWhenEnoughEventsBuffer(): Unit = runBlocking {
        val storage = InMemoryPlaybackEventStorage()
        val client = PlaneBEventClient(FakeRpcExecutor { _, _ -> error("no flush expected") })
        val pipeline = PlaybackEventPipeline(storage, client) { 1000L }

        repeat(PlaybackEventPipeline.FLUSH_THRESHOLD - 1) { pipeline.recordCheckpoint(event("evt-$it")) }
        assertTrue(!pipeline.shouldFlushImmediately())

        pipeline.recordCheckpoint(event("evt-last"))
        assertTrue(pipeline.shouldFlushImmediately())
    }

    @Test
    fun flushSendsTheOldestPendingFirstAndAcksThemInOrder(): Unit = runBlocking {
        val storage = InMemoryPlaybackEventStorage()
        val sentBatches = mutableListOf<String>()
        val client =
            PlaneBEventClient(
                FakeRpcExecutor { _, bodyJson ->
                    sentBatches += bodyJson
                    FakeRpcResponse(200, okBody("evt-1", "evt-2", "evt-3"))
                },
            )
        val pipeline = PlaybackEventPipeline(storage, client) { 1000L }

        pipeline.recordCheckpoint(event("evt-1", playedAt = "2026-12-01T00:00:10Z"))
        pipeline.recordCheckpoint(event("evt-2", playedAt = "2026-12-01T00:00:20Z"))
        pipeline.recordCheckpoint(event("evt-3", playedAt = "2026-12-01T00:00:30Z"))

        val outcome = pipeline.flushPending("dev-1")
        assertEquals(PlaybackFlushOutcome.Flushed(acked = 3, requeued = 0, rejected = 0), outcome)

        // Insertion order — the linked map keeps arrival order, so the
        // batch replays in the order the events were played.
        assertTrue(sentBatches.single().contains(\"\"client_event_id\":\"evt-1\"\"))
        assertTrue(sentBatches.single().contains("evt-2"))
        assertTrue(sentBatches.single().contains(\"\"played_at\":\"2026-12-01T00:00:10Z\"\"))
        // All three acked, none pending left.
        assertEquals(0, storage.pendingCount())
        for (id in listOf("evt-1", "evt-2", "evt-3")) {
            assertEquals(PlaybackQueueState.ACKED, storage.getById(id)?.state)
        }
    }

    @Test
    fun replayAfterRestartReplaysOnlyTheUnAckedRemainder(): Unit = runBlocking {
        // Crash-recovery contract: what the storage keeps (PENDING rows)
        // is what the next flush replays. Acked rows are never re-sent.
        val storage = InMemoryPlaybackEventStorage()
        // First flush acks evt-1 only; evt-2's item result is missing from
        // the response body — a partially-acked batch must requeue the
        // un-acknowledged row instead of dropping it.
        val missingClient =
            PlaneBEventClient(
                FakeRpcExecutor { _, _ ->
                    FakeRpcResponse(
                        200,
                        """
                          {"status": "OK",
                           "results": [
                             {"client_event_id": "evt-1", "status": "inserted", "accepted_duration_sec": 30}
                           ]}
                        """.trimIndent(),
                    )
                },
            )
        val pipeline = PlaybackEventPipeline(storage, missingClient) { 1000L }

        pipeline.recordCheckpoint(event("evt-1"))
        pipeline.recordCheckpoint(event("evt-2"))
        val outcome = pipeline.flushPending("dev-1")
        assertEquals(PlaybackFlushOutcome.Flushed(acked = 1, requeued = 1, rejected = 0), outcome)

        // evt-2 is PENDING again with its retry counter zeroed and no
        // retry gate set (the response was OK — retry immediately).
        val requeued = storage.getById("evt-2")!!
        assertEquals(PlaybackQueueState.PENDING, requeued.state)
        assertEquals(0, requeued.retryCount)
        assertEquals(0L, requeued.nextRetryAtMs)

        // The "restart": a fresh pipeline over the same storage. Only
        // evt-2 must leave the device again.
        val secondSent = mutableListOf<String>()
        val replayClient =
            PlaneBEventClient(
                FakeRpcExecutor { _, bodyJson ->
                    secondSent += bodyJson
                    FakeRpcResponse(200, okBody("evt-2"))
                },
            )
        val replayPipeline = PlaybackEventPipeline(storage, replayClient) { 2000L }
        val replayOutcome = replayPipeline.flushPending("dev-1")
        assertEquals(PlaybackFlushOutcome.Flushed(acked = 1, requeued = 0, rejected = 0), replayOutcome)

        assertTrue(!secondSent.single().contains("evt-1"), "acked events must not replay after a restart")
        assertTrue(secondSent.single().contains("evt-2"))
    }

    @Test
    fun rateLimitedParksTheBatchBehindTheRetryGateAndNotBefore(): Unit = runBlocking {
        val storage = InMemoryPlaybackEventStorage()
        var nowMs = 1_000L
        val client =
            PlaneBEventClient(
                FakeRpcExecutor { _, _ ->
                    FakeRpcResponse(429, """{"status":"RATE_LIMITED"}""")
                },
            )
        val pipeline = PlaybackEventPipeline(storage, client) { nowMs }

        pipeline.recordCheckpoint(event("evt-1"))
        val outcome = pipeline.flushPending("dev-1")
        // 429 maps to RateLimited with the default 15s backoff.
        assertEquals(PlaybackFlushOutcome.RetryScheduled(15_000L), outcome)

        // The batch is PENDING but parked behind now + retryAfter.
        val parked = storage.getById("evt-1")!!
        assertEquals(PlaybackQueueState.PENDING, parked.state)
        assertEquals(1_000L + 15_000L, parked.nextRetryAtMs)

        // Before the gate: nothing is eligible — the crash-recovery replay
        // cannot fire early under the same clock (one tick before the
        // parked gate of now + retryAfter).
        nowMs = 15_999L
        assertTrue(storage.getPendingBatch(10, nowMs).isEmpty())
        // At and after the gate: the event is eligible again.
        nowMs = 16_000L
        assertEquals(listOf("evt-1"), storage.getPendingBatch(10, nowMs).map { it.clientEventId })
        nowMs = 16_001L
        assertEquals(listOf("evt-1"), storage.getPendingBatch(10, nowMs).map { it.clientEventId })
    }

    @Test
    fun transientFailureGrowsExponentialBackoffPerAttempt(): Unit = runBlocking {
        val storage = InMemoryPlaybackEventStorage()
        var nowMs = 1_000L
        val client =
            PlaneBEventClient(
                FakeRpcExecutor { _, _ ->
                    FakeRpcResponse(503, "backend down")
                },
            )
        val pipeline = PlaybackEventPipeline(storage, client) { nowMs }

        pipeline.recordCheckpoint(event("evt-1"))
        val first = pipeline.flushPending("dev-1")
        assertEquals(PlaybackFlushOutcome.RetryScheduled(2_000L), first)
        assertEquals(1, storage.getById("evt-1")!!.retryCount)

        // Advance past the first gate and fail again: attempt 2 doubles.
        nowMs = 3_001L
        val second = pipeline.flushPending("dev-1")
        assertEquals(PlaybackFlushOutcome.RetryScheduled(4_000L), second)
        assertEquals(2, storage.getById("evt-1")!!.retryCount)

        // Attempt 3: 8s. The backoff sequence is 2s, 4s, 8s…
        nowMs = 7_001L + 1_000L
        val third = pipeline.flushPending("dev-1")
        assertEquals(PlaybackFlushOutcome.RetryScheduled(8_000L), third)
        assertEquals(3, storage.getById("evt-1")!!.retryCount)
    }

    @Test
    fun deviceRevokedBlocksTheFlushAndKeepsTheBatchPending(): Unit = runBlocking {
        val storage = InMemoryPlaybackEventStorage()
        val client =
            PlaneBEventClient(
                FakeRpcExecutor { _, _ ->
                    FakeRpcResponse(200, """{"status": "DEVICE_REVOKED", "revoked_at": "2026-12-01T00:00:00Z"}""")
                },
            )
        val pipeline = PlaybackEventPipeline(storage, client) { 1000L }

        pipeline.recordCheckpoint(event("evt-1"))
        val outcome = pipeline.flushPending("dev-1")
        assertEquals(PlaybackFlushOutcome.Blocked("DEVICE_REVOKED"), outcome)

        // The events survive PENDING with no gate: a re-authorized device
        // replays them, a revoked one drops them on sign-out.
        val parked = storage.getById("evt-1")!!
        assertEquals(PlaybackQueueState.PENDING, parked.state)
        assertEquals(0L, parked.nextRetryAtMs)
        assertEquals(0, parked.retryCount)
    }

    @Test
    fun singleEventTerminalErrorIsRejectedAndDeletedNotRetriedForever(): Unit = runBlocking {
        val storage = InMemoryPlaybackEventStorage()
        val client =
            PlaneBEventClient(
                FakeRpcExecutor { _, _ ->
                    FakeRpcResponse(400, """{"code":"42501","message":"rejected"}""")
                },
            )
        val pipeline = PlaybackEventPipeline(storage, client) { 1000L }

        pipeline.recordCheckpoint(event("evt-1"))
        val outcome = pipeline.flushPending("dev-1")
        assertEquals(PlaybackFlushOutcome.Flushed(acked = 0, requeued = 0, rejected = 1), outcome)
        // A poisoned event is deleted, not parked.
        assertNull(storage.getById("evt-1"))
    }

    @Test
    fun batchTerminalErrorFallsBackToSingleEventSendsAndSalvagesTheGoodOnes(): Unit = runBlocking {
        val storage = InMemoryPlaybackEventStorage()
        // Responses for the per-event bisect stage, keyed by event id; a
        // missing key means "accept this one".
        val perEventResponses = mutableMapOf<String, FakeRpcResponse>()
        val eventId = Regex("\"client_event_id\"\\s*:\\s*\"(evt-\\d+)\"")
        val client =
            PlaneBEventClient(
                FakeRpcExecutor { _, bodyJson ->
                    // Batch send (three events): fail terminally so the
                    // pipeline bisects. A body with exactly one event is a
                    // bisect send.
                    val ids = eventId.findAll(bodyJson).map { it.groupValues[1] }.toList()
                    if (ids.size > 1) {
                        FakeRpcResponse(400, """{"code":"23502","message":"batch rejected"}""")
                    } else {
                        perEventResponses[ids.single()] ?: FakeRpcResponse(200, okBody(ids.single()))
                    }
                },
            )
        val pipeline = PlaybackEventPipeline(storage, client) { 1000L }

        pipeline.recordCheckpoint(event("evt-1"))
        pipeline.recordCheckpoint(event("evt-2"))
        pipeline.recordCheckpoint(event("evt-3"))
        // evt-2 is poisoned per-event; evt-1 and evt-3 are fine.
        perEventResponses["evt-2"] = FakeRpcResponse(400, """{"code":"23502","message":"bad row"}""")

        val outcome = pipeline.flushPending("dev-1")
        assertEquals(PlaybackFlushOutcome.Flushed(acked = 2, requeued = 0, rejected = 1), outcome)
        assertEquals(PlaybackQueueState.ACKED, storage.getById("evt-1")?.state)
        assertEquals(PlaybackQueueState.ACKED, storage.getById("evt-3")?.state)
        assertNull(storage.getById("evt-2"))
    }

    @Test
    fun rejectedServerVerdictDeletesTheEventAndCountedAsRejected(): Unit = runBlocking {
        val storage = InMemoryPlaybackEventStorage()
        val client =
            PlaneBEventClient(
                FakeRpcExecutor { _, _ ->
                    FakeRpcResponse(
                        200,
                        """{"status": "OK", "results": [
                             {"client_event_id": "evt-1", "status": "rejected", "error_code": "DUPLICATE"}
                           ]}""",
                    )
                },
            )
        val pipeline = PlaybackEventPipeline(storage, client) { 1000L }

        pipeline.recordCheckpoint(event("evt-1"))
        val outcome = pipeline.flushPending("dev-1")
        assertEquals(PlaybackFlushOutcome.Flushed(acked = 0, requeued = 0, rejected = 1), outcome)
        assertNull(storage.getById("evt-1"))
    }
}
