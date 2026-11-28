package com.streamify.amazon.catalog

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AmazonSessionAndGovernanceTest {

    @Test
    fun circuitBreakerTripsImmediatelyOn429AndRecovers() = runTest {
        var now = 1000L
        val breaker = CircuitBreaker(failureThreshold = 3, baseCooldownMs = 15_000L, nowMs = { now })

        assertTrue(breaker.canExecute("US"))
        breaker.recordFailure("US", statusCode = 429)
        assertFalse(breaker.canExecute("US"))

        assertFailsWith<RateLimitedException> {
            breaker.execute("US") { "ok" }
        }

        now += 31_000L
        assertEquals(CircuitState.HALF_OPEN, breaker.getState("US").circuit)
        breaker.recordSuccess("US")
        assertEquals(CircuitState.CLOSED, breaker.getState("US").circuit)
    }

    @Test
    fun sessionManagerCoalescesParallelBootstrapsAndBuildsHeaders() = runTest {
        var calls = 0
        val engine = MockEngine { _ ->
            calls++
            respond(
                content = """
                    {
                      "sessionId": "111-2222222-3333333",
                      "deviceId": "dev-1",
                      "deviceType": "A16ZV8BU3SN1N3",
                      "marketplaceId": "ATVPDKIKX0DER",
                      "musicTerritory": "US",
                      "csrf": { "token": "csrf-tok", "rnd": "rnd1", "ts": "ts1" }
                    }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = headersOf(
                    HttpHeaders.ContentType to listOf("application/json"),
                    HttpHeaders.SetCookie to listOf("session-id=abc; Path=/")
                )
            )
        }
        val manager = AmazonSessionManager(HttpClient(engine))

        val sessions = (1..5).map { async { manager.getSession("US") } }.awaitAll()
        assertEquals(1, calls)
        assertTrue(sessions.all { it.sessionId == "111-2222222-3333333" })

        val headers = manager.buildHeaders(sessions.first(), targetAction = "com.amazon.test.Search")
        assertEquals("amz-1.0", headers["Content-Encoding"])
        assertEquals("com.amazon.test.Search", headers["X-Amz-Target"])
        assertEquals("csrf-tok", headers["csrf-token"])
    }
}
