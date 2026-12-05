package com.streamify.sdui

import com.streamify.sdui.contract.SduiDiagnosticEvent
import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.SduiSection
import com.streamify.sdui.contract.SduiStateScope
import com.streamify.sdui.contract.SduiText
import com.streamify.sdui.contract.TokenText
import com.streamify.sdui.core.bundle.HotBundleMemoryCache
import com.streamify.sdui.core.bundle.SduiBundleStore
import com.streamify.sdui.core.bundle.SduiCacheEntry
import com.streamify.sdui.core.bundle.SduiEnvelopeVerifier
import com.streamify.sdui.core.circuit.SduiCircuitBreaker
import com.streamify.sdui.core.ports.SduiClockPort
import com.streamify.sdui.core.ports.SduiFetchResult
import com.streamify.sdui.core.ports.SduiNetworkPort
import com.streamify.sdui.core.ports.SduiStoragePort
import com.streamify.sdui.core.ports.SduiTelemetryPort
import com.streamify.sdui.core.trigger.SduiTriggerEngine
import com.streamify.sdui.core.validate.SduiValidator
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SduiScreenCoordinatorEnsureLoadedTest {
    private val noOpTelemetry = object : SduiTelemetryPort {
        override fun emit(event: SduiDiagnosticEvent) {}
    }

    @Test
    fun `ensureLoaded short-circuits repeated calls for Fallback and Ready without extra storage reads`() = runTest {
        var readCount = 0
        val delegate = DataStoreSduiStorageAdapter(null)
        val countingStorage = object : SduiStoragePort by delegate {
            override suspend fun read(scope: SduiStateScope, key: String): String? {
                readCount++
                return delegate.read(scope, key)
            }

            override suspend fun readBlob(key: String): String? {
                readCount++
                return delegate.readBlob(key)
            }
        }
        val clock = object : SduiClockPort {
            override fun nowMs(): Long = 1_700_000_000_000L
        }
        val hotCache = HotBundleMemoryCache()
        val verifier = SduiEnvelopeVerifier(SduiCryptoAdapter(), clock, emptyMap())
        val network = object : SduiNetworkPort {
            override suspend fun fetch(url: String, etag: String?): SduiFetchResult = SduiFetchResult(404, null, null)
        }
        val bundleStore = SduiBundleStore(network, verifier, hotCache, countingStorage, clock)
        val coordinator = SduiScreenCoordinator(
            bundleStore = bundleStore,
            hotCache = hotCache,
            storage = countingStorage,
            stringRes = ComposeStringResAdapter(),
            telemetry = noOpTelemetry,
            clock = clock,
            validator = SduiValidator(),
            breaker = SduiCircuitBreaker(storage = countingStorage, clock = clock),
            triggerEngine = SduiTriggerEngine(storage = countingStorage, clock = clock),
            appVersionCode = 1,
        )

        // 1. Missing bundle -> Fallback, second call in same epoch does zero storage reads.
        val first = coordinator.ensureLoaded("home")
        assertIs<SduiScreenUiState.Fallback>(first)
        val readsAfterFirst = readCount

        val second = coordinator.ensureLoaded("home")
        assertIs<SduiScreenUiState.Fallback>(second)
        assertEquals(readsAfterFirst, readCount)

        // 2. Reset cache epoch, then populate hotCache -> Ready; subsequent ensureLoaded skips disk/validation.
        coordinator.resetCache()
        hotCache.put(
            "home",
            SduiCacheEntry(
                document = SduiScreenDocument(
                    schemaVersion = 1,
                    screenId = "home",
                    revision = 2,
                    sections = listOf(SduiSection("s1", children = listOf(TokenText(SduiText.Literal("Hi"))))),
                ),
                revision = 2,
                fetchedAtMs = 1L,
                etag = null,
            ),
        )
        val third = coordinator.ensureLoaded("home")
        assertIs<SduiScreenUiState.Ready>(third)
        val readsAfterThird = readCount

        val fourth = coordinator.ensureLoaded("home")
        assertIs<SduiScreenUiState.Ready>(fourth)
        assertEquals(readsAfterThird, readCount)
    }
}
