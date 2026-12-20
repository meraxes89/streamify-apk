package com.maxrave.media3.video

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals

class SingleFlightVideoResolverTest {
    @Test
    fun coalescesConcurrentRequestsAndHonorsExpiryMarginAndInvalidate() =
        runBlocking {
            var nowMs = 1_000L
            val fetchCount = AtomicInteger(0)
            val gate = CompletableDeferred<Unit>()
            val resolver =
                SingleFlightVideoResolver(
                    parentScope = this,
                    elapsedRealtimeMs = { nowMs },
                    expiryMarginMs = 300_000L,
                    fetcher = { key ->
                        val n = fetchCount.incrementAndGet()
                        gate.await()
                        ResolvedVideoStream(
                            url = "https://example.com/${key.assetId}_$n.mp4",
                            itag = 137,
                            durationMs = 200_000L,
                            expiresAtElapsedMs = nowMs + 1_000_000L,
                        )
                    },
                )
            val key = VideoStreamCacheKey(assetId = "AySMGpXQ1Mo")

            // Two overlapping callers must coalesce onto a single upstream extraction.
            val first = async { resolver.resolve(key).getOrThrow() }
            val second = async { resolver.resolve(key).getOrThrow() }
            gate.complete(Unit)
            assertEquals("https://example.com/AySMGpXQ1Mo_1.mp4", first.await()?.url)
            assertEquals("https://example.com/AySMGpXQ1Mo_1.mp4", second.await()?.url)
            assertEquals(1, fetchCount.get())

            // Inside TTL margin: served from cache.
            nowMs = 600_000L
            assertEquals("https://example.com/AySMGpXQ1Mo_1.mp4", resolver.resolve(key).getOrThrow()?.url)
            assertEquals(1, fetchCount.get())

            // Past expiry margin (1_001_000 - 300_000 = 701_000): refetches once.
            nowMs = 701_000L
            assertEquals("https://example.com/AySMGpXQ1Mo_2.mp4", resolver.resolve(key).getOrThrow()?.url)
            assertEquals(2, fetchCount.get())

            // Explicit invalidate (403/410 self-heal) forces a fresh extraction.
            resolver.invalidate(key)
            assertEquals("https://example.com/AySMGpXQ1Mo_3.mp4", resolver.resolve(key).getOrThrow()?.url)
            assertEquals(3, fetchCount.get())
        }
}