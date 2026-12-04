/**
 * Tests for [SduiBundleStore] and [SduiPreloader]: two-lane delivery (transport/5xx failover,
 * 4xx pinned to the primary lane), ETag revalidation (304 refresh), envelope and document
 * decode failures, verifier rejection (nothing persisted), cachedDocument (hot-cache
 * preference and the decode-only disk path), cold-boot warming (good, corrupt, missing and
 * sha-tampered blobs) and warmRefresh outcomes with their telemetry.
 */
package com.streamify.sdui.core.bundle

import com.streamify.sdui.contract.SduiContractJson
import com.streamify.sdui.contract.SduiDiagnosticEventType
import com.streamify.sdui.contract.SduiDiagnosticSeverity
import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.SignedEnvelope
import com.streamify.sdui.core.fakes.FakeClock
import com.streamify.sdui.core.fakes.FakeCryptoPort
import com.streamify.sdui.core.fakes.FakeNetworkPort
import com.streamify.sdui.core.fakes.FakeStoragePort
import com.streamify.sdui.core.fakes.RecordingTelemetryPort
import com.streamify.sdui.core.fakes.sduiJsonFetchResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SduiBundleStoreTest {

    /**
     * Per-test bundle environment: the host fakes plus envelope/blob builders pinned to the
     * "k1" trusted key. Every envelope gets a distinct nonce so repeated verifies inside one
     * test never trip the replay guard.
     */
    private class Env {
        val clock = FakeClock()
        val crypto = FakeCryptoPort()
        val storage = FakeStoragePort()
        val network = FakeNetworkPort()
        val telemetry = RecordingTelemetryPort()
        private val signingKey = "bundle-signing-key".encodeToByteArray()
        private var nonceCount = 0

        fun verifier(): SduiEnvelopeVerifier = SduiEnvelopeVerifier(crypto, clock, mapOf("k1" to signingKey))

        fun store(hotCache: HotBundleMemoryCache = HotBundleMemoryCache()): SduiBundleStore =
            SduiBundleStore(network, verifier(), hotCache, storage, clock)

        fun preloader(hotCache: HotBundleMemoryCache): SduiPreloader =
            SduiPreloader(storage, store(hotCache), hotCache, verifier(), clock, telemetry)

        fun screenJson(screenId: String, revision: Int = 1): String = SduiContractJson.encodeScreen(
            SduiScreenDocument(schemaVersion = 1, screenId = screenId, revision = revision),
        )

        fun envelope(payload: String, shaOverride: String? = null, sigOverride: String? = null): SignedEnvelope {
            val template = SignedEnvelope(
                keyId = "k1",
                timestampMs = clock.now,
                nonce = "nonce-${nonceCount++}",
                payloadSha256 = shaOverride ?: crypto.sha256Hex(payload.encodeToByteArray()),
                payload = payload,
                signature = "",
            )
            return template.copy(
                signature = sigOverride ?: SignedEnvelope.encodeSignature(
                    crypto.fakeSignature(signingKey, template.signingMessage().encodeToByteArray()),
                ),
            )
        }

        fun envelopeJson(payload: String): String = SduiContractJson.encodeEnvelope(envelope(payload))

        /** The persisted blob layout written by the store: {"envelope", "etag", "fetchedAtMs"}. */
        fun blobJson(envelope: SignedEnvelope, etag: String? = null, fetchedAtMs: Long = 1234L): String =
            SduiContractJson.json.encodeToString(
                JsonElement.serializer(),
                buildJsonObject {
                    put("envelope", SduiContractJson.json.encodeToJsonElement(SignedEnvelope.serializer(), envelope))
                    put("etag", etag)
                    put("fetchedAtMs", fetchedAtMs)
                },
            )
    }

    private fun source(screenId: String, fallbackUrl: String? = "https://origin/$screenId"): SduiBundleSource =
        SduiBundleSource(screenId = screenId, primaryUrl = "https://edge/$screenId", fallbackUrl = fallbackUrl)

    // ------------------------------------------------------------- fetch: fresh & failover

    @Test
    fun `a 200 on the primary lane returns Fresh and populates hot cache and blob`() = runTest {
        val env = Env()
        val hotCache = HotBundleMemoryCache()
        val store = env.store(hotCache)
        val payload = env.screenJson("home")
        env.network.enqueue("https://edge/home", sduiJsonFetchResult(200, env.envelopeJson(payload), etag = "e1"))

        val outcome = store.fetch(source("home"))

        val fresh = outcome as? SduiBundleFetchOutcome.Fresh
        assertNotNull(fresh, "a verified 200 is Fresh")
        assertEquals("home", fresh.document.screenId)
        assertEquals("e1", fresh.etag)
        assertEquals(payload, fresh.envelope.payload)
        val cached = hotCache.get("home")
        assertNotNull(cached, "the hot cache is populated")
        assertEquals("e1", cached.etag)
        assertEquals(1, cached.revision)
        val blob = env.storage.blobs["sdui.bundle.home"]
        assertNotNull(blob, "the verified bundle is persisted under sdui.bundle.<screenId>")
        assertTrue(blob.contains(fresh.envelope.nonce), "the blob carries the envelope")
        assertTrue(blob.contains("\"etag\":\"e1\""))
        assertEquals(listOf("https://edge/home"), env.network.requestedUrls)
    }

    @Test
    fun `a transport error on the primary lane fails over to the fallback lane`() = runTest {
        val env = Env()
        // nothing enqueued for the primary URL: the fake network port throws a transport error
        env.network.enqueue("https://origin/home", sduiJsonFetchResult(200, env.envelopeJson(env.screenJson("home")), etag = "f1"))

        val outcome = env.store().fetch(source("home"))

        // PIN: SduiBundleFetchOutcome.Fresh carries NO usedFallback flag (only Failed does) —
        // the lane usage is observable through the recorded request URLs instead.
        val fresh = outcome as? SduiBundleFetchOutcome.Fresh
        assertNotNull(fresh, "the fallback lane rescues the fetch")
        assertEquals(listOf("https://edge/home", "https://origin/home"), env.network.requestedUrls)
    }

    @Test
    fun `a 500 on the primary lane fails over while a 404 stays on the primary lane`() = runTest {
        val env = Env()

        // 500 -> the fallback lane answers 200
        env.network.enqueue("https://edge/home", sduiJsonFetchResult(500, null, null))
        env.network.enqueue("https://origin/home", sduiJsonFetchResult(200, env.envelopeJson(env.screenJson("home")), etag = "f1"))
        val failover = env.store().fetch(source("home"))
        assertTrue(failover is SduiBundleFetchOutcome.Fresh, "a 5xx retries on the fallback lane")

        // 404 -> NO fallback (PIN: only transport errors, status 0 and status >= 500 fail over;
        // a 4xx from the edge means the content is genuinely absent at the origin too)
        env.network.enqueue("https://edge/gone", sduiJsonFetchResult(404, null, null))
        val clientError = env.store().fetch(source("gone"))
        val failed = clientError as? SduiBundleFetchOutcome.Failed
        assertNotNull(failed, "a 4xx is a failure")
        assertFalse(failed.usedFallback)
        assertTrue(failed.reason.contains("HTTP 404"))
        assertEquals(
            listOf("https://edge/gone"),
            env.network.requestedUrls.drop(2),
            "the fallback lane is never asked on a 404",
        )
    }

    @Test
    fun `a failing fallback lane reports Failed with usedFallback`() = runTest {
        val env = Env()
        env.network.enqueue("https://edge/home", sduiJsonFetchResult(503, null, null))
        env.network.enqueue("https://origin/home", sduiJsonFetchResult(404, null, null))

        val outcome = env.store().fetch(source("home"))

        val failed = outcome as? SduiBundleFetchOutcome.Failed
        assertNotNull(failed)
        assertTrue(failed.usedFallback, "the fallback lane was tried and failed too")
        assertTrue(failed.reason.contains("HTTP 404"))
        assertTrue(failed.reason.contains("fallback"))
    }

    // ------------------------------------------------------------- fetch: 304 & decode failures

    @Test
    fun `a 304 revalidation refreshes the hot cache timestamp and etag`() = runTest {
        val env = Env()
        val hotCache = HotBundleMemoryCache()
        val store = env.store(hotCache)
        env.network.enqueue("https://edge/home", sduiJsonFetchResult(200, env.envelopeJson(env.screenJson("home")), etag = "e1"))
        store.fetch(source("home"))
        val firstFetchAt = env.clock.now

        env.clock.advance(5_000)
        env.network.enqueue("https://edge/home", sduiJsonFetchResult(304, null, etag = "e2"))

        val outcome = store.fetch(source("home"), etag = "e1")

        assertEquals(SduiBundleFetchOutcome.NotModified, outcome)
        val refreshed = hotCache.get("home")
        assertNotNull(refreshed)
        assertEquals(firstFetchAt + 5_000, refreshed.fetchedAtMs, "the 304 refreshes the cached fetchedAtMs")
        assertEquals("e2", refreshed.etag, "the 304 response etag replaces the stored one")
    }

    @Test
    fun `a garbage body fails envelope decoding`() = runTest {
        val env = Env()
        env.network.enqueue("https://edge/home", sduiJsonFetchResult(200, "{not an envelope", etag = null))

        val outcome = env.store().fetch(source("home"))

        val failed = outcome as? SduiBundleFetchOutcome.Failed
        assertNotNull(failed)
        assertTrue(failed.reason.contains("envelope decode failed"))
        assertNull(env.storage.blobs["sdui.bundle.home"], "nothing is persisted for an undecodable envelope")
    }

    @Test
    fun `a rejected envelope fails the fetch and persists nothing`() = runTest {
        val env = Env()
        val hotCache = HotBundleMemoryCache()
        val store = env.store(hotCache)
        val badSignature = SignedEnvelope.encodeSignature("garbage".encodeToByteArray())
        val envelopeJson = SduiContractJson.encodeEnvelope(env.envelope(env.screenJson("home"), sigOverride = badSignature))
        env.network.enqueue("https://edge/home", sduiJsonFetchResult(200, envelopeJson, etag = "e1"))

        val outcome = store.fetch(source("home"))

        val failed = outcome as? SduiBundleFetchOutcome.Failed
        assertNotNull(failed, "an envelope that fails verification never reaches the cache")
        assertTrue(failed.reason.contains("BAD_SIGNATURE"))
        assertNull(env.storage.blobs["sdui.bundle.home"], "no blob is persisted for a rejected envelope")
        assertEquals(0, hotCache.size(), "the hot cache stays empty")
    }

    @Test
    fun `a payload that is not a screen document fails document decoding`() = runTest {
        val env = Env()
        env.network.enqueue("https://edge/home", sduiJsonFetchResult(200, env.envelopeJson("definitely not a screen"), etag = null))

        val outcome = env.store().fetch(source("home"))

        val failed = outcome as? SduiBundleFetchOutcome.Failed
        assertNotNull(failed)
        assertTrue(failed.reason.contains("document decode failed"))
        assertNull(env.storage.blobs["sdui.bundle.home"], "an undecodable document is not persisted")
    }

    @Test
    fun `a signed payload for a different screenId is rejected and not persisted`() = runTest {
        val env = Env()
        env.network.enqueue("https://edge/home", sduiJsonFetchResult(200, env.envelopeJson(env.screenJson("search")), etag = "e1"))

        val outcome = env.store().fetch(source("home"))

        val failed = outcome as? SduiBundleFetchOutcome.Failed
        assertNotNull(failed)
        assertTrue(failed.reason.contains("screenId mismatch"))
        assertNull(env.storage.blobs["sdui.bundle.home"], "mismatched screenId must not poison storage")
    }

    // ------------------------------------------------------------- cachedDocument

    @Test
    fun `cachedDocument prefers the hot cache over the persisted blob`() = runTest {
        val env = Env()
        val hotCache = HotBundleMemoryCache()
        val store = env.store(hotCache)
        env.network.enqueue("https://edge/home", sduiJsonFetchResult(200, env.envelopeJson(env.screenJson("home")), etag = "e1"))
        store.fetch(source("home"))
        env.storage.blobs.clear() // the disk copy is gone; only the hot cache remains

        val cached = store.cachedDocument("home")

        assertNotNull(cached, "the hot cache answers without touching storage")
        assertEquals("home", cached.first.screenId)
        assertEquals("e1", cached.second.etag)
    }

    @Test
    fun `cachedDocument loads the blob decode-only and repopulates the hot cache`() = runTest {
        val env = Env()
        env.storage.blobs["sdui.bundle.home"] = env.blobJson(env.envelope(env.screenJson("home")), etag = "disk-etag", fetchedAtMs = 777L)
        val hotCache = HotBundleMemoryCache()

        val cached = env.store(hotCache).cachedDocument("home")

        assertNotNull(cached)
        assertEquals("home", cached.first.screenId)
        assertEquals("disk-etag", cached.second.etag)
        assertEquals(777L, cached.second.fetchedAtMs)
        assertEquals(1, hotCache.size(), "a disk hit repopulates the hot cache")
    }

    @Test
    fun `cachedDocument trusts the blob decode-only - no signature check`() = runTest {
        val env = Env()
        // PIN (per the store KDoc): cachedDocument is decode-only — a blob whose envelope
        // carries a garbage Ed25519 signature (but a consistent payload digest) still loads;
        // full re-verification happens only on network fetches, the SHA fast path only in the
        // preloader.
        val garbageSignature = SignedEnvelope.encodeSignature("garbage".encodeToByteArray())
        env.storage.blobs["sdui.bundle.home"] = env.blobJson(env.envelope(env.screenJson("home"), sigOverride = garbageSignature))
        assertNotNull(env.store().cachedDocument("home"), "the disk path performs no Ed25519 verification")

        env.storage.blobs["sdui.bundle.corrupt"] = "{corrupt"
        assertNull(env.store().cachedDocument("corrupt"), "a corrupt blob degrades to null")

        env.storage.blobs["sdui.bundle.mismatch"] = env.blobJson(env.envelope(env.screenJson("home")))
        assertNull(env.store().cachedDocument("mismatch"), "a payload for another screen is rejected")
    }

    // ------------------------------------------------------------- preloader: coldBoot

    @Test
    fun `coldBoot warms good blobs and skips corrupt and missing ones`() = runTest {
        val env = Env()
        env.storage.blobs["sdui.bundle.a"] = env.blobJson(env.envelope(env.screenJson("a")))
        env.storage.blobs["sdui.bundle.b"] = env.blobJson(env.envelope(env.screenJson("b")))
        env.storage.blobs["sdui.bundle.c"] = "{corrupt"
        val hotCache = HotBundleMemoryCache()

        val stats = env.preloader(hotCache).coldBoot(listOf(source("a"), source("b"), source("c"), source("d")))

        assertEquals(listOf("a", "b"), stats.warmed)
        assertEquals(listOf("c", "d"), stats.skipped, "a corrupt blob and a missing blob are both skipped")
        assertEquals(2, hotCache.size())
        assertTrue(stats.durationMs >= 0)
        val warnings = env.telemetry.events.filter { it.type == SduiDiagnosticEventType.VALIDATION_FAILED }
        assertEquals(1, warnings.size, "only the corrupt blob reports - missing blobs are silent")
        assertEquals("c", warnings.single().screenId)
        assertEquals(SduiDiagnosticSeverity.WARN, warnings.single().severity)
        assertEquals("malformed bundle blob", warnings.single().details["reason"])
        assertEquals(2, env.telemetry.events.count { it.type == SduiDiagnosticEventType.PRELOADER_WARMED })
    }

    @Test
    fun `coldBoot skips a blob whose payload digest no longer matches`() = runTest {
        val env = Env()
        val staleSha = env.crypto.sha256Hex("tampered-content".encodeToByteArray())
        env.storage.blobs["sdui.bundle.home"] = env.blobJson(env.envelope(env.screenJson("home"), shaOverride = staleSha))
        val hotCache = HotBundleMemoryCache()

        val stats = env.preloader(hotCache).coldBoot(listOf(source("home")))

        assertEquals(emptyList(), stats.warmed)
        assertEquals(listOf("home"), stats.skipped)
        assertEquals(0, hotCache.size(), "a sha-mismatched blob never warms the cache")
        val warning = env.telemetry.events.single()
        assertEquals(SduiDiagnosticEventType.VALIDATION_FAILED, warning.type)
        assertEquals("payload hash mismatch", warning.details["reason"])
    }

    // ------------------------------------------------------------- preloader: warmRefresh

    @Test
    fun `warmRefresh warms 304 and 200 lanes and reports FETCH_FAILED for the rest`() = runTest {
        val env = Env()
        env.network.enqueue("https://edge/a", sduiJsonFetchResult(304, null, etag = "ea1"))
        env.network.enqueue("https://edge/b", sduiJsonFetchResult(200, env.envelopeJson(env.screenJson("b", revision = 2)), etag = "eb1"))
        env.network.enqueue("https://edge/c", sduiJsonFetchResult(404, null, null))
        val hotCache = HotBundleMemoryCache()

        val stats = env.preloader(hotCache).warmRefresh(
            sources = listOf(source("a"), source("b"), source("c")),
            etags = mapOf("a" to "ea0"),
        )

        assertEquals(listOf("a", "b"), stats.warmed, "NotModified counts as warmed")
        assertEquals(listOf("c"), stats.skipped)
        assertTrue(stats.durationMs >= 0)
        val failure = env.telemetry.events.single()
        assertEquals(SduiDiagnosticEventType.FETCH_FAILED, failure.type)
        assertEquals("c", failure.screenId)
        assertEquals(SduiDiagnosticSeverity.WARN, failure.severity)
        assertEquals("HTTP 404 from primary lane", failure.details["reason"])
        assertEquals("false", failure.details["usedFallback"])
        // the fresh 200 landed in the hot cache through the shared store
        assertEquals(1, hotCache.size())
        assertNotNull(hotCache.get("b"))
    }
}
