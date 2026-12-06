package com.streamify.sync.v5

import com.streamify.sync.v5.planed.ClientMetadataFallbackResolver
import com.streamify.sync.v5.planed.FallbackResolveResult
import com.streamify.sync.v5.planed.InMemorySongCatalogStore
import com.streamify.sync.v5.planed.LocalRepairBackoffStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ClientMetadataFallbackTest {

    @Test
    fun enforcesMaxConcurrencyAndMaxBurstSize() = runBlocking {
        val store = InMemorySongCatalogStore()
        val backoff = LocalRepairBackoffStore()
        var now = 1_000_000L
        var active = 0
        var maxActive = 0

        val resolver = ClientMetadataFallbackResolver(
            store = store,
            backoffStore = backoff,
            nowMs = { now },
            pacingDelayMs = 0L,
            maxBurstSize = 25,
            maxConcurrency = 2,
            fetcher = { id ->
                active++
                maxActive = maxOf(maxActive, active)
                delay(5)
                active--
                FallbackResolveResult.Resolved(
                    trackId = id,
                    title = "Title $id",
                    artistName = "Artist $id",
                    authority = 10,
                )
            },
        )

        val ids = (1..60).map { "vid_$it" }
        val outcome = resolver.resolveMissingTracks(ids)

        assertEquals(25, outcome.attempted)
        assertEquals(25, outcome.succeeded)
        assertEquals(25, outcome.contributions.size)
        assertTrue(maxActive <= 2, "Expected max 2 concurrent fetches, got $maxActive")
        assertEquals("Title vid_1", store.getById("yt:vid_1")?.title)
    }

    @Test
    fun deletedVideosEnterSevenDayBackoffAfterThreeFailures() = runBlocking {
        val store = InMemorySongCatalogStore()
        val backoff = LocalRepairBackoffStore()
        var now = 10_000L

        val resolver = ClientMetadataFallbackResolver(
            store = store,
            backoffStore = backoff,
            nowMs = { now },
            pacingDelayMs = 0L,
            fetcher = { FallbackResolveResult.NotFound },
        )

        // Attempt 1 -> +1h backoff
        resolver.resolveMissingTracks(listOf("dead_vid"))
        assertFalse(backoff.isEligible("dead_vid", now + 1000L))
        now += LocalRepairBackoffStore.ONE_HOUR_MS + 1L

        // Attempt 2 -> +24h backoff
        resolver.resolveMissingTracks(listOf("dead_vid"))
        assertFalse(backoff.isEligible("dead_vid", now + LocalRepairBackoffStore.ONE_HOUR_MS))
        now += LocalRepairBackoffStore.ONE_DAY_MS + 1L

        // Attempt 3 -> +7d backoff
        resolver.resolveMissingTracks(listOf("dead_vid"))
        assertEquals(3, backoff.getEntry("dead_vid")?.attempts)
        assertFalse(backoff.isEligible("dead_vid", now + LocalRepairBackoffStore.ONE_DAY_MS))
        assertTrue(backoff.isEligible("dead_vid", now + LocalRepairBackoffStore.SEVEN_DAYS_MS + 1L))
    }

    @Test
    fun rateLimitTripsThirtyMinuteCircuitBreaker() = runBlocking {
        val store = InMemorySongCatalogStore()
        val backoff = LocalRepairBackoffStore()
        var now = 50_000L
        var calls = 0

        val resolver = ClientMetadataFallbackResolver(
            store = store,
            backoffStore = backoff,
            nowMs = { now },
            pacingDelayMs = 0L,
            maxConcurrency = 1,
            fetcher = {
                calls++
                FallbackResolveResult.RateLimited
            },
        )

        val first = resolver.resolveMissingTracks(listOf("a", "b", "c"))
        assertTrue(first.rateLimited)
        assertTrue(backoff.isCircuitOpen(now + 1000L))

        val callsBeforeBlocked = calls
        val blocked = resolver.resolveMissingTracks(listOf("d", "e"))
        assertTrue(blocked.rateLimited)
        assertEquals(0, blocked.attempted)
        assertEquals(callsBeforeBlocked, calls)

        now += LocalRepairBackoffStore.CIRCUIT_BREAKER_COOLDOWN_MS + 1L
        assertFalse(backoff.isCircuitOpen(now))
    }
}
