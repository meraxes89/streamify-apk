package com.streamify.sdui

import com.streamify.sdui.contract.SduiDiagnosticEvent
import com.streamify.sdui.contract.SduiKillSwitch
import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.ShellConfig
import com.streamify.sdui.core.bundle.HotBundleMemoryCache
import com.streamify.sdui.core.bundle.SduiBundleStore
import com.streamify.sdui.core.bundle.SduiCacheEntry
import com.streamify.sdui.core.bundle.SduiEnvelopeVerifier
import com.streamify.sdui.core.circuit.SduiCircuitBreaker
import com.streamify.sdui.core.ports.SduiFetchResult
import com.streamify.sdui.core.ports.SduiNetworkPort
import com.streamify.sdui.core.ports.SduiTelemetryPort
import com.streamify.sdui.core.trigger.SduiTriggerEngine
import com.streamify.sdui.core.validate.SduiValidator
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SduiHomeFallbackTest {

    private fun createCoordinator(
        shellConfig: ShellConfig = ShellConfig(),
        hotCache: HotBundleMemoryCache = HotBundleMemoryCache(),
        storage: DataStoreSduiStorageAdapter = DataStoreSduiStorageAdapter(),
    ): Triple<SduiScreenCoordinator, HotBundleMemoryCache, SduiCircuitBreaker> {
        val clock = SystemSduiClockAdapter()
        val crypto = SduiCryptoAdapter()
        val verifier = SduiEnvelopeVerifier(crypto, clock, emptyMap())
        val network = object : SduiNetworkPort {
            override suspend fun fetch(url: String, etag: String?): SduiFetchResult = SduiFetchResult(404, null, null)
        }
        val bundleStore = SduiBundleStore(network, verifier, hotCache, storage, clock)
        val breaker = SduiCircuitBreaker(storage, clock, failureThreshold = 2)
        val triggerEngine = SduiTriggerEngine(clock, storage)
        val coordinator = SduiScreenCoordinator(
            bundleStore = bundleStore,
            hotCache = hotCache,
            storage = storage,
            stringRes = ComposeStringResAdapter(),
            telemetry = object : SduiTelemetryPort {
                override fun emit(event: SduiDiagnosticEvent) {}
            },
            clock = clock,
            validator = SduiValidator(),
            breaker = breaker,
            triggerEngine = triggerEngine,
            shellConfig = shellConfig,
            appVersionCode = 71,
        )
        return Triple(coordinator, hotCache, breaker)
    }

    @Test
    fun fallsBackWhenNoBundleIsCached() = runTest {
        val (coordinator, _, _) = createCoordinator()
        val state = coordinator.loadScreen("home")
        assertIs<SduiScreenUiState.Fallback>(state)
    }

    @Test
    fun fallsBackWhenKillSwitchIsActive() = runTest {
        val (coordinator, hotCache, _) = createCoordinator(
            shellConfig = ShellConfig(killSwitch = SduiKillSwitch(active = true)),
        )
        hotCache.put(
            "home",
            SduiCacheEntry(
                document = SduiScreenDocument(schemaVersion = 1, screenId = "home", revision = 1),
                revision = 1,
                fetchedAtMs = 1L,
                etag = null,
            ),
        )
        val state = coordinator.loadScreen("home")
        assertIs<SduiScreenUiState.Fallback>(state)
    }

    @Test
    fun fallsBackWhenRevisionIsPoisonedAndResetsCleanly() = runTest {
        val (coordinator, hotCache, breaker) = createCoordinator()
        val doc = SduiScreenDocument(schemaVersion = 1, screenId = "home", revision = 4)
        hotCache.put("home", SduiCacheEntry(doc, revision = 4, fetchedAtMs = 1L, etag = null))

        val ready = coordinator.loadScreen("home")
        assertIs<SduiScreenUiState.Ready>(ready)
        assertEquals(4, ready.revision)

        coordinator.resetCache()
        assertIs<SduiScreenUiState.Fallback>(coordinator.stateFor("home").value)

        breaker.onFailure("home", 4, 71)
        breaker.onFailure("home", 4, 71)
        hotCache.put("home", SduiCacheEntry(doc, revision = 4, fetchedAtMs = 2L, etag = null))
        assertIs<SduiScreenUiState.Fallback>(coordinator.loadScreen("home"))
    }

    @Test
    fun poisonsCrashingRevisionAfterPreRenderStrikesWithoutMarkHealthy() = runTest {
        val (coordinator, hotCache, _) = createCoordinator()
        val doc = SduiScreenDocument(schemaVersion = 1, screenId = "home", revision = 9)
        hotCache.put("home", SduiCacheEntry(doc, revision = 9, fetchedAtMs = 1L, etag = null))

        // 2 crashed renders (never calling markRenderHealthy), 3rd load trips circuit breaker
        assertIs<SduiScreenUiState.Ready>(coordinator.loadScreen("home"))
        assertIs<SduiScreenUiState.Ready>(coordinator.loadScreen("home"))
        assertIs<SduiScreenUiState.Fallback>(coordinator.loadScreen("home"))
    }

    @Test
    fun createsDistinctRuntimesPerLocaleAndSubjectKey() = runTest {
        val (coordinator, hotCache, _) = createCoordinator()
        val doc = SduiScreenDocument(schemaVersion = 1, screenId = "home", revision = 2)
        hotCache.put("home", SduiCacheEntry(doc, revision = 2, fetchedAtMs = 1L, etag = null))

        val a = coordinator.loadScreen("home", locale = "en", subjectKey = "userA") as SduiScreenUiState.Ready
        coordinator.markRenderHealthy("home", 2)
        val b = coordinator.loadScreen("home", locale = "hi", subjectKey = "userB") as SduiScreenUiState.Ready
        kotlin.test.assertTrue(a.runtime !== b.runtime)
    }

    @Test
    fun stagesNewRevisionWhenAllowHotSwapIsFalse() = runTest {
        val (coordinator, hotCache, _) = createCoordinator()
        val doc1 = SduiScreenDocument(schemaVersion = 1, screenId = "home", revision = 4)
        hotCache.put("home", SduiCacheEntry(doc1, revision = 4, fetchedAtMs = 1L, etag = null))
        val first = coordinator.loadScreen("home") as SduiScreenUiState.Ready
        assertEquals(4, first.revision)
        coordinator.markRenderHealthy("home", 4)

        val doc2 = SduiScreenDocument(schemaVersion = 1, screenId = "home", revision = 5)
        hotCache.put("home", SduiCacheEntry(doc2, revision = 5, fetchedAtMs = 2L, etag = null))
        val staged = coordinator.loadScreen("home", allowHotSwap = false) as SduiScreenUiState.Ready
        assertEquals(4, staged.revision)
    }
}
