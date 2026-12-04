/**
 * Rate-limited telemetry wrapper: token bucket plus short-window dedupe in front of an inner
 * sink, with a lock-free, non-suspending emit path that can never block or crash the caller.
 */
package com.streamify.sdui.core.telemetry

import com.streamify.sdui.contract.SduiDiagnosticEvent
import com.streamify.sdui.core.ports.SduiClockPort
import com.streamify.sdui.core.ports.SduiTelemetryPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Lifetime counters of the rate limiter, owned by the drain paths (see
 * [RateLimitedSduiTelemetry.stats]).
 */
data class SduiTelemetryStats(
    val emitted: Long,
    val dropped: Long,
    val deduped: Long,
)

/**
 * [SduiTelemetryPort] decorator protecting the host sink with a token bucket
 * ([capacityPerMinute] tokens, refilled continuously at capacity/minute) and a
 * [dedupeWindowMs] dedupe window keyed on `type|screenId|message`.
 *
 * Concurrency design (telemetry must never block or crash the caller, and must stay pure
 * commonMain): [emit] only `trySend`s into a bounded [Channel] — thread-safe, non-blocking
 * and non-suspending on every KMP target, with no need for atomics, `runBlocking` (absent on
 * WasmJS) or platform locks. All bucket, dedupe and counter state is mutated only inside
 * [processEvent], serialized by [mutex], and the mutex is never held across the inner port
 * call or any other suspension point (copy-out pattern). The drain paths that feed
 * [processEvent] — [launchPump] (a caller-supplied scope consumes the channel in the
 * background), [pumpOnce] (drains the currently-buffered events once; tests and scope-less
 * collectors) and [stats] (a drain-then-snapshot) — are therefore race-free against each
 * other and against [emit], with or without a running pump.
 *
 * Backpressure semantics: when the channel is full, [emit] drops the event silently — a full
 * telemetry buffer must never stall the render/fetch pipeline. Such overflow drops happen on
 * the caller side of the channel and are therefore invisible to [SduiTelemetryStats.dropped],
 * which counts only rate-limit (token-exhaustion) drops observed by the drain path.
 */
class RateLimitedSduiTelemetry(
    private val inner: SduiTelemetryPort,
    private val clock: SduiClockPort,
    private val capacityPerMinute: Int = 60,
    private val dedupeWindowMs: Long = 5_000,
) : SduiTelemetryPort {

    init {
        require(capacityPerMinute > 0) { "capacityPerMinute must be positive (was $capacityPerMinute)" }
        require(dedupeWindowMs >= 0) { "dedupeWindowMs must not be negative (was $dedupeWindowMs)" }
    }

    private val channel = Channel<SduiDiagnosticEvent>(
        capacity = capacityPerMinute.coerceAtLeast(MIN_CHANNEL_CAPACITY),
    )
    private val mutex = Mutex()
    private var tokens: Double = 0.0
    private var lastRefillMs: Long = -1L
    private var emittedCount: Long = 0L
    private var droppedCount: Long = 0L
    private var dedupedCount: Long = 0L
    private val lastSeen = HashMap<String, Long>()

    /**
     * Enqueues [event] for the drain path; never blocks, never suspends, never throws. Events
     * beyond the channel capacity are dropped silently (see the class KDoc).
     */
    override fun emit(event: SduiDiagnosticEvent) {
        channel.trySend(event)
    }

    /**
     * Starts the background pump: consumes the channel forever (until [scope] is cancelled),
     * applying the token bucket and dedupe and forwarding survivors to [inner]. Returns the
     * pump [Job] for structured cancellation. Events emitted before the pump starts (or while
     * it is suspended) are buffered by the channel.
     */
    fun launchPump(scope: CoroutineScope): Job = scope.launch {
        for (event in channel) {
            processEvent(event)
        }
    }

    /**
     * Drains every currently-buffered event through the same token-bucket + dedupe logic the
     * pump runs and returns whether at least one event was processed. For tests and collectors
     * without a scope; never suspends waiting for the next event (a non-blocking `tryReceive`
     * loop) and safe alongside a running pump — all drain paths are serialized by [mutex].
     */
    suspend fun pumpOnce(): Boolean {
        var processed = false
        while (true) {
            val event = channel.tryReceive().getOrNull() ?: break
            processEvent(event)
            processed = true
        }
        return processed
    }

    /**
     * Drains every buffered event through the rate limiter (the same logic the pump runs) and
     * returns the counters. Suspend because both the drain and the counter snapshot are
     * mutex-serialized; the diagnostics collector calls this from its own suspending snapshot
     * path.
     */
    suspend fun stats(): SduiTelemetryStats {
        pumpOnce()
        return mutex.withLock {
            SduiTelemetryStats(emitted = emittedCount, dropped = droppedCount, deduped = dedupedCount)
        }
    }

    // ------------------------------------------------------------------ private helpers

    /**
     * One drain-path event: refill the bucket, dedupe, budget-check, then forward to [inner]
     * with the mutex released (the inner port call may be arbitrarily slow and must never run
     * under the lock). Deduped and rate-dropped events cost no token and never reach [inner];
     * a throwing inner sink is swallowed so the pump survives (cancellation still propagates).
     */
    private suspend fun processEvent(event: SduiDiagnosticEvent) {
        val now = clock.nowMs()
        val key = "${event.type}|${event.screenId}|${event.message}"
        // `return@withLock` only exits the lambda — the withLock call's Boolean RESULT gates
        // delivery. Never rely on the label to skip code after the locked section.
        val deliver: Boolean = mutex.withLock {
            refillLocked(now)
            val seenAt = lastSeen[key]
            if (seenAt != null && now - seenAt < dedupeWindowMs) {
                dedupedCount++
                return@withLock false
            }
            if (tokens < 1.0) {
                droppedCount++
                return@withLock false
            }
            tokens -= 1.0
            lastSeen[key] = now
            pruneLastSeenLocked(now)
            true
        }
        if (!deliver) return
        val delivered = try {
            inner.emit(event)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            false // the inner sink is broken, not the pipeline: keep draining
        }
        mutex.withLock {
            if (delivered) emittedCount++
        }
    }

    /**
     * Continuous refill at `capacityPerMinute / 60_000` tokens per elapsed millisecond since
     * the last refill; the first processed event initializes the bucket full. Backwards clock
     * movement never adds tokens.
     */
    private fun refillLocked(now: Long) {
        if (lastRefillMs < 0L) {
            tokens = capacityPerMinute.toDouble()
            lastRefillMs = now
            return
        }
        val elapsedMs = now - lastRefillMs
        if (elapsedMs <= 0L) return
        val refill = elapsedMs * capacityPerMinute / MS_PER_MINUTE
        tokens = minOf(capacityPerMinute.toDouble(), tokens + refill)
        lastRefillMs = now
    }

    /** Prunes expired dedupe keys once the map outgrows [LAST_SEEN_CAPACITY]. */
    private fun pruneLastSeenLocked(now: Long) {
        if (lastSeen.size <= LAST_SEEN_CAPACITY) return
        val iterator = lastSeen.entries.iterator()
        while (iterator.hasNext()) {
            if (now - iterator.next().value >= dedupeWindowMs) iterator.remove()
        }
    }

    private companion object {
        const val MS_PER_MINUTE: Double = 60_000.0
        const val MIN_CHANNEL_CAPACITY: Int = 16
        const val LAST_SEEN_CAPACITY: Int = 256
    }
}
