package com.streamify.graphics.di

import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.governor.CapabilityProbe
import com.streamify.graphics.governor.FrameTimingSample
import com.streamify.graphics.governor.FrameTimingSource
import com.streamify.graphics.governor.RenderTier
import com.streamify.graphics.governor.ThermalStatus
import com.streamify.graphics.governor.TierGovernor
import com.streamify.graphics.governor.TimingFallbackMode
import com.streamify.graphics.governor.WorkloadBottleneck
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
    fun recordFramePacingPromotesWhileCpuDrawAloneHoldsConservativeFallback() {
        startDeterministicGraphicsKoin()

        val initial = assertNotNull(SovereignGraphicsRuntime.diagnostics(isFallbackIfMissing = false))
        assertEquals(RenderTier.Tier2_Balanced, initial.currentTier)
        assertEquals(TimingFallbackMode.CONSERVATIVE_HOLD, initial.fallbackMode)

        // Invalid / pause frame timings must be ignored cleanly.
        SovereignGraphicsRuntime.recordFramePacing(0.0)
        SovereignGraphicsRuntime.recordFramePacing(-4.0)
        SovereignGraphicsRuntime.recordFramePacing(Double.NaN)
        SovereignGraphicsRuntime.recordFramePacing(Double.POSITIVE_INFINITY)
        SovereignGraphicsRuntime.recordCpuDrawDuration(0.0)
        SovereignGraphicsRuntime.recordCpuDrawDuration(-2.0)
        assertEquals(0.0, assertNotNull(SovereignGraphicsRuntime.diagnostics(isFallbackIfMissing = false)).p99FrameTimeMs)

        // 150 fast CPU draw passes must NOT promote Tier 2 -> Tier 1 and must NOT populate frameP99.
        repeat(150) {
            SovereignGraphicsRuntime.recordCpuDrawDuration(2.5)
        }
        val cpuOnly = assertNotNull(SovereignGraphicsRuntime.diagnostics(isFallbackIfMissing = false))
        assertEquals(RenderTier.Tier2_Balanced, cpuOnly.currentTier)
        assertEquals(TimingFallbackMode.CONSERVATIVE_HOLD, cpuOnly.fallbackMode)
        assertEquals(0.0, cpuOnly.p99FrameTimeMs)
        assertTrue(cpuOnly.cpuDrawP99Ms > 0.0)

        // 120 genuine fast frame-pacing samples (< 8.3 ms) promote Tier 2 -> Tier 1.
        repeat(120) {
            SovereignGraphicsRuntime.recordFramePacing(
                FrameTimingSample(
                    framePacingMs = 3.2,
                    cpuDrawDurationMs = 1.8,
                    gpuExecutionMs = 1.2,
                    source = FrameTimingSource.PLATFORM_FRAME_METRICS,
                ),
            )
        }

        val promoted = assertNotNull(SovereignGraphicsRuntime.diagnostics(isFallbackIfMissing = false))
        assertEquals(RenderTier.Tier1_Ultra, promoted.currentTier)
        assertEquals(RenderTier.Tier1_Ultra, SovereignGraphicsRuntime.tierFlow.value)
        assertEquals(TimingFallbackMode.NONE, promoted.fallbackMode)
        assertEquals(FrameTimingSource.PLATFORM_FRAME_METRICS, promoted.timingSource)
        assertEquals(1L, promoted.totalTierTransitions)
        assertTrue(promoted.p50FrameTimeMs > 0.0)
        assertTrue(promoted.p90FrameTimeMs > 0.0)
        assertTrue(promoted.p99FrameTimeMs > 0.0)
        assertTrue(promoted.gpuP99Ms > 0.0)
        assertTrue(SovereignGraphicsRuntime.allowsBlurEffects())
    }

    @Test
    fun lowCpuDrawWithOverBudgetFramePacingDemotesInsteadOfPromoting() {
        startDeterministicGraphicsKoin()

        repeat(60) {
            SovereignGraphicsRuntime.recordFramePacing(
                FrameTimingSample(
                    framePacingMs = 20.0,
                    cpuDrawDurationMs = 2.5,
                    gpuExecutionMs = 17.5,
                    source = FrameTimingSource.PLATFORM_FRAME_METRICS,
                ),
            )
        }

        val diag = assertNotNull(SovereignGraphicsRuntime.diagnostics(isFallbackIfMissing = false))
        assertEquals(RenderTier.Tier3_Legacy, diag.currentTier)
        assertEquals(WorkloadBottleneck.GPU_OR_PRESENTATION_BOUND, diag.lastBottleneck)
        assertTrue(diag.p99FrameTimeMs >= 20.0)
        assertTrue(diag.cpuDrawP99Ms in 2.0..3.0)
    }

    @Test
    fun cpuBoundFrameWithFastGpuIsAttributedWithoutFalseDemotion() {
        startDeterministicGraphicsKoin()

        repeat(120) {
            SovereignGraphicsRuntime.recordFramePacing(
                FrameTimingSample(
                    framePacingMs = 3.5,
                    cpuDrawDurationMs = 1.5,
                    gpuExecutionMs = 1.5,
                    source = FrameTimingSource.PLATFORM_FRAME_METRICS,
                ),
            )
        }
        assertEquals(RenderTier.Tier1_Ultra, SovereignGraphicsRuntime.currentTier())

        repeat(65) {
            SovereignGraphicsRuntime.recordFramePacing(
                FrameTimingSample(
                    framePacingMs = 19.5,
                    cpuDrawDurationMs = 17.5,
                    gpuExecutionMs = 2.0,
                    source = FrameTimingSource.PLATFORM_FRAME_METRICS,
                ),
            )
        }

        val diag = assertNotNull(SovereignGraphicsRuntime.diagnostics(isFallbackIfMissing = false))
        assertEquals(RenderTier.Tier1_Ultra, diag.currentTier)
        assertEquals(WorkloadBottleneck.CPU_BOUND, diag.lastBottleneck)
        assertTrue(diag.cpuDrawP99Ms >= 17.0)
        assertTrue(diag.gpuP99Ms <= 2.5)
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
        SovereignGraphicsRuntime.recordCpuDrawDuration(3.0)
        SovereignGraphicsRuntime.recordFramePacing(4.0)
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
