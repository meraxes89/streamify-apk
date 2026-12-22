package com.maxrave.simpmusic.data.lyrics

import com.streamify.testing.MockKtorClientFactory
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Pins the shared trust boundary: scheme, redirects, body cap, and 429 cooldown. */
class LyricsHttpTest {
    private fun http(
        factory: MockKtorClientFactory,
        follow: Boolean = false,
    ) = LyricsHttp(factory.buildClient { followRedirects = follow })

    @Test
    fun nonHttpsUrlsAreNeverRequested() =
        runTest {
            val factory = MockKtorClientFactory()
            assertNull(http(factory).get("http://example.test/plain"))
            assertEquals(0, factory.requests.size)
        }

    @Test
    fun bodiesPastTheCeilingAreRejected() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(host = "big.test", pathPrefix = "/", body = "x".repeat(LyricsHttp.MAX_BODY_BYTES + 1))
            assertNull(http(factory).get("https://big.test/huge"))
        }

    @Test
    fun redirectChainsAreCapped() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "loop.test",
                pathPrefix = "/loop",
                status = HttpStatusCode.Found,
                headers = headersOf(HttpHeaders.Location, "https://loop.test/loop"),
            )
            assertNull(http(factory).get("https://loop.test/loop"))
            assertEquals(LyricsHttp.MAX_REDIRECTS + 1, factory.requests.size)
        }

    @Test
    fun httpsRedirectsAreFollowedButDowngradesAreNot() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "a.test",
                pathPrefix = "/start",
                status = HttpStatusCode.Found,
                headers = headersOf(HttpHeaders.Location, "https://b.test/final"),
            )
            factory.route(host = "b.test", pathPrefix = "/final", body = "ok")
            assertEquals("ok", http(factory).get("https://a.test/start"))

            val downgrade = MockKtorClientFactory()
            downgrade.route(
                host = "a.test",
                pathPrefix = "/start",
                status = HttpStatusCode.Found,
                headers = headersOf(HttpHeaders.Location, "http://b.test/final"),
            )
            assertNull(http(downgrade).get("https://a.test/start"))
            assertEquals(1, downgrade.requests.size)
        }

    @Test
    fun a429CoolsTheHostDownForFollowingCalls() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "busy.test",
                pathPrefix = "/",
                status = HttpStatusCode.TooManyRequests,
                headers = headersOf(HttpHeaders.RetryAfter, "60"),
            )
            val lyricsHttp = http(factory)
            assertNull(lyricsHttp.get("https://busy.test/one"))
            assertNull(lyricsHttp.get("https://busy.test/two"))
            assertEquals(1, factory.requests.size)
        }

    @Test
    fun oversizedBodiesAreRefusedWithoutPoisoningTheHost() =
        runTest {
            val factory = MockKtorClientFactory()
            // Declared Content-Length past the cap: refused before reading.
            factory.handle(host = "big.test", pathPrefix = "/declared") {
                respond(
                    "x".repeat(LyricsHttp.MAX_BODY_BYTES + 1),
                    headers = headersOf(HttpHeaders.ContentLength, (LyricsHttp.MAX_BODY_BYTES + 1).toString()),
                )
            }
            // Nothing declared, streamed past the cap: the read is cancelled,
            // the response closed, the host not marked down.
            factory.handle(host = "big.test", pathPrefix = "/streamed") {
                respond("y".repeat(LyricsHttp.MAX_BODY_BYTES + 1))
            }
            factory.route(host = "big.test", pathPrefix = "/fine", body = "ok")

            val lyricsHttp = http(factory)
            assertNull(lyricsHttp.get("https://big.test/declared"))
            assertNull(lyricsHttp.get("https://big.test/streamed"))
            // A cap hit is not a host failure: the next bounded request runs.
            assertEquals("ok", lyricsHttp.get("https://big.test/fine"))
        }

    @Test
    fun callerHeadersRideSameHostRedirectsButCredentialsStopAtTheHostEdge() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "a.test",
                pathPrefix = "/start",
                status = HttpStatusCode.Found,
                headers = headersOf(HttpHeaders.Location, "https://a.test/final"),
            )
            factory.route(host = "a.test", pathPrefix = "/final", body = "same")
            factory.route(
                host = "b.test",
                pathPrefix = "/start",
                status = HttpStatusCode.Found,
                headers = headersOf(HttpHeaders.Location, "https://other.test/final"),
            )
            factory.route(host = "other.test", pathPrefix = "/final", body = "cross")

            val lyricsHttp = http(factory)
            val headers = mapOf("Authorization" to "Bearer token", "X-Custom" to "1")

            assertEquals("same", lyricsHttp.get("https://a.test/start", headers))
            assertEquals("Bearer token", factory.requests[1].headers["Authorization"])
            assertEquals("1", factory.requests[1].headers["X-Custom"])

            assertEquals("cross", lyricsHttp.get("https://b.test/start", headers))
            assertNull(factory.requests[3].headers["Authorization"])
            assertEquals("1", factory.requests[3].headers["X-Custom"])
        }

    @Test
    fun aHostlessUrlIsRefusedBeforeAnyRequestIsMade() =
        runTest {
            val factory = MockKtorClientFactory()
            // Empty authority, with or without a path behind it.
            assertNull(http(factory).get("https://"))
            assertNull(http(factory).get("https:///nowhere"))
            assertEquals(0, factory.requests.size)
        }

    @Test
    fun aBlankRedirectLocationAbortsTheChain() =
        runTest {
            val factory = MockKtorClientFactory()
            factory.route(
                host = "a.test",
                pathPrefix = "/start",
                status = HttpStatusCode.Found,
                headers = headersOf(HttpHeaders.Location, ""),
            )
            assertNull(http(factory).get("https://a.test/start"))
            assertEquals(1, factory.requests.size)
        }

    @Test
    fun a404DuringHalfOpenProbeClearsProbeWindow() =
        runTest {
            var now = 0L
            val circuit = ProviderCircuit(nowMs = { now })
            val factory = MockKtorClientFactory()
            factory.route(host = "probe.test", pathPrefix = "/fail", status = HttpStatusCode.InternalServerError)
            factory.route(host = "probe.test", pathPrefix = "/missing", status = HttpStatusCode.NotFound)
            factory.route(host = "probe.test", pathPrefix = "/ok", body = "ok")
            val lyricsHttp = LyricsHttp(factory.buildClient { followRedirects = false }, circuit)

            // Trip cooldown via 500.
            assertNull(lyricsHttp.get("https://probe.test/fail"))
            // Advance past the 30 s cooldown so the next request is a half-open probe.
            now += ProviderCircuit.BASE_COOLDOWN_MS + 1L
            // 404 proves the host is reachable and must clear the probe window.
            assertNull(lyricsHttp.get("https://probe.test/missing"))
            // Immediately after, a healthy request must not be blocked by the 10 s probe window.
            assertEquals("ok", lyricsHttp.get("https://probe.test/ok"))
            assertEquals(3, factory.requests.size)
        }

    @Test
    fun redirectLoopDoesNotResetCircuitCooldown() =
        runTest {
            var now = 0L
            val circuit = ProviderCircuit(nowMs = { now })
            val factory = MockKtorClientFactory()
            factory.route(host = "loop.test", pathPrefix = "/fail", status = HttpStatusCode.InternalServerError)
            factory.route(
                host = "loop.test",
                pathPrefix = "/bounce",
                status = HttpStatusCode.Found,
                headers = headersOf(HttpHeaders.Location, "https://loop.test/bounce"),
            )
            val lyricsHttp = LyricsHttp(factory.buildClient { followRedirects = false }, circuit)

            // Trip cooldown via 500.
            assertNull(lyricsHttp.get("https://loop.test/fail"))
            // Advance past cooldown so the probe is admitted.
            now += ProviderCircuit.BASE_COOLDOWN_MS + 1L
            // A redirect loop aborts without clearing the cooldown/probe.
            assertNull(lyricsHttp.get("https://loop.test/bounce"))
            // Immediately after, the host is still gated by its probe window.
            val before = factory.requests.size
            assertNull(lyricsHttp.get("https://loop.test/bounce"))
            assertEquals(before, factory.requests.size)
        }
}