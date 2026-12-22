package com.maxrave.simpmusic.data.lyrics

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.TimeSource

/**
 * Per-host failure cooldown for lyric providers: exponential backoff on
 * failures, `Retry-After` honoured on 429s (capped), reset on success.
 * In-memory only — a process restart simply re-asks every host, which is
 * the right failure mode for a best-effort lyrics lookup.
 */
internal class ProviderCircuit(
    private val nowMs: () -> Long = ::monotonicNowMs,
) {
    private val mutex = Mutex()
    private val coolingUntilMs = mutableMapOf<String, Long>()
    private val failures = mutableMapOf<String, Int>()

    suspend fun isCoolingDown(host: String): Boolean = mutex.withLock { (coolingUntilMs[host] ?: 0L) > nowMs() }

    suspend fun recordFailure(
        host: String,
        retryAfterMs: Long? = null,
    ) {
        mutex.withLock {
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
    }
}

private val circuitStartMark = TimeSource.Monotonic.markNow()

private fun monotonicNowMs(): Long = (TimeSource.Monotonic.markNow() - circuitStartMark).inWholeMilliseconds