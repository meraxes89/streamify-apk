package com.streamify.amazon.catalog

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Error-resilience contracts for the amazon-catalog module (#625, S17):
 * session bootstrap failures never poison the in-flight cache (the next
 * caller retries), malformed bodies surface typed defaults or exceptions,
 * TTL expiry re-bootstraps, and the per-territory circuit breaker recovers
 * through half-open with a fake clock — no wall-clock waits anywhere.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AmazonCatalogResilienceTest {
    private fun bootstrapJson(
        sessionId: String = "s-1",
        deviceId: String = "dev-1",
    ): String = """{"sessionId":"$sessionId","deviceId":"$deviceId","musicTerritory":"US","csrf":{"token":"t","rnd":"r","ts":"1"}}"""

    /** Counts POSTs that reached the bootstrap endpoint, failing the first [failFirst] with [status]. */
    private class FlakyBootstrap(
        private val failFirst: Int,
        private val status: HttpStatusCode,
    ) {
        var calls = 0
            private set

        val engine =
            MockEngine { req ->
                calls++
                if (calls <= failFirst) {
                    respond("""{"message":"boom"}""", status, headersOf(HttpHeaders.ContentType, "application/json"))
                } else {
                    respond(
                        bootstrapJson(),
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            }
    }

    @Test
    fun failedBootstrapNeverPoisonsInFlightAndNextCallRetries() =
        runTest {
            val flaky = FlakyBootstrap(failFirst = 1, status = HttpStatusCode.ServiceUnavailable)
            val manager = AmazonSessionManager(HttpClient(flaky.engine))

            val first = assertFailsWith<HttpStatusException> { manager.getSession("US") }
            assertEquals(503, first.statusCode)
            assertEquals(1, flaky.calls)

            // The failed flight was cleaned up: the next caller retries instead of
            // awaiting a dead deferred forever.
            val session = manager.getSession("US")
            assertEquals(2, flaky.calls)
            assertEquals("s-1", session.sessionId)
            assertEquals("NA", session.region)
        }

    @Test
    fun concurrentBootstrapFailuresShareOneFlightAndOneRequest() =
        runTest {
            // Gate the single bootstrap POST so both callers arrive while it is
            // still in flight, then fail it once for both.
            val gate = CompletableDeferred<Unit>()
            var calls = 0
            val engine =
                MockEngine {
                    calls++
                    gate.await()
                    respond(
                        """{"message":"forbidden"}""",
                        HttpStatusCode.Forbidden,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            val manager = AmazonSessionManager(HttpClient(engine))

            val first = async { runCatching { manager.getSession("US") } }
            val second = async { runCatching { manager.getSession("us") } }
            advanceUntilIdle()
            gate.complete(Unit)

            assertTrue(first.await().isFailure)
            assertTrue(second.await().isFailure)
            // Both callers joined the single in-flight bootstrap; only one POST fired.
            assertEquals(1, calls)
        }

    @Test
    fun malformedBootstrapBodyFailsFast() =
        runTest {
            val engine =
                MockEngine { respond("<html>gateway error</html>", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/html")) }
            val manager = AmazonSessionManager(HttpClient(engine))

            assertFailsWith<SerializationException> { manager.getSession("GB") }
        }

    @Test
    fun sparseBootstrapBodyFallsBackToDocumentedDefaultsAndKeepsCookies() =
        runTest {
            val engine =
                MockEngine {
                    respond(
                        "{}",
                        HttpStatusCode.OK,
                        headersOf(
                            HttpHeaders.ContentType to listOf("application/json"),
                            HttpHeaders.SetCookie to
                                listOf(
                                    "ubid-main=123; Path=/; Domain=.amazon.com",
                                    "session-token=abc; HttpOnly",
                                ),
                        ),
                    )
                }
            val manager = AmazonSessionManager(HttpClient(engine))
            val session = manager.getSession("JP")

            assertEquals("111-1111111-1111111", session.sessionId)
            assertEquals("A16ZV8BU3SN1N3", session.deviceType)
            assertEquals("JP", session.musicTerritory)
            assertEquals("FE", session.region)
            assertEquals("ubid-main=123; session-token=abc", session.cookies)
            assertTrue(session.csrf == null)
        }

    @Test
    fun ttlExpiryAndInvalidationForceARebootstrap() =
        runTest {
            var now = 1_000L
            val flaky = FlakyBootstrap(failFirst = 0, status = HttpStatusCode.OK)
            val manager =
                AmazonSessionManager(
                    HttpClient(flaky.engine),
                    sessionTtlMs = 3_600_000L,
                    nowMs = { now },
                )

            manager.getSession("US")
            assertEquals(1, flaky.calls)

            // Inside the TTL: cached, no request.
            now += 3_599_999L
            manager.getSession("US")
            assertEquals(1, flaky.calls)

            // Past the TTL: a fresh bootstrap.
            now += 2L
            manager.getSession("US")
            assertEquals(2, flaky.calls)

            // Explicit invalidation also forces a bootstrap.
            manager.invalidateSession("US")
            manager.getSession("US")
            assertEquals(3, flaky.calls)
        }

    @Test
    fun circuitBreakerOpensAfterThresholdAndRecoversThroughHalfOpen() =
        runTest {
            var now = 0L
            val breaker =
                CircuitBreaker(
                    failureThreshold = 3,
                    baseCooldownMs = 1_000L,
                    maxCooldownMs = 120_000L,
                    nowMs = { now },
                )

            // Two failures stay below the threshold.
            breaker.recordFailure("US", statusCode = 500)
            breaker.recordFailure("US", statusCode = 502)
            assertTrue(breaker.canExecute("US"))
            assertEquals(2, breaker.getState("US").failures)

            // The third opens the circuit with a grown cooldown (×1.5).
            breaker.recordFailure("US", statusCode = 503)
            val open = breaker.getState("US")
            assertEquals(CircuitState.OPEN, open.circuit)
            assertEquals(1_500L, open.cooldownMs)
            assertFalse(breaker.canExecute("US"))

            // Execute() while OPEN fails fast with the remaining-time hint, no block call.
            var blockRan = false
            val rejected =
                assertFailsWith<RateLimitedException> {
                    breaker.execute("US") { blockRan = true }
                }
            assertFalse(blockRan)
            assertTrue(rejected.retryAfterMs > 0L)

            // Territories are isolated: GB never tripped.
            assertTrue(breaker.canExecute("GB"))

            // Past the cooldown the breaker half-opens and a success closes it.
            now += 1_501L
            assertTrue(breaker.canExecute("US"))
            assertEquals("ok", breaker.execute("US") { "ok" })
            val closed = breaker.getState("US")
            assertEquals(CircuitState.CLOSED, closed.circuit)
            assertEquals(0, closed.failures)
            assertEquals(1_000L, closed.cooldownMs)
        }

    @Test
    fun rateLimitFailuresEscalateCooldownGeometricallyUpToTheCap() =
        runTest {
            var now = 0L
            val breaker =
                CircuitBreaker(
                    failureThreshold = 3,
                    baseCooldownMs = 1_000L,
                    maxCooldownMs = 5_000L,
                    nowMs = { now },
                )

            breaker.recordFailure("US", statusCode = 429)
            assertEquals(2_000L, breaker.getState("US").cooldownMs)
            breaker.recordFailure("US", statusCode = 429)
            assertEquals(4_000L, breaker.getState("US").cooldownMs)
            breaker.recordFailure("US", statusCode = 429)
            // Capped at maxCooldownMs.
            assertEquals(5_000L, breaker.getState("US").cooldownMs)
        }

    @Test
    fun ratePacerSpreadsRequestsPerTerritoryOnVirtualTime() =
        runTest {
            var now = 1_000L
            val pacer =
                RatePacer(
                    minIntervalMs = 150L,
                    nowMs = { now },
                )

            // First request for a territory never waits.
            pacer.pace("US")
            assertEquals(0, currentTime)

            // Second request for the same territory waits out the interval (virtual delay).
            pacer.pace("US")
            assertEquals(150, currentTime)

            // A different territory is paced independently.
            pacer.pace("GB")
            assertEquals(150, currentTime)

            // Moving the fake clock past the interval removes the wait again.
            now += 150L
            pacer.pace("US")
            assertEquals(150, currentTime)
            pacer.pace("US")
            assertEquals(300, currentTime)
        }
}
