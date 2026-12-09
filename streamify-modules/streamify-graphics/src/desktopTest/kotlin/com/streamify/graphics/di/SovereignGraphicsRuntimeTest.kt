package com.streamify.graphics.di

import com.streamify.graphics.api.SovereignGraphicsEngine
import com.streamify.graphics.api.SovereignGraphicsEngineLocator
import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.governor.CapabilityProbe
import com.streamify.graphics.governor.RenderTier
import com.streamify.graphics.governor.ShaderCapability
import com.streamify.graphics.governor.ThermalStatus
import com.streamify.graphics.governor.TierGovernor
import com.streamify.graphics.telemetry.GraphicsTelemetry
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.mp.KoinPlatform

/**
 * Verifies Phase 1 DI telemetry wiring and [SovereignGraphicsRuntime] diagnostics
 * + engine-cache reset behavior.
 */
class SovereignGraphicsRuntimeTest {

    @AfterTest
    fun tearDown() {
        runCatching { stopKoin() }
        SovereignGraphicsRuntime.resetEngineCache()
    }

    @Test
    fun diagnosticsReturnsNullWhenKoinNotStarted() {
        runCatching { stopKoin() }
        assertNull(SovereignGraphicsRuntime.diagnostics())
    }

    @Test
    fun koinGraphWiresGraphicsTelemetryAndResetsCacheViaRuntime() {
        startKoin { modules(streamifyGraphicsModule) }
        val koin = KoinPlatform.getKoin()
        val governor = koin.get<TierGovernor>()
        val telemetry = koin.get<GraphicsTelemetry>()
        val engine = koin.get<SovereignGraphicsEngine>()

        // Populate locator cache, then drop via public runtime facade.
        assertSame(engine, SovereignGraphicsEngineLocator.engine())
        SovereignGraphicsRuntime.resetEngineCache()
        assertSame(engine, SovereignGraphicsEngineLocator.engine())

        // Thermal demotion updates telemetry through the DI onTierChanged bridge.
        governor.onThermalStatusChanged(ThermalStatus.MODERATE)
        val diag = assertNotNull(SovereignGraphicsRuntime.diagnostics())
        assertEquals(RenderTier.Tier3_Legacy, diag.currentTier)
        assertEquals("Tier3_EcoGlass", diag.tierLabel)
        assertFalse(diag.isFallbackActive, "RUNTIME_SHADER Tier3_EcoGlass still runs programmable optics")
        assertEquals(1L, diag.totalTierTransitions)
        assertEquals(1L, telemetry.snapshot().totalTierTransitions)
    }

    @Test
    fun diagnosticsFromClassifiesShaderLaneVsFallbackAccurately() {
        val healthyProbe = CapabilityProbe(
            apiLevel = 34,
            rendererDescription = "Adreno (TM) 740",
            runtimeShaderCompileSupported = true,
        )
        val healthyGovernor = TierGovernor(healthyProbe)
        val healthyDiag = SovereignGraphicsRuntime.diagnosticsFrom(
            probe = healthyProbe,
            governor = healthyGovernor,
            telemetry = null,
            isEngineBound = true,
        )
        assertEquals(RenderTier.Tier2_Balanced, healthyDiag.currentTier)
        assertEquals(RenderTier.Tier1_Ultra, healthyDiag.hardwareCeiling)
        assertEquals(ShaderCapability.RUNTIME_SHADER, healthyDiag.shaderCapability)
        assertFalse(healthyDiag.isFallbackActive)

        val vivoProbe = CapabilityProbe(
            apiLevel = 27,
            rendererDescription = "PowerVR Rogue GE8320",
            runtimeShaderCompileSupported = false,
        )
        val vivoGovernor = TierGovernor(vivoProbe)
        val vivoDiag = SovereignGraphicsRuntime.diagnosticsFrom(
            probe = vivoProbe,
            governor = vivoGovernor,
            telemetry = null,
            isEngineBound = true,
        )
        assertEquals(RenderTier.Tier3_Legacy, vivoDiag.currentTier)
        assertTrue(vivoDiag.isFallbackActive)

        val unboundDiag = SovereignGraphicsRuntime.diagnosticsFrom(
            probe = healthyProbe,
            governor = healthyGovernor,
            telemetry = null,
            isEngineBound = false,
        )
        assertTrue(unboundDiag.isFallbackActive)
        assertNotSame(healthyDiag, unboundDiag)
    }

    @Test
    fun runtimeCachesTierAndRefreshRateAndResetsCleanly() {
        startKoin { modules(streamifyGraphicsModule) }
        val koin = KoinPlatform.getKoin()
        val governor = koin.get<TierGovernor>()

        assertEquals(governor.currentTier, SovereignGraphicsRuntime.currentTier())
        assertEquals(governor.refreshRateHz, SovereignGraphicsRuntime.currentRefreshRateHz())

        SovereignGraphicsRuntime.reportDisplayRefreshRate(120.0)
        assertEquals(120.0, SovereignGraphicsRuntime.currentRefreshRateHz())

        SovereignGraphicsRuntime.reportAgslFault("test-fault")
        assertEquals(RenderTier.Tier3_Legacy, SovereignGraphicsRuntime.currentTier())

        stopKoin()
        SovereignGraphicsRuntime.resetEngineCache()
        assertNull(SovereignGraphicsRuntime.currentTier())
        assertEquals(TierGovernor.DEFAULT_REFRESH_RATE_HZ, SovereignGraphicsRuntime.currentRefreshRateHz())
    }

    @Test
    fun platformFrameMetricsBridgeFlagDefaultsFalseAndTogglesCleanly() {
        assertFalse(SovereignGraphicsRuntime.hasPlatformFrameMetricsBridge)
        SovereignGraphicsRuntime.hasPlatformFrameMetricsBridge = true
        assertTrue(SovereignGraphicsRuntime.hasPlatformFrameMetricsBridge)
        SovereignGraphicsRuntime.hasPlatformFrameMetricsBridge = false
        assertFalse(SovereignGraphicsRuntime.hasPlatformFrameMetricsBridge)
    }
}
