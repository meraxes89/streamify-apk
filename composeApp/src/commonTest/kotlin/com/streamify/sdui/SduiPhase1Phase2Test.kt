package com.streamify.sdui

import com.streamify.sdui.compose.render.SduiRenderContext
import com.streamify.sdui.contract.SduiAction
import com.streamify.sdui.contract.SduiLimits
import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.SduiSection
import com.streamify.sdui.contract.SduiStringKeys
import com.streamify.sdui.contract.SduiText
import com.streamify.sdui.contract.TokenText
import com.streamify.sdui.core.bundle.HotBundleMemoryCache
import com.streamify.sdui.core.bundle.SduiBundleStore
import com.streamify.sdui.core.bundle.SduiEnvelopeVerifier
import com.streamify.sdui.core.bundle.SduiPreloadTier
import com.streamify.sdui.core.circuit.SduiCircuitBreaker
import com.streamify.sdui.core.ports.SduiClockPort
import com.streamify.sdui.core.ports.SduiFetchResult
import com.streamify.sdui.core.ports.SduiNetworkPort
import com.streamify.sdui.core.trigger.SduiTriggerEngine
import com.streamify.sdui.core.validate.SduiValidator
import com.streamify.sdui.ui.StreamifySduiComposePorts
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SduiPhase1Phase2Test {
    @Test
    fun `ComposeStringResAdapter maps 100 percent of SduiStringKeys`() {
        val adapter = ComposeStringResAdapter()
        for (key in SduiStringKeys.ALL) {
            val resolved = adapter.resolve(key, "en")
            assertNotNull(resolved, "Missing mapping in ComposeStringResAdapter for key: $key")
            assertTrue(resolved.isNotBlank(), "Blank mapping in ComposeStringResAdapter for key: $key")
        }
    }

    @Test
    fun `SduiMediaContextRegistry verifies index and falls back to mediaId scan`() {
        val registry = SduiMediaContextRegistry()
        registry.register(
            "shelf_1",
            listOf(
                PlayableMediaRef("id_a", "Song A"),
                PlayableMediaRef("id_b", "Song B"),
            ),
        )
        assertEquals("Song A", registry.resolve("shelf_1", 0, "id_a")?.title)
        // Index shifted; falls back to scanning by mediaId
        assertEquals("Song B", registry.resolve("shelf_1", 0, "id_b")?.title)
    }

    @Test
    fun `SduiRuntimeConfig restricts BOOT_CRITICAL to home only`() {
        assertEquals(listOf("home"), SduiRuntimeConfig.DEFAULT_SOURCES.map { it.screenId })
        val homeSpec = SduiRuntimeConfig.SCREEN_SPECS.first { it.screenId == "home" }
        assertEquals(SduiPreloadTier.BOOT_CRITICAL, homeSpec.preloadTier)
        assertEquals(
            listOf("search_explore", "library"),
            SduiRuntimeConfig.IDLE_SOURCES.map { it.screenId },
        )
    }

    @Test
    fun `SduiScreenCoordinator enforces 3-runtime LRU cap and per-screen kill switches`() =
        runTest {
            val storage = DataStoreSduiStorageAdapter(null)
            val clock =
                object : SduiClockPort {
                    override fun nowMs(): Long = 1_700_000_000_000L
                }
            val hotCache = HotBundleMemoryCache()
            val crypto = SduiCryptoAdapter()
            val verifier = SduiEnvelopeVerifier(crypto, clock, emptyMap())
            val network =
                object : SduiNetworkPort {
                    override suspend fun fetch(
                        url: String,
                        etag: String?,
                    ): SduiFetchResult = SduiFetchResult(404, null, null)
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

            fun putDoc(screenId: String) {
                hotCache.put(
                    screenId,
                    com.streamify.sdui.core.bundle.CachedBundle(
                        envelope =
                            com.streamify.sdui.contract.SignedEnvelope(
                                keyId = "k",
                                timestampMs = 1L,
                                nonce = "n",
                                payloadSha256 = "0".repeat(64),
                                payload = "{}",
                                signature = "0".repeat(128),
                                screenId = screenId,
                                revision = 1,
                            ),
                        document =
                            SduiScreenDocument(
                                schemaVersion = 1,
                                screenId = screenId,
                                sections =
                                    listOf(
                                        SduiSection("main", children = listOf(TokenText(SduiText.Literal(screenId)))),
                                    ),
                            ),
                        etag = null,
                        fetchedAtMs = 1L,
                    ),
                )
            }

            putDoc("home")
            putDoc("search_explore")
            putDoc("library")
            putDoc("extra_screen")

            assertIs<SduiScreenUiState.Ready>(coordinator.loadScreen("home"))
            assertIs<SduiScreenUiState.Ready>(coordinator.loadScreen("search_explore"))
            assertIs<SduiScreenUiState.Ready>(coordinator.loadScreen("library"))
            assertIs<SduiScreenUiState.Ready>(coordinator.loadScreen("extra_screen"))
            assertEquals(SduiLimits.MAX_ACTIVE_RUNTIMES, coordinator.activeRuntimeCount())

            // Per-screen kill switch isolates library without affecting home
            coordinator.setScreenEnabled("library", false)
            assertIs<SduiScreenUiState.Fallback>(coordinator.loadScreen("library"))
            assertIs<SduiScreenUiState.Ready>(coordinator.stateFor("home").value)
        }

    @Test
    fun `StreamifySduiComposePorts dispatches media actions to SduiMediaActionHandler`() {
        var playedId: String? = null
        val handler =
            object : SduiMediaActionHandler {
                override fun onPlayMedia(
                    action: SduiAction.PlayMedia,
                    resolved: PlayableMediaRef?,
                    queue: List<PlayableMediaRef>,
                ) {
                    playedId = resolved?.id ?: action.mediaId
                }
            }
        val registry =
            SduiMediaContextRegistry().apply {
                register("list_a", listOf(PlayableMediaRef("trk_99", "Track 99")))
            }
        val ports =
            StreamifySduiComposePorts(
                mediaRegistry = registry,
                mediaActionHandler = handler,
            )
        val dummyContext =
            SduiRenderContext(
                runtime =
                    com.streamify.sdui.core.runtime.SduiRuntime.create(
                        document = SduiScreenDocument(schemaVersion = 1, screenId = "home"),
                        shell = SduiRuntimeConfig.DEFAULT_SHELL_CONFIG,
                        storage = DataStoreSduiStorageAdapter(null),
                        stringRes = ComposeStringResAdapter(),
                        telemetry = {},
                        clock =
                            object : SduiClockPort {
                                override fun nowMs(): Long = 0L
                            },
                        locale = "en",
                    ),
                ports = ports,
                clock =
                    object : SduiClockPort {
                        override fun nowMs(): Long = 0L
                    },
            )
        ports.onAction(SduiAction.PlayMedia("trk_99", listKey = "list_a", index = 0), dummyContext)
        assertEquals("trk_99", playedId)
    }
}