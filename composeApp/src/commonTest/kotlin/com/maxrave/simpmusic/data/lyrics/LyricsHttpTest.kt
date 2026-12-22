package com.maxrave.simpmusic.data.lyrics

import com.streamify.testing.MockKtorClientFactory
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
}