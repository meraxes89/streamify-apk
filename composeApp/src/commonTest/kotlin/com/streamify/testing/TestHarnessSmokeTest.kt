package com.streamify.testing

import com.streamify.brain.api.OutputRoute
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Smoke tests for the shared deterministic harness (#615) — one suite per
 * harness piece, all pure commonTest: no Thread.sleep, no real network, no
 * wall-clock dependency. Runs under both `:composeApp:jvmTest` (desktop lane)
 * and `:composeApp:testDebugUnitTest` (Android lane).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TestHarnessSmokeTest {
    // ── TestClock / FakeTimeProvider ──────────────────────────────────────────

    @Test
    fun testClockAdvancesWallAndMonotonicIndependently() {
        val clock = TestClock()
        val startWall = clock.nowEpochMs()
        val startMono = clock.monotonicNowMs()

        clock.advanceWallBy(90_000L)
        assertEquals(startWall + 90_000L, clock.nowEpochMs())
        assertEquals(startMono, clock.monotonicNowMs(), "wall advance must not move the monotonic counter")

        clock.advanceMonotonicBy(10_000L)
        assertEquals(startMono + 10_000L, clock.monotonicNowMs())
        assertEquals(startWall + 90_000L, clock.nowEpochMs(), "monotonic advance must not move the wall counter")
    }

    @Test
    fun testClockLocalFieldsFollowTheInjectedZone() {
        // Fixed epoch 2026-06-01T00:00:00Z is a Monday in every zone; UTC fields are hour 0.
        val utc = TestClock()
        assertEquals(0, utc.localHourOfDay())
        assertEquals(1, utc.localDayOfWeek(), "2026-06-01 is a Monday (ISO day 1)")

        utc.setLocalHourForTest(23)
        assertEquals(23, utc.localHourOfDay())
    }

    @Test
    fun testClockDrivesBrainClockContract() {
        val clock = TestClock()
        clock.setOutputRouteForTest(OutputRoute.PHONE_SPEAKER)
        assertEquals("US", clock.regionCode())
        assertEquals(OutputRoute.PHONE_SPEAKER, clock.outputRoute())
        clock.advanceBothBy(TestClock.HOUR_MS)
        assertEquals(1, clock.localHourOfDay(), "both counters advanced by one hour")
    }

    @Test
    fun fakeTimeProviderInjectsDeterministicLambdas() {
        val provider = FakeTimeProvider()
        val beforeWall = provider.nowMs()
        val beforeMono = provider.monotonicMs()

        provider.advanceBy(5_000L)
        assertEquals(beforeWall + 5_000L, provider.nowMs())
        assertEquals(beforeMono + 5_000L, provider.monotonicMs())
        assertNotEquals(provider.nowMs(), provider.monotonicMs(), "counters stay distinguishable")
    }

    // ── TestDispatchers / MainDispatcherRule ──────────────────────────────────

    @Test
    fun mainDispatcherRuleInstallsAndRestoresMain() {
        val rule = MainDispatcherRule()
        rule.setUp()
        try {
            // Share the rule's scheduler with runTest so Main-dispatched work
            // advances on the same virtual clock as the test body.
            runTest(rule.scheduler) {
                var executed = false
                val job = launch(Dispatchers.Main) { executed = true }
                assertFalse(executed, "StandardTestDispatcher must defer Main work")
                advanceUntilIdle()
                assertTrue(executed, "advanceUntilIdle must run Main-dispatched coroutines")
                job.cancel()
            }
        } finally {
            rule.tearDown()
        }
    }

    // ── MockKtorClientFactory ─────────────────────────────────────────────────

    @Test
    fun mockKtorRoutesMatchCaptureRequestsAndFailLoudlyOnUnknownRoutes() = runTest {
        val factory =
            MockKtorClientFactory()
                .route(
                    method = HttpMethod.Get,
                    host = "api.test",
                    pathPrefix = "/v1/lyrics",
                    body = """{"lines":[]}""",
                )
                .routeJson(
                    method = HttpMethod.Post,
                    host = "api.test",
                    pathPrefix = "/v1/contribute",
                    element = buildJsonObject { put("accepted", true) },
                )
        val client = factory.buildClient()

        val lyrics = client.get("https://api.test/v1/lyrics/taylor-22")
        assertEquals(HttpStatusCode.OK, lyrics.status)
        client.close()

        assertEquals(1, factory.requests.size)
        assertEquals(HttpMethod.Get, factory.requests.single().method)
        assertEquals("api.test", factory.requests.single().url.host)
        assertTrue(factory.requests.single().url.encodedPath.startsWith("/v1/lyrics"))

        // Unknown route must fail loudly, not hang or return a default.
        val client2 = factory.buildClient()
        val unmatched = runCatching { client2.get("https://api.test/v9/unknown") }
        assertTrue(unmatched.isFailure, "unmatched request must error, naming the URL")
        assertTrue("api.test" in (unmatched.exceptionOrNull()?.message ?: ""))
        client2.close()
    }

    @Test
    fun mockKtorCapturesPostBodiesAndDecodesFixtures() = runTest {
        val fixtureText = """{"ok":true,"count":2}"""
        val factory =
            MockKtorClientFactory()
                .route(method = HttpMethod.Post, pathPrefix = "/v1/contribute", body = fixtureText)
        val client = factory.buildClient()

        val response = client.post("https://api.test/v1/contribute") {
            setBody("""{"track":"vid1"}""")
        }
        client.close()

        assertEquals(HttpStatusCode.OK, response.status)
        val captured = factory.requests.single()
        assertEquals("""{"track":"vid1"}""", captured.bodyText, "request body must be captured")

        val parsed = MockKtorClientFactory.fixtureJson(fixtureText)
        assertEquals(JsonPrimitive(true), parsed["ok"])
        assertEquals(JsonPrimitive(2), parsed["count"])
    }

    // ── FakeSettingsStore / FakePreferences ────────────────────────────────────

    @Test
    fun fakeSettingsStoreRoundTripsEveryTypedShape() {
        val store = FakeSettingsStore()

        // Untagged typed writers first, then the tagged put — lastWriterTag
        // mirrors the most recent write, so it must be read right after it.
        store.putInt("crossfade", 12)
        store.putBoolean("normalize", true)
        store.putFloat("pitch", 1.25f)
        store.putLong("lastSync", 1_780_272_000_000L)
        store.put("theme", "dark", writerTag = "settings-vm")

        assertEquals("dark", store.string("theme"))
        assertEquals(12, store.int("crossfade"))
        assertTrue(store.boolean("normalize"))
        assertEquals(1.25f, store.float("pitch"), 0.0001f)
        assertEquals(1_780_272_000_000L, store.long("lastSync"))
        assertEquals("settings-vm", store.lastWriterTag.value)
        assertEquals(5, store.size)

        // Defaults + deletion mirror the DataStore codecs.
        assertEquals("fallback", store.string("missing", "fallback"))
        assertEquals(7, store.int("missing", 7))
        assertFalse(store.boolean("missing"))
        store.remove("theme")
        assertNull(store.raw("theme"))
        store.clear()
        assertEquals(0, store.size)
    }

    @Test
    fun fakeSettingsStoreStateFlowEmitsUpdates() = runTest {
        val store = FakeSettingsStore()
        val seen = mutableListOf<Map<String, String>>()
        val job = launch { store.state.collect { seen += it } }
        advanceUntilIdle() // collector subscribes; replays the initial empty snapshot

        store.put("a", "1")
        store.put("b", "2")
        advanceUntilIdle() // collector resumes with the conflated latest state

        assertTrue(seen.isNotEmpty())
        assertEquals(0, seen.first().size, "initial empty snapshot must be the first emission")
        assertEquals(mapOf("a" to "1", "b" to "2"), seen.last())
        job.cancel()
    }

    // ── FakePlaybackPort / FakeQueueController ────────────────────────────────

    @Test
    fun fakePlaybackPortRecordsPauseResumeAndDrivesSduiSummary() = runTest {
        val port = FakePlaybackPort(initialPlaying = true)

        assertTrue(port.isPlaying())
        port.pause()
        assertFalse(port.isPlaying())
        port.resume()
        assertTrue(port.isPlaying())
        assertEquals(listOf("pause", "resume"), port.callLog)
        assertEquals(1, port.pauseCalls)
        assertEquals(1, port.resumeCalls)

        port.updateSummary(activeMediaId = "vid_9", activeCollectionId = "coll_1", isPlaying = true)
        val summary = port.summary.value
        assertEquals("vid_9", summary.activeMediaId)
        assertEquals("coll_1", summary.activeCollectionId)
        assertTrue(summary.isPlaying)
    }

    @Test
    fun fakeQueueControllerModelsPlayNextAddAndSkip() {
        val queue = FakeQueueController()
        queue.playAll(listOf("a", "b", "c"), startIndex = 0)
        assertEquals("a", queue.currentId)

        queue.playNext("x") // → a, x, b, c
        assertEquals(listOf("a", "x", "b", "c"), queue.queue)
        queue.add("d") // → a, x, b, c, d
        assertEquals(5, queue.queue.size)

        queue.skipToNext()
        assertEquals("x", queue.currentId, "skip must land on the play-next insert")
        queue.skipToNext()
        queue.skipToNext()
        queue.skipToNext()
        assertEquals("d", queue.currentId, "skip clamps at the queue tail")

        assertEquals(
            listOf("play:0:order", "playNext:x", "add:d"),
            queue.operations.take(3),
        )
    }
}
