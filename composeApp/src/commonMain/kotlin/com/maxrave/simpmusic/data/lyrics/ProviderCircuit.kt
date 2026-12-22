package com.maxrave.simpmusic.data.lyrics

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.TimeSource

/**
 * Per-host failure cooldown for lyric providers: exponential backoff on
 * failures, `Retry-After` honoured on 429s (capped), reset on success.
 * In-memory only — a process restart simply re-asks every host, which is
 * the right failure mode for a best-effort lyrics lookup.
 *
 * Cooldown expiry is half-open: exactly one probe request is admitted per
 * [PROBE_WINDOW_MS] window, and every concurrent lookup is refused until that
 * probe reports back (or its window lapses) — so the moment a dead host's
 * cooldown ends, the whole race window is not spent stampeding it again. A
 * host that never cooled down is never gated: healthy hosts answer everyone.
 */
internal class ProviderCircuit(
    private val nowMs: () -> Long = ::monotonicNowMs,
) {
    private val mutex = Mutex()
    private val coolingUntilMs = mutableMapOf<String, Long>()
    private val failures = mutableMapOf<String, Int>()

    /** Hosts with a half-open probe out, and when that probe lapses on its own. */
    private val probeOpenUntilMs = mutableMapOf<String, Long>()

    suspend fun isCoolingDown(host: String): Boolean =
        mutex.withLock {
            val until = coolingUntilMs[host] ?: return@withLock false
            if (until > nowMs()) return@withLock true
            // Cooldown just expired: admit one probe per window, refuse the herd.
            if ((probeOpenUntilMs[host] ?: 0L) > nowMs()) return@withLock true
            probeOpenUntilMs[host] = nowMs() + PROBE_WINDOW_MS
            false
        }

    suspend fun recordFailure(
        host: String,
        retryAfterMs: Long? = null,
    ) {
        mutex.withLock {
            probeOpenUntilMs.remove(host)
            val count = (failures[host] ?: 0) + 1
            failures[host] = count
            val backoff =
                retryAfterMs?.coerceIn(0L, MAX_COOLDOWN_MS)
                    ?: exponentialBackoff(count)
            coolingUntilMs[host] = nowMs() + backoff
        }
    }

    suspend fun recordSuccess(host: String) {
        mutex.withLock {
            failures.remove(host)
            coolingUntilMs.remove(host)
            probeOpenUntilMs.remove(host)
        }
    }

    private fun exponentialBackoff(failures: Int): Long {
        var backoff = BASE_COOLDOWN_MS
        repeat((failures - 1).coerceIn(0, 10)) { backoff = minOf(backoff * 2, MAX_COOLDOWN_MS) }
        return backoff
    }

    companion object {
        const val BASE_COOLDOWN_MS = 30_000L
        const val MAX_COOLDOWN_MS = 600_000L

        /**
         * Longer than a request may take (call deadline is 6 s), so a probe
         * whose caller dies without reporting cannot wedge its host shut.
         */
        const val PROBE_WINDOW_MS = 10_000L
    }
}

private val circuitStartMark = TimeSource.Monotonic.markNow()

private fun monotonicNowMs(): Long = (TimeSource.Monotonic.markNow() - circuitStartMark).inWholeMilliseconds