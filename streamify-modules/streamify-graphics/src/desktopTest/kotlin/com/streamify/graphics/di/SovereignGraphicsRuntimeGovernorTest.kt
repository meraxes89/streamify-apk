package com.streamify.graphics.di

import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.governor.CapabilityProbe
import com.streamify.graphics.governor.RenderTier
import com.streamify.graphics.governor.ThermalStatus
import com.streamify.graphics.governor.TierGovernor
import com.streamify.graphics.telemetry.GraphicsTelemetry
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

/**
 * Verifies Phase 5 runtime governor hooks on [SovereignGraphicsRuntime] and
 * the extended fields of [com.streamify.graphics.api.SovereignGraphicsDiagnostics].
 */
class SovereignGraphicsRuntimeGovernorTest {

    @AfterTest
    fun tearDown() {
        runCatching { stopKoin() }
        SovereignGraphicsRuntime.resetEngineCache()
    }

    private fun startDeterministicGraphicsKoin() {
        runCatching { stopKoin() }
        val testModule = module {
            single {
                CapabilityProbe(
                    apiLevel = 34,
                    rendererDescription = "Adreno (TM) 740",
                    runtimeShaderCompileSupported = true,
                )
            }
            single { GraphicsTelemetry() }
            single {
                val telemetry: GraphicsTelemetry = get()
                TierGovernor.forRefreshRate(
                    probe = get(),
                    refreshRateHz = 60.0,
                ).apply {
                    onTierChanged = { from, to ->
                        telemetry.onTierTransition(from, to)
                    }
                }
            }
        }
        startKoin { modules(testModule) }
    }

    @Test
    fun recordFramePromotesBalancedTierToUltraAndPopulatesTelemetry() {
        startDeterministicGraphicsKoin()

        val initial = assertNotNull(SovereignGraphicsRuntime.diagnostics(isFallbackIfMissing = false))
        assertEquals(RenderTier.Tier2_Balanced, initial.currentTier)

        // Invalid / pause frame timings must be ignored cleanly.
        SovereignGraphicsRuntime.recordFrame(0.0)
        SovereignGraphicsRuntime.recordFrame(-4.0)
        SovereignGraphicsRuntime.recordFrame(Double.NaN)
        SovereignGraphicsRuntime.recordFrame(Double.POSITIVE_INFINITY)
        assertEquals(0.0, assertNotNull(SovereignGraphicsRuntime.diagnostics(isFallbackIfMissing = false)).p99FrameTimeMs)

        // 120 healthy draw frames (< 8.3 ms) promote Tier 2 -> Tier 1 and record percentiles.
        repeat(120) {
            SovereignGraphicsRuntime.recordFrame(3.2)
        }

        val promoted = assertNotNull(SovereignGraphicsRuntime.diagnostics(isFallbackIfMissing = false))
        assertEquals(RenderTier.Tier1_Ultra, promoted.currentTier)
        assertEquals(RenderTier.Tier1_Ultra, SovereignGraphicsRuntime.tierFlow.value)
        assertEquals(1L, promoted.totalTierTransitions)
        assertTrue(promoted.p50FrameTimeMs > 0.0)
        assertTrue(promoted.p90FrameTimeMs > 0.0)
        assertTrue(promoted.p99FrameTimeMs > 0.0)
        assertTrue(SovereignGraphicsRuntime.allowsBlurEffects())
    }

    @Test
    fun thermalStatusAndLowPowerModeDemoteAndRecalibrateBudgets() {
        startDeterministicGraphicsKoin()

        SovereignGraphicsRuntime.reportDisplayRefreshRate(120.0)
        val hiHz = assertNotNull(SovereignGraphicsRuntime.diagnostics(isFallbackIfMissing = false))
        assertTrue(hiHz.fastFrameBudgetMs < 5.0, "120 Hz fast budget should tighten below 5 ms")
        assertTrue(hiHz.p95FrameBudgetMs < 9.0, "120 Hz P95 budget should tighten below 9 ms")

        // Low Power Mode caps ceiling at Tier 2 and pins budgets back to 60 Hz.
        SovereignGraphicsRuntime.reportLowPowerMode(true)
        val lpmDiag = assertNotNull(SovereignGraphicsRuntime.diagnostics(isFallbackIfMissing = false))
        assertTrue(lpmDiag.fastFrameBudgetMs > 8.0, "LPM should pin 60 Hz budget")
        assertTrue(lpmDiag.p95FrameBudgetMs > 16.0, "LPM should pin 60 Hz P95 budget")

        // Moderate thermal status demotes to Tier 3 Legacy and raises thermal alert telemetry.
        SovereignGraphicsRuntime.reportThermalStatus(ThermalStatus.MODERATE)
        val moderate = assertNotNull(SovereignGraphicsRuntime.diagnostics(isFallbackIfMissing = false))
        assertEquals(ThermalStatus.MODERATE, moderate.thermalStatus)
        assertEquals(RenderTier.Tier3_Legacy, moderate.currentTier)
        assertEquals(1L, moderate.totalThermalAlerts)
        assertFalse(SovereignGraphicsRuntime.allowsBlurEffects())

        // Critical thermal status demotes further to Tier 4 Safe.
        SovereignGraphicsRuntime.reportThermalStatus(ThermalStatus.CRITICAL)
        val critical = assertNotNull(SovereignGraphicsRuntime.diagnostics(isFallbackIfMissing = false))
        assertEquals(ThermalStatus.CRITICAL, critical.thermalStatus)
        assertEquals(RenderTier.Tier4_Safe, critical.currentTier)
        assertEquals(RenderTier.Tier4_Safe, SovereignGraphicsRuntime.tierFlow.value)
        assertTrue(SovereignGraphicsRuntime.isTier4Safe())
    }

    @Test
    fun safeNoOpsWhenKoinIsNotStarted() {
        runCatching { stopKoin() }
        // None of these may throw when Koin / graphics module is absent.
        SovereignGraphicsRuntime.recordFrame(4.0)
        SovereignGraphicsRuntime.reportThermalStatus(ThermalStatus.SEVERE)
        SovereignGraphicsRuntime.reportLowPowerMode(true)
        SovereignGraphicsRuntime.reportDisplayRefreshRate(120.0)
        assertFalse(SovereignGraphicsRuntime.allowsBlurEffects())
        assertFalse(SovereignGraphicsRuntime.isTier4Safe())
    }
}

private fun SovereignGraphicsRuntime.diagnostics(isFallbackIfMissing: Boolean): com.streamify.graphics.api.SovereignGraphicsDiagnostics? {
    val koin = runCatching { org.koin.mp.KoinPlatform.getKoin() }.getOrNull() ?: return null
    val probe = koin.getOrNull<CapabilityProbe>() ?: return null
    val governor = koin.getOrNull<TierGovernor>() ?: return null
    val telemetry = koin.getOrNull<GraphicsTelemetry>()
    return diagnosticsFrom(
        probe = probe,
        governor = governor,
        telemetry = telemetry,
        isEngineBound = !isFallbackIfMissing || koin.getOrNull<com.streamify.graphics.api.SovereignGraphicsEngine>() != null,
    )
}
