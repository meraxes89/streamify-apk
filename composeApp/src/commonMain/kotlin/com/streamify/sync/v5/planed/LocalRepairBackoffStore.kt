package com.streamify.sync.v5.planed

/**
 * Tracks per-track cooldowns and a global HTTP 429 circuit breaker for client-side
 * YouTube metadata fallback, preventing retry storms on deleted or private videos.
 */
class LocalRepairBackoffStore(
    private val maxEntries: Int = MAX_ENTRIES,
) {
    data class BackoffEntry(
        val attempts: Int,
        val nextEligibleEpochMs: Long,
    )

    private val entries = linkedMapOf<String, BackoffEntry>()
    private var circuitBreakerUntilMs: Long = 0L

    fun isCircuitOpen(nowMs: Long): Boolean = nowMs < circuitBreakerUntilMs

    fun tripCircuitBreaker(nowMs: Long, cooldownMs: Long = CIRCUIT_BREAKER_COOLDOWN_MS) {
        circuitBreakerUntilMs = maxOf(circuitBreakerUntilMs, nowMs + cooldownMs)
    }

    fun isEligible(trackId: String, nowMs: Long): Boolean {
        if (isCircuitOpen(nowMs)) return false
        val entry = entries[trackId] ?: return true
        return nowMs >= entry.nextEligibleEpochMs
    }

    fun recordFailure(trackId: String, nowMs: Long) {
        val nextAttempts = (entries[trackId]?.attempts ?: 0) + 1
        val delayMs = when {
            nextAttempts <= 1 -> ONE_HOUR_MS
            nextAttempts == 2 -> ONE_DAY_MS
            else -> SEVEN_DAYS_MS
        }
        if (entries.size >= maxEntries && trackId !in entries) {
            val oldest = entries.keys.firstOrNull()
            if (oldest != null) entries.remove(oldest)
        }
        entries[trackId] = BackoffEntry(
            attempts = nextAttempts,
            nextEligibleEpochMs = nowMs + delayMs,
        )
    }

    fun recordSuccess(trackId: String) {
        entries.remove(trackId)
    }

    fun getEntry(trackId: String): BackoffEntry? = entries[trackId]

    companion object {
        const val MAX_ENTRIES: Int = 1_000
        const val ONE_HOUR_MS: Long = 60L * 60L * 1000L
        const val ONE_DAY_MS: Long = 24L * ONE_HOUR_MS
        const val SEVEN_DAYS_MS: Long = 7L * ONE_DAY_MS
        const val CIRCUIT_BREAKER_COOLDOWN_MS: Long = 30L * 60L * 1000L
    }
}
