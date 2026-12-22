package com.maxrave.media3.video

import com.maxrave.domain.mediaservice.version.ResolvedVideoManifest
import com.maxrave.domain.mediaservice.version.VideoCodec
import com.maxrave.domain.mediaservice.version.VideoResolveException
import com.maxrave.domain.mediaservice.version.VideoResolveFailureKind
import com.maxrave.domain.mediaservice.version.VideoVariant
import com.maxrave.domain.mediaservice.version.parseExpiresAtEpochSec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SingleFlightVideoResolverTest {
    private fun manifest(
        assetId: String,
        clientProfile: String,
        expiresAtEpochSec: Long,
        durationMs: Long? = 215_000L,
    ): ResolvedVideoManifest =
        ResolvedVideoManifest(
            assetId = assetId,
            variants =
                listOf(
                    VideoVariant(
                        itag = 137,
                        url = "https://example.googlevideo.com/videoplayback?expire=$expiresAtEpochSec",
                        mimeType = "video/mp4",
                        codecFamily = VideoCodec.H264,
                        width = 1920,
                        height = 1080,
                        fps = 30,
                        bitrateBps = 2_500_000,
                    ),
                ),
            durationMs = durationMs,
            clientProfile = clientProfile,
            expiresAtEpochSec = expiresAtEpochSec,
            requestHeaders = mapOf("User-Agent" to "TestClient/$clientProfile"),
        )

    @Test
    fun coalescesConcurrentRequestsAndHonorsInMemoryExpiryWithZeroProbes() =
        runBlocking {
            var nowSec = 1_700_000_000L
            val fetchCount = AtomicInteger(0)
            val gate = CompletableDeferred<Unit>()
            val resolver =
                SingleFlightVideoResolver(
                    parentScope = this,
                    nowEpochSec = { nowSec },
                    expiryMarginSec = 120L,
                    fetcher = { req ->
                        val n = fetchCount.incrementAndGet()
                        gate.await()
                        manifest(
                            assetId = req.assetId,
                            clientProfile = "CLIENT_$n",
                            expiresAtEpochSec = nowSec + 1_000L,
                        )
                    },
                )

            // Two overlapping callers coalesce onto one upstream extraction.
            val first = async { resolver.resolve("AySMGpXQ1Mo").getOrThrow() }
            val second = async { resolver.resolve("AySMGpXQ1Mo").getOrThrow() }
            gate.complete(Unit)
            val resolvedFirst = first.await()
            val resolvedSecond = second.await()
            assertEquals("CLIENT_1", resolvedFirst?.clientProfile)
            assertEquals("CLIENT_1", resolvedSecond?.clientProfile)
            // durationMs is populated immediately from the manifest (before STATE_READY).
            assertEquals(215_000L, resolvedFirst?.durationMs)
            assertEquals(1, fetchCount.get())

            // Inside expiry margin: 0 extra probes / fetches.
            nowSec += 879L
            assertEquals("CLIENT_1", resolver.resolve("AySMGpXQ1Mo").getOrThrow()?.clientProfile)
            assertEquals(1, fetchCount.get())

            // Past expiry margin (1_000 - 120 = 880): refetches once.
            nowSec += 1L
            assertEquals("CLIENT_2", resolver.resolve("AySMGpXQ1Mo").getOrThrow()?.clientProfile)
            assertEquals(2, fetchCount.get())
        }

    @Test
    fun rotatesClientsOn403UpToMaxThreeRefusedClients() =
        runBlocking {
            val seenRequests = mutableListOf<ManifestFetchRequest>()
            val resolver =
                SingleFlightVideoResolver(
                    parentScope = this,
                    nowEpochSec = { 1_700_000_000L },
                    fetcher = { req ->
                        seenRequests.add(req)
                        val client =
                            when {
                                "C1" !in req.skipClients -> "C1"
                                "C2" !in req.skipClients -> "C2"
                                else -> "C3"
                            }
                        if (client == "C1") {
                            throw VideoResolveException(
                                kind = VideoResolveFailureKind.REFUSED_OR_403,
                                message = "HTTP 403",
                                clientProfile = "C1",
                            )
                        }
                        manifest(req.assetId, clientProfile = client, expiresAtEpochSec = 1_700_003_600L)
                    },
                )

            // C1 refused during fetch -> rotates automatically to C2.
            val initial = resolver.resolve("track1").getOrThrow()
            assertEquals("C2", initial?.clientProfile)
            assertEquals(2, seenRequests.size)
            assertEquals(emptySet(), seenRequests[0].skipClients)
            assertEquals(setOf("C1"), seenRequests[1].skipClients)

            // Runtime 403 on C2 -> rotates to C3 (2nd refusal recorded; 3rd slot still open).
            assertTrue(resolver.invalidateAndRotate("track1", "C2"))
            val rotated = resolver.resolve("track1").getOrThrow()
            assertEquals("C3", rotated?.clientProfile)
            assertEquals(setOf("C1", "C2"), seenRequests.last().skipClients)

            // Runtime 403 on C3 -> max 3 refused clients reached, returns false.
            assertFalse(resolver.invalidateAndRotate("track1", "C3"))
        }

    @Test
    fun ageRestrictedEscalatesAndTransientNetworkDoesNotBurnRefusedSlot() =
        runBlocking {
            val requests = mutableListOf<ManifestFetchRequest>()
            val chain = ClientEscalationChain()
            val resolver =
                SingleFlightVideoResolver(
                    parentScope = this,
                    nowEpochSec = { 1_700_000_000L },
                    escalationChain = chain,
                    fetcher = { req ->
                        requests.add(req)
                        if (!req.ageRestricted) {
                            throw VideoResolveException(
                                kind = VideoResolveFailureKind.AGE_RESTRICTED,
                                message = "Age restricted",
                            )
                        }
                        manifest(req.assetId, clientProfile = "AGE_OK", expiresAtEpochSec = 1_700_003_600L)
                    },
                )

            val resolved = resolver.resolve("ageTrack").getOrThrow()
            assertEquals("AGE_OK", resolved?.clientProfile)
            assertEquals(2, requests.size)
            assertFalse(requests[0].ageRestricted)
            assertTrue(requests[1].ageRestricted)

            // Transient network error must not burn a refused-client slot.
            val canContinue =
                chain.handleFailure(
                    "netTrack",
                    VideoResolveException(
                        kind = VideoResolveFailureKind.TRANSIENT_NETWORK,
                        message = "Timeout",
                        clientProfile = "C1",
                    ),
                )
            assertFalse(canContinue)
            assertEquals(emptySet(), chain.skipClientsFor("netTrack"))
        }

    @Test
    fun parseExpiresAtEpochSecReadsQueryParamOrFallsBack() {
        val url = "https://rr1---sn.googlevideo.com/videoplayback?itag=137&expire=1700009999&clen=1234"
        assertEquals(1_700_009_999L, parseExpiresAtEpochSec(url, fallbackEpochSec = 1_000L))
        assertEquals(1_000L, parseExpiresAtEpochSec("https://example.com/no-expire.mp4", fallbackEpochSec = 1_000L))
    }

    @Test
    fun executesFetcherOnIoDispatcherOffCallerMainThread() {
        val fakeMain = Executors.newSingleThreadExecutor { r -> Thread(r, "fake-main") }
        val fakeIo = Executors.newSingleThreadExecutor { r -> Thread(r, "fake-io") }
        try {
            val mainDispatcher = fakeMain.asCoroutineDispatcher()
            val ioDispatcher = fakeIo.asCoroutineDispatcher()
            val callerScope = CoroutineScope(SupervisorJob() + mainDispatcher)
            val fetchThread = AtomicReference<String?>(null)
            val resolver =
                SingleFlightVideoResolver(
                    parentScope = callerScope,
                    nowEpochSec = { 1_700_000_000L },
                    ioDispatcher = ioDispatcher,
                    fetcher = { req ->
                        fetchThread.set(Thread.currentThread().name)
                        manifest(req.assetId, clientProfile = "IO_OK", expiresAtEpochSec = 1_700_003_600L)
                    },
                )

            val resolved =
                runBlocking(mainDispatcher) {
                    assertTrue(Thread.currentThread().name.startsWith("fake-main"), "Expected fake-main, got ${Thread.currentThread().name}")
                    resolver.resolve("offMainTrack").getOrThrow()
                }
            assertEquals("IO_OK", resolved?.clientProfile)
            assertTrue(fetchThread.get()?.startsWith("fake-io") == true, "Expected fake-io, got ${fetchThread.get()}")
        } finally {
            fakeMain.shutdownNow()
            fakeIo.shutdownNow()
        }
    }

    @Test
    fun retriesOnceWithAgeRestrictedWhenPlainFetchReturnsNull() =
        runBlocking {
            val seenAgeFlags = mutableListOf<Boolean>()
            val resolver =
                SingleFlightVideoResolver(
                    parentScope = this,
                    nowEpochSec = { 1_700_000_000L },
                    fetcher = { req ->
                        seenAgeFlags += req.ageRestricted
                        if (req.ageRestricted) {
                            manifest(req.assetId, clientProfile = "AGE_OK", expiresAtEpochSec = 1_700_003_600L)
                        } else {
                            null
                        }
                    },
                )

            val resolved = resolver.resolve("ageTrack").getOrThrow()
            assertEquals(listOf(false, true), seenAgeFlags)
            assertEquals("AGE_OK", resolved?.clientProfile)
        }

    @Test
    fun returnsNullAfterSingleAgeRestrictedRetryWhenBothReturnNull() =
        runBlocking {
            val seenAgeFlags = mutableListOf<Boolean>()
            val resolver =
                SingleFlightVideoResolver(
                    parentScope = this,
                    nowEpochSec = { 1_700_000_000L },
                    fetcher = { req ->
                        seenAgeFlags += req.ageRestricted
                        null
                    },
                )

            val resolved = resolver.resolve("missingTrack").getOrThrow()
            assertEquals(listOf(false, true), seenAgeFlags)
            assertEquals(null, resolved)
        }
}