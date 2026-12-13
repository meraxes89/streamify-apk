package com.streamify.sdui

import com.streamify.sdui.contract.SduiDiagnosticEvent
import com.streamify.sdui.contract.SignedEnvelope
import com.streamify.sdui.core.bundle.HotBundleMemoryCache
import com.streamify.sdui.core.bundle.SduiBundleFetchOutcome
import com.streamify.sdui.core.bundle.SduiBundleSource
import com.streamify.sdui.core.bundle.SduiBundleStore
import com.streamify.sdui.core.bundle.SduiEnvelopeVerifier
import com.streamify.sdui.core.circuit.SduiCircuitBreaker
import com.streamify.sdui.core.ports.SduiClockPort
import com.streamify.sdui.core.ports.SduiTelemetryPort
import com.streamify.sdui.core.trigger.SduiTriggerEngine
import com.streamify.sdui.core.validate.SduiValidator
import com.streamify.testing.MockKtorClientFactory
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Host-adapter seam tests (#631): the real [KtorSduiNetworkAdapter] over a
 * [MockKtorClientFactory] client feeding [SduiBundleStore] with the real
 * [SduiCryptoAdapter] verifier, then [SduiScreenCoordinator] — the chain the
 * per-module suites only cover from opposite ends. The signed envelope is a
 * frozen fixture: payload/digest/signature were produced once with a JVM
 * Ed25519 signer over the v1 signing message (see [SignedEnvelope.signingMessage]);
 * only verification runs here, exactly as in production.
 */
class SduiHostAdaptersIntegrationTest {
    private class FixedClock(
        private val now: Long,
    ) : SduiClockPort {
        override fun nowMs(): Long = now
    }

    private class Pipeline(
        body: String,
        status: HttpStatusCode = HttpStatusCode.OK,
        etag: String? = ETAG,
        maxPayloadBytes: Int = KtorSduiNetworkAdapter.DEFAULT_MAX_PAYLOAD_BYTES,
    ) {
        val factory = MockKtorClientFactory()
        val clock = FixedClock(TIMESTAMP_MS)
        val storage = DataStoreSduiStorageAdapter()
        val hotCache = HotBundleMemoryCache()
        val network = KtorSduiNetworkAdapter(httpClient = factory.buildClient(), maxPayloadBytes = maxPayloadBytes)
        val bundleStore: SduiBundleStore
        val coordinator: SduiScreenCoordinator

        init {
            val headers =
                if (etag != null) {
                    headersOf(
                        HttpHeaders.ContentType to listOf("application/json"),
                        HttpHeaders.ETag to listOf(etag),
                    )
                } else {
                    headersOf(HttpHeaders.ContentType to listOf("application/json"))
                }
            factory.route(host = HOST, pathPrefix = PATH_PREFIX, status = status, body = body, headers = headers)
            val verifier =
                SduiEnvelopeVerifier(
                    crypto = SduiCryptoAdapter(),
                    clock = clock,
                    trustedKeys = mapOf(KEY_ID to hexToBytesOrNull(PUBLIC_KEY_HEX)!!),
                )
            bundleStore = SduiBundleStore(network, verifier, hotCache, storage, clock)
            val breaker = SduiCircuitBreaker(storage, clock, failureThreshold = 2)
            coordinator =
                SduiScreenCoordinator(
                    bundleStore = bundleStore,
                    hotCache = hotCache,
                    storage = storage,
                    stringRes = ComposeStringResAdapter(),
                    telemetry =
                        object : SduiTelemetryPort {
                            override fun emit(event: SduiDiagnosticEvent) {}
                        },
                    clock = clock,
                    validator = SduiValidator(),
                    breaker = breaker,
                    triggerEngine = SduiTriggerEngine(clock, storage),
                    appVersionCode = 71,
                )
        }

        suspend fun fetchHome(): SduiBundleFetchOutcome = bundleStore.fetch(SOURCE)
    }

    // ------------------------------------------------------------- Ktor adapter

    @Test
    fun ktorAdapterReturnsBodyAndEtagAndSendsIfNoneMatch() =
        runTest {
            val pipeline = Pipeline(body = "hello-sdui")
            val result = pipeline.network.fetch(URL, etag = "\"old\"")
            assertEquals(200, result.status)
            assertEquals("hello-sdui", result.body!!.decodeToString())
            assertEquals(ETAG, result.etag)
            val captured = pipeline.factory.requests.single()
            assertEquals("\"old\"", captured.headers[HttpHeaders.IfNoneMatch])
        }

    @Test
    fun ktorAdapterMaps304ToRequestEtagWhenResponseOmitsEtag() =
        runTest {
            val pipeline = Pipeline(body = "", status = HttpStatusCode.NotModified, etag = null)
            val result = pipeline.network.fetch(URL, etag = "\"e1\"")
            assertEquals(304, result.status)
            assertNull(result.body)
            assertEquals("\"e1\"", result.etag)
        }

    @Test
    fun ktorAdapterReturnsNullBodyOnNon200() =
        runTest {
            val pipeline = Pipeline(body = "missing", status = HttpStatusCode.NotFound, etag = null)
            val result = pipeline.network.fetch(URL, etag = null)
            assertEquals(404, result.status)
            assertNull(result.body)
        }

    @Test
    fun ktorAdapterRejectsOversizePayloadAs502() =
        runTest {
            val pipeline = Pipeline(body = "x".repeat(64), maxPayloadBytes = 8)
            val result = pipeline.network.fetch(URL, etag = null)
            assertEquals(502, result.status)
            assertNull(result.body)
        }

    // ------------------------------------------------- signed-envelope pipeline

    @Test
    fun validSignedEnvelopeFlowsFromKtorFetchToCoordinatorReady() =
        runTest {
            val pipeline = Pipeline(body = envelopeJson())
            val outcome = pipeline.fetchHome()
            val fresh = outcome as? SduiBundleFetchOutcome.Fresh
            assertNotNull(fresh, "a verified envelope is Fresh")
            assertEquals("home", fresh.document.screenId)
            assertEquals(7, fresh.document.revision)
            assertEquals(ETAG, fresh.etag)
            assertNotNull(pipeline.storage.readBlob("sdui.bundle.home"), "the verified bundle is persisted")

            val state = pipeline.coordinator.loadScreen("home")
            assertIs<SduiScreenUiState.Ready>(state)
            assertEquals(7, state.revision)

            // Media-context binding against the host registry, as SduiHostedScreen does.
            val registry = SduiMediaContextRegistry()
            registry.register(
                listKey = "quick_picks",
                items =
                    listOf(
                        PlayableMediaRef(id = "track-1", title = "One"),
                        PlayableMediaRef(id = "track-2", title = "Two"),
                    ),
            )
            assertEquals("track-2", registry.resolve(listKey = "quick_picks", index = 1, mediaId = "track-2")?.id)
            assertEquals("track-1", registry.resolve(listKey = "quick_picks", index = 5, mediaId = "track-1")?.id)
            registry.clear()
            assertNull(registry.resolve(listKey = "quick_picks", index = 0, mediaId = "track-1"))
        }

    @Test
    fun tamperedSignatureIsRejectedAndCoordinatorFallsBack() =
        runTest {
            val pipeline = Pipeline(body = envelopeJson(signature = tampered(SIGNATURE_B64)))
            val outcome = pipeline.fetchHome()
            val failed = outcome as? SduiBundleFetchOutcome.Failed
            assertNotNull(failed, "a tampered signature must not deliver Fresh")
            assertTrue(failed.reason.contains("BAD_SIGNATURE"), "unexpected rejection reason: ${failed.reason}")
            assertNull(pipeline.storage.readBlob("sdui.bundle.home"), "nothing is persisted for a rejected envelope")
            assertIs<SduiScreenUiState.Fallback>(pipeline.coordinator.loadScreen("home"))
        }

    @Test
    fun tamperedPayloadFailsDigestCheckAndFallsBack() =
        runTest {
            val tamperedPayload = PAYLOAD.replace("\"revision\":7", "\"revision\":99")
            val pipeline = Pipeline(body = envelopeJson(payload = tamperedPayload))
            val outcome = pipeline.fetchHome()
            val failed = outcome as? SduiBundleFetchOutcome.Failed
            assertNotNull(failed, "a payload/digest mismatch must not deliver Fresh")
            assertTrue(failed.reason.contains("SHA_MISMATCH"), "unexpected rejection reason: ${failed.reason}")
            assertIs<SduiScreenUiState.Fallback>(pipeline.coordinator.loadScreen("home"))
        }

    // ------------------------------------------------------------------ fixture

    private fun envelopeJson(
        signature: String = SIGNATURE_B64,
        payload: String = PAYLOAD,
    ): String =
        com.streamify.sdui.contract.SduiContractJson.encodeEnvelope(
            SignedEnvelope(
                keyId = KEY_ID,
                timestampMs = TIMESTAMP_MS,
                nonce = NONCE,
                payloadSha256 = PAYLOAD_SHA256,
                payload = payload,
                signature = signature,
            ),
        )

    private fun tampered(signature: String): String = (if (signature.first() == 'A') 'B' else 'A') + signature.drop(1)

    private companion object {
        const val HOST = "sdui.streamify.app"
        const val PATH_PREFIX = "/v1/screens/home.json"
        const val URL = "https://$HOST$PATH_PREFIX"
        const val ETAG = "\"e631\""
        val SOURCE = SduiBundleSource(screenId = "home", primaryUrl = URL, fallbackUrl = null)

        const val KEY_ID = "k631"
        const val PUBLIC_KEY_HEX = "518bd8ebba77fe14cec04bd4f9fcfc1cdc6039d45775ee8a2f20e16e00c50c97"
        const val TIMESTAMP_MS = 1_700_000_000_000L
        const val NONCE = "nonce-631-1"
        const val PAYLOAD = "{\"schemaVersion\":1,\"screenId\":\"home\",\"revision\":7}"
        const val PAYLOAD_SHA256 = "dafd53e9314aed991a7f8e26b7a1ca2a330ca320d00b2f3c9b4850da95388add"
        const val SIGNATURE_B64 = "mNOGw7r7qVaWXaunvBaA4jIYRsPm8bTBsy0XZ7Zmhclu9AEKxP/g+xZRu1w2tL0Vz0IYBVLMi0enc7s0b9JhBA=="
    }
}