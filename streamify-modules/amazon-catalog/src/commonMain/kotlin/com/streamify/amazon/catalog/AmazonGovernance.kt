package com.streamify.amazon.catalog

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Clock
import kotlinx.serialization.Serializable
import kotlin.math.min
import kotlin.math.roundToLong

@Serializable
enum class CircuitState {
    CLOSED,
    OPEN,
    HALF_OPEN
}

class RateLimitedException(
    message: String = "Upstream rate limited (HTTP 429)",
    val retryAfterMs: Long = 5_000L,
    val statusCode: Int = 429
) : Exception(message)

class HttpStatusException(
    val statusCode: Int,
    message: String
) : Exception(message)

data class TerritoryCircuitSnapshot(
    var circuit: CircuitState = CircuitState.CLOSED,
    var failures: Int = 0,
    var lastFailureTimeMs: Long = 0L,
    var cooldownMs: Long = 15_000L
)

/**
 * Per-territory Circuit Breaker (1:1 port of `governance.mjs`).
 */
class CircuitBreaker(
    private val failureThreshold: Int = 3,
    private val baseCooldownMs: Long = 15_000L,
    private val maxCooldownMs: Long = 120_000L,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() }
) {
    private val mutex = Mutex()
    private val territoryStates = mutableMapOf<String, TerritoryCircuitSnapshot>()

    private fun getOrCreateState(territory: String): TerritoryCircuitSnapshot {
        val terr = territory.uppercase()
        val state = territoryStates.getOrPut(terr) {
            TerritoryCircuitSnapshot(cooldownMs = baseCooldownMs)
        }
        if (state.circuit == CircuitState.OPEN) {
            val elapsed = nowMs() - state.lastFailureTimeMs
            if (elapsed >= state.cooldownMs) {
                state.circuit = CircuitState.HALF_OPEN
            }
        }
        return state
    }

    suspend fun getState(territory: String = "US"): TerritoryCircuitSnapshot = mutex.withLock {
        getOrCreateState(territory).copy()
    }

    suspend fun canExecute(territory: String = "US"): Boolean = mutex.withLock {
        getOrCreateState(territory).circuit != CircuitState.OPEN
    }

    suspend fun recordSuccess(territory: String = "US") = mutex.withLock {
        val state = getOrCreateState(territory)
        state.circuit = CircuitState.CLOSED
        state.failures = 0
        state.cooldownMs = baseCooldownMs
    }

    suspend fun recordFailure(territory: String = "US", statusCode: Int = 500) = mutex.withLock {
        val state = getOrCreateState(territory)
        state.failures += 1
        state.lastFailureTimeMs = nowMs()

        if (statusCode == 429) {
            state.circuit = CircuitState.OPEN
            state.cooldownMs = min(maxCooldownMs, state.cooldownMs * 2L)
        } else if (state.failures >= failureThreshold) {
            state.circuit = CircuitState.OPEN
            state.cooldownMs = min(maxCooldownMs, (state.cooldownMs * 1.5).roundToLong())
        }
    }

    suspend fun <T> execute(territory: String, block: suspend () -> T): T {
        val (allowed, remainingMs) = mutex.withLock {
            val state = getOrCreateState(territory)
            val isAllowed = state.circuit != CircuitState.OPEN
            val remaining = if (isAllowed) 0L else maxOf(0L, state.cooldownMs - (nowMs() - state.lastFailureTimeMs))
            isAllowed to remaining
        }

        if (!allowed) {
            throw RateLimitedException(
                message = "Circuit breaker OPEN for region $territory. Retry in ${(remainingMs / 1000.0).roundToLong()}s",
                retryAfterMs = remainingMs
            )
        }

        return try {
            val result = block()
            recordSuccess(territory)
            result
        } catch (err: Throwable) {
            val status = when (err) {
                is RateLimitedException -> err.statusCode
                is HttpStatusException -> err.statusCode
                else -> if (err.message?.contains("429") == true) 429 else 500
            }
            recordFailure(territory, status)
            throw err
        }
    }
}

/**
 * Non-blocking per-territory rate pacer (1:1 port of `governance.mjs`).
 */
class RatePacer(
    private val minIntervalMs: Long = 150L,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() }
) {
    private val mutex = Mutex()
    private val lastRequestTimes = mutableMapOf<String, Long>()

    suspend fun pace(territory: String = "US") {
        val terr = territory.uppercase()
        val waitMs = mutex.withLock {
            val last = lastRequestTimes[terr] ?: 0L
            val elapsed = nowMs() - last
            if (elapsed < minIntervalMs) minIntervalMs - elapsed else 0L
        }
        if (waitMs > 0L) {
            delay(waitMs)
        }
        mutex.withLock {
            lastRequestTimes[terr] = nowMs()
        }
    }
}
