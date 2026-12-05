/**
 * Diagnostics surface: cached-bundle statuses, telemetry counters, poisoned revisions and a
 * ring of recent events, assembled into one snapshot for the in-app diagnostics card.
 */
package com.streamify.sdui.core.diagnostics

import com.streamify.sdui.contract.SduiDiagnosticEvent
import com.streamify.sdui.core.bundle.HotBundleMemoryCache
import com.streamify.sdui.core.bundle.SduiBundleStore
import com.streamify.sdui.core.circuit.SduiCircuitBreaker
import com.streamify.sdui.core.ports.SduiTelemetryPort
import com.streamify.sdui.core.telemetry.RateLimitedSduiTelemetry
import com.streamify.sdui.core.telemetry.SduiTelemetryStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One cached bundle: screen, revision, revalidation ETag and fetch time.
 */
data class SduiBundleStatus(
    val screenId: String,
    val revision: Int,
    val etag: String?,
    val fetchedAtMs: Long,
)

/**
 * Point-in-time module diagnostics.
 *
 * @property moduleVersion sdui-core module version.
 * @property hotCacheEntries entries currently in the hot bundle cache.
 * @property cachedBundles cached bundle statuses in hot-cache LRU order (least recently used
 * first).
 * @property telemetryStats lifetime rate-limiter counters.
 * @property poisonedRevisions circuit-breaker keys at/above the failure threshold.
 * @property recentEvents most recent retained events, oldest first.
 */
data class SduiDiagnosticsSnapshot(
    val moduleVersion: String = "0.1.0",
    val hotCacheEntries: Int,
    val cachedBundles: List<SduiBundleStatus>,
    val telemetryStats: SduiTelemetryStats,
    val poisonedRevisions: List<String>,
    val recentEvents: List<SduiDiagnosticEvent>,
)

/**
 * Telemetry port plus snapshot assembler for the runtime wiring: every emission is forwarded
 * to the shared [RateLimitedSduiTelemetry] and buffered for the recent-events ring.
 *
 * Concurrency mirrors the rate limiter: [emit] delegates and `trySend`s into a bounded channel
 * — non-suspending and thread-safe on every target — while the ring is mutated only by the
 * drain paths ([startPump]'s coroutine, or [snapshot] itself when no pump runs) under
 * [mutex]. Events beyond the channel capacity are dropped silently (telemetry must never
 * stall its caller).
 *
 * Consumed by sdui-compose's SduiDiagnosticsCard: the snapshot feeds the card's status rows,
 * and its "Reset SDUI Cache" / "Reset Promos & Nudges" actions are wired by the host to the
 * bundle-cache reset (the persisted "sdui.bundle.*" blobs plus hot-cache eviction through the
 * [SduiBundleStore] wiring) and to the trigger engine's reset.
 */
class SduiDiagnosticsCollector(
    private val hotCache: HotBundleMemoryCache,
    private val bundleStore: SduiBundleStore,
    private val telemetry: RateLimitedSduiTelemetry,
    private val breaker: SduiCircuitBreaker,
    private val recentCapacity: Int = 50,
) : SduiTelemetryPort by telemetry {

    init {
        require(recentCapacity > 0) { "recentCapacity must be positive (was $recentCapacity)" }
    }

    private val pending = Channel<SduiDiagnosticEvent>(capacity = CHANNEL_CAPACITY)
    private val mutex = Mutex()
    private val ring = ArrayDeque<SduiDiagnosticEvent>()

    /** Rate-limited forwarding plus ring buffering (drained by the pump or by [snapshot]). */
    override fun emit(event: SduiDiagnosticEvent) {
        val scrubbed = scrubEvent(event)
        telemetry.emit(scrubbed)
        pending.trySend(scrubbed)
    }

    private fun scrubEvent(event: SduiDiagnosticEvent): SduiDiagnosticEvent {
        val scrubbedMessage = event.message?.let { scrubQueryTokens(it) }
        val scrubbedDetails = if (event.details.isEmpty()) {
            event.details
        } else {
            event.details.mapValues { (key, value) ->
                if (key.contains("subject", ignoreCase = true) || key.contains("token", ignoreCase = true)) {
                    "<redacted>"
                } else {
                    scrubQueryTokens(value)
                }
            }
        }
        return event.copy(message = scrubbedMessage, details = scrubbedDetails)
    }

    private fun scrubQueryTokens(text: String): String {
        val qIdx = text.indexOf('?')
        if (qIdx == -1) return text
        val endIdx = text.indexOfAny(charArrayOf(' ', '\n', '\r', '"', '\''), startIndex = qIdx)
        return if (endIdx == -1) {
            text.substring(0, qIdx + 1) + "<redacted>"
        } else {
            text.substring(0, qIdx + 1) + "<redacted>" + text.substring(endIdx)
        }
    }

    /**
     * Starts the background ring pump: consumes the channel forever (until [scope] is
     * cancelled), appending each event to the ring. Returns the pump [Job]. When no pump runs,
     * [snapshot] drains the channel itself.
     */
    fun startPump(scope: CoroutineScope): Job = scope.launch {
        for (event in pending) {
            appendToRing(event)
        }
    }

    /**
     * Drains buffered events into the ring, then assembles the snapshot from the hot cache,
     * the bundle store's cached documents, the telemetry counters and the circuit breaker.
     */
    suspend fun snapshot(): SduiDiagnosticsSnapshot {
        while (true) {
            val event = pending.tryReceive().getOrNull() ?: break
            appendToRing(event)
        }
        val bundles = bundleStore.cachedDocuments().map { (screenId, entry) ->
            SduiBundleStatus(
                screenId = screenId,
                revision = entry.revision,
                etag = entry.etag,
                fetchedAtMs = entry.fetchedAtMs,
            )
        }
        return SduiDiagnosticsSnapshot(
            moduleVersion = MODULE_VERSION,
            hotCacheEntries = hotCache.size(),
            cachedBundles = bundles,
            telemetryStats = telemetry.stats(),
            poisonedRevisions = breaker.poisonedRevisions(),
            recentEvents = mutex.withLock { ring.toList() },
        )
    }

    // ------------------------------------------------------------------ private helpers

    /** Appends one event, evicting the oldest when the ring is at [recentCapacity]. */
    private suspend fun appendToRing(event: SduiDiagnosticEvent) {
        mutex.withLock {
            if (ring.size >= recentCapacity) ring.removeFirst()
            ring.addLast(event)
        }
    }

    private companion object {
        const val MODULE_VERSION: String = "0.1.0"
        const val CHANNEL_CAPACITY: Int = 256
    }
}
