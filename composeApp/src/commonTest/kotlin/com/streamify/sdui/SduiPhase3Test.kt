package com.streamify.sdui

import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.SduiSection
import com.streamify.sdui.contract.SduiText
import com.streamify.sdui.contract.SignedEnvelope
import com.streamify.sdui.contract.TokenText
import com.streamify.sdui.core.bundle.CachedBundle
import com.streamify.sdui.core.bundle.HotBundleMemoryCache
import com.streamify.sdui.core.bundle.SduiBundleStore
import com.streamify.sdui.core.bundle.SduiEnvelopeVerifier
import com.streamify.sdui.core.bundle.SduiPreloadTier
import com.streamify.sdui.core.circuit.SduiCircuitBreaker
import com.streamify.sdui.core.expr.SduiValue
import com.streamify.sdui.core.ports.SduiClockPort
import com.streamify.sdui.core.ports.SduiFetchResult
import com.streamify.sdui.core.ports.SduiNetworkPort
import com.streamify.sdui.core.trigger.SduiTriggerEngine
import com.streamify.sdui.core.validate.SduiValidator
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SduiPhase3Test {
    @Test
    fun `Phase 3 screen specs are registered with ON_DEMAND_CACHED`() {
        val artistSpec = SduiRuntimeConfig.SCREEN_SPECS.first { it.screenId == "artist_detail" }
        val playlistSpec = SduiRuntimeConfig.SCREEN_SPECS.first { it.screenId == "playlist_detail" }
        val playerSpec = SduiRuntimeConfig.SCREEN_SPECS.first { it.screenId == "player_overlays" }

        assertEquals(SduiPreloadTier.ON_DEMAND_CACHED, artistSpec.preloadTier)
        assertTrue(artistSpec.supportsEntityParams)
        assertEquals(SduiPreloadTier.ON_DEMAND_CACHED, playlistSpec.preloadTier)
        assertTrue(playlistSpec.supportsEntityParams)
        assertEquals(SduiPreloadTier.ON_DEMAND_CACHED, playerSpec.preloadTier)
    }

    @Test
    fun `parameterized artist_detail reuses cached template with zero network fetches and isolated params`() =
        runTest {
            var networkCalls = 0
            val storage = DataStoreSduiStorageAdapter(null)
            val clock =
                object : SduiClockPort {
                    override fun nowMs(): Long = 1_700_000_000_000L
                }
            val hotCache = HotBundleMemoryCache()
            val verifier = SduiEnvelopeVerifier(SduiCryptoAdapter(), clock, emptyMap())
            val network =
                object : SduiNetworkPort {
                    override suspend fun fetch(
                        url: String,
                        etag: String?,
                    ): SduiFetchResult {
                        networkCalls++
                        return SduiFetchResult(404, null, null)
                    }
                }
            val bundleStore = SduiBundleStore(network, verifier, hotCache, storage, clock)
            val coordinator =
                SduiScreenCoordinator(
                    bundleStore = bundleStore,
                    hotCache = hotCache,
                    storage = storage,
                    stringRes = ComposeStringResAdapter(),
                    telemetry = {},
                    clock = clock,
                    validator = SduiValidator(),
                    breaker = SduiCircuitBreaker(storage, clock),
                    triggerEngine = SduiTriggerEngine(storage, clock),
                    appVersionCode = 1,
                )

            hotCache.put(
                "artist_detail",
                CachedBundle(
                    envelope =
                        SignedEnvelope(
                            keyId = "k",
                            timestampMs = 1L,
                            nonce = "n",
                            payloadSha256 = "0".repeat(64),
                            payload = "{}",
                            signature = "0".repeat(128),
                            screenId = "artist_detail",
                            revision = 1,
                        ),
                    document =
                        SduiScreenDocument(
                            schemaVersion = 1,
                            screenId = "artist_detail",
                            revision = 1,
                            sections =
                                listOf(
                                    SduiSection("header", children = listOf(TokenText(SduiText.Literal("Artist")))),
                                ),
                        ),
                    etag = null,
                    fetchedAtMs = 1L,
                ),
            )

            val artistA =
                coordinator.loadScreen(
                    screenId = "artist_detail",
                    entityKey = "artist_A",
                    initialParams = mapOf("entityId" to "artist_A", "entityType" to "artist"),
                )
            val artistB =
                coordinator.loadScreen(
                    screenId = "artist_detail",
                    entityKey = "artist_B",
                    initialParams = mapOf("entityId" to "artist_B", "entityType" to "artist"),
                )

            assertIs<SduiScreenUiState.Ready>(artistA)
            assertIs<SduiScreenUiState.Ready>(artistB)
            assertEquals(0, networkCalls)
            assertEquals(SduiValue.Str("artist_A"), artistA.runtime.store().snapshot()["param.entityId"])
            assertEquals(SduiValue.Str("artist_B"), artistB.runtime.store().snapshot()["param.entityId"])
        }

    @Test
    fun `mount-pinned revision ignores background rev bump when allowHotSwap is false`() =
        runTest {
            val storage = DataStoreSduiStorageAdapter(null)
            val clock =
                object : SduiClockPort {
                    override fun nowMs(): Long = 1_700_000_000_000L
                }
            val hotCache = HotBundleMemoryCache()
            val verifier = SduiEnvelopeVerifier(SduiCryptoAdapter(), clock, emptyMap())
            val network =
                object : SduiNetworkPort {
                    override suspend fun fetch(
                        url: String,
                        etag: String?,
                    ): SduiFetchResult = SduiFetchResult(404, null, null)
                }
            val coordinator =
                SduiScreenCoordinator(
                    bundleStore = SduiBundleStore(network, verifier, hotCache, storage, clock),
                    hotCache = hotCache,
                    storage = storage,
                    stringRes = ComposeStringResAdapter(),
                    telemetry = {},
                    clock = clock,
                    validator = SduiValidator(),
                    breaker = SduiCircuitBreaker(storage, clock),
                    triggerEngine = SduiTriggerEngine(storage, clock),
                    appVersionCode = 1,
                )

            fun putRev(rev: Int) {
                hotCache.put(
                    "home",
                    CachedBundle(
                        envelope =
                            SignedEnvelope(
                                keyId = "k",
                                timestampMs = 1L,
                                nonce = "n",
                                payloadSha256 = "0".repeat(64),
                                payload = "{}",
                                signature = "0".repeat(128),
                                screenId = "home",
                                revision = rev,
                            ),
                        document =
                            SduiScreenDocument(
                                schemaVersion = 1,
                                screenId = "home",
                                revision = rev,
                                sections = listOf(SduiSection("s", children = listOf(TokenText(SduiText.Literal("v$rev"))))),
                            ),
                        etag = null,
                        fetchedAtMs = 1L,
                    ),
                )
            }

            putRev(1)
            val mounted = coordinator.loadScreen("home", allowHotSwap = true)
            assertIs<SduiScreenUiState.Ready>(mounted)
            assertEquals(1, mounted.revision)

            putRev(2)
            val stillPinned = coordinator.loadScreen("home", allowHotSwap = false)
            assertIs<SduiScreenUiState.Ready>(stillPinned)
            assertEquals(1, stillPinned.revision)
        }
}