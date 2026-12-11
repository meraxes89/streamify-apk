package com.maxrave.simpmusic.ui.theme

import com.streamify.graphics.api.SovereignGraphicsDiagnostics
import com.streamify.graphics.governor.FrameTimingSource
import com.streamify.graphics.governor.RenderTier
import com.streamify.graphics.governor.ShaderCapability
import com.streamify.graphics.governor.ThermalStatus
import com.streamify.graphics.governor.TimingFallbackMode
import com.streamify.graphics.governor.WorkloadBottleneck
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SovereignGraphicsFrameMonitorTest {

    @Test
    fun recordMeasuredCpuDrawDurationNanosFiltersOutliersAndForwardsValidSamples() {
        val recorded = mutableListOf<Double>()

        // Non-positive and stall/resume gaps (> 150ms) are ignored.
        assertFalse(recordMeasuredCpuDrawDurationNanos(0L, recorded::add))
        assertFalse(recordMeasuredCpuDrawDurationNanos(-500_000L, recorded::add))
        assertFalse(recordMeasuredCpuDrawDurationNanos(250_000_000L, recorded::add)) // 250ms > 150ms
        assertTrue(recorded.isEmpty())

        // Fast cached frames and valid rendered CPU draw durations reach the CPU-draw sink in ms.
        assertTrue(recordMeasuredCpuDrawDurationNanos(10_000L, recorded::add)) // 0.01ms
        assertTrue(recordMeasuredCpuDrawDurationNanos(3_500_000L, recorded::add)) // 3.5ms
        assertTrue(recordMeasuredCpuDrawDurationNanos(18_250_000L, recorded::add)) // 18.25ms
        assertEquals(listOf(0.01, 3.5, 18.25), recorded)
    }

    @Test
    fun buildPlatformFrameMetricsSampleSeparatesCpuDrawFromTotalAndGpuDuration() {
        // First draw frame and invalid/stall durations are dropped cleanly.
        assertNull(
            buildPlatformFrameMetricsSample(
                totalDurationNanos = 12_000_000L,
                cpuDrawDurationNanos = 3_000_000L,
                gpuDurationNanos = 8_000_000L,
                isFirstDrawFrame = true,
            ),
        )
        assertNull(
            buildPlatformFrameMetricsSample(
                totalDurationNanos = 0L,
                cpuDrawDurationNanos = 2_000_000L,
                gpuDurationNanos = 1_000_000L,
            ),
        )
        assertNull(
            buildPlatformFrameMetricsSample(
                totalDurationNanos = 200_000_000L,
                cpuDrawDurationNanos = 2_000_000L,
                gpuDurationNanos = 1_000_000L,
            ),
        )

        val api31Sample = assertNotNull(
            buildPlatformFrameMetricsSample(
                totalDurationNanos = 20_000_000L,
                cpuDrawDurationNanos = 3_000_000L,
                gpuDurationNanos = 17_000_000L,
            ),
        )
        assertEquals(FrameTimingSource.PLATFORM_FRAME_METRICS, api31Sample.source)
        assertEquals(20.0, api31Sample.framePacingMs)
        assertEquals(3.0, api31Sample.cpuDrawDurationMs)
        assertEquals(17.0, api31Sample.gpuExecutionMs)

        // Pre-API 31 or drivers reporting 0/negative GPU duration preserve null GPU metric.
        val api27Sample = assertNotNull(
            buildPlatformFrameMetricsSample(
                totalDurationNanos = 14_500_000L,
                cpuDrawDurationNanos = 4_000_000L,
                gpuDurationNanos = -1L,
            ),
        )
        assertEquals(14.5, api27Sample.framePacingMs)
        assertEquals(4.0, api27Sample.cpuDrawDurationMs)
        assertNull(api27Sample.gpuExecutionMs)
    }

    @Test
    fun buildPresentationPacingSampleFeedsCpuDrawWhenCadenceHeldAndDeltaWhenDropped() {
        // Cadence held at 120 Hz (delta == period): pacing is the measured CPU draw.
        val held =
            assertNotNull(
                buildPresentationPacingSample(
                    tickDeltaMs = 8.3,
                    drewSinceLastTick = true,
                    lastCpuDrawMs = 3.5,
                    periodMs = 8.3,
                ),
            )
        assertEquals(FrameTimingSource.PRESENTATION_PACING, held.source)
        assertEquals(3.5, held.framePacingMs)
        assertEquals(3.5, held.cpuDrawDurationMs)
        assertNull(held.gpuExecutionMs)

        // Just under the 1.5x drop threshold still counts as cadence held.
        val atThreshold =
            assertNotNull(
                buildPresentationPacingSample(
                    tickDeltaMs = 12.0,
                    drewSinceLastTick = true,
                    lastCpuDrawMs = 3.5,
                    periodMs = 8.3,
                ),
            )
        assertEquals(3.5, atThreshold.framePacingMs)

        // Cadence broken (3 dropped periods): pacing is the raw delta even though
        // CPU draw was fast — this is the GPU-bound evidence that must demote.
        val dropped =
            assertNotNull(
                buildPresentationPacingSample(
                    tickDeltaMs = 24.9,
                    drewSinceLastTick = true,
                    lastCpuDrawMs = 3.5,
                    periodMs = 8.3,
                ),
            )
        assertEquals(24.9, dropped.framePacingMs)
        assertEquals(3.5, dropped.cpuDrawDurationMs)
    }

    @Test
    fun buildPresentationPacingSampleRejectsIdleTicksGapsAndInvalidInputs() {
        // Idle/static screen: no draw since the previous tick feeds nothing.
        assertNull(
            buildPresentationPacingSample(
                tickDeltaMs = 8.3,
                drewSinceLastTick = false,
                lastCpuDrawMs = 3.5,
                periodMs = 8.3,
            ),
        )
        // Hidden/background gaps and invalid deltas are rejected.
        for (deltaMs in listOf(0.0, -1.0, 100.1, 5_000.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertNull(
                buildPresentationPacingSample(
                    tickDeltaMs = deltaMs,
                    drewSinceLastTick = true,
                    lastCpuDrawMs = 3.5,
                    periodMs = 8.3,
                ),
                "deltaMs=$deltaMs",
            )
        }
        // Missing/invalid CPU draw measurement cannot stand in as pacing.
        for (cpuMs in listOf<Double?>(null, 0.0, -1.0, Double.NaN)) {
            assertNull(
                buildPresentationPacingSample(
                    tickDeltaMs = 8.3,
                    drewSinceLastTick = true,
                    lastCpuDrawMs = cpuMs,
                    periodMs = 8.3,
                ),
                "cpuMs=$cpuMs",
            )
        }
        // Unknown period falls back to 60 Hz instead of dividing by zero.
        val fallbackPeriod =
            assertNotNull(
                buildPresentationPacingSample(
                    tickDeltaMs = 16.7,
                    drewSinceLastTick = true,
                    lastCpuDrawMs = 4.0,
                    periodMs = 0.0,
                ),
            )
        assertEquals(4.0, fallbackPeriod.framePacingMs)
    }

    @Test
    fun presentationPacingProbePublishesCpuDrawBeforeCount() {
        val countBefore = PresentationPacingProbe.drawCount
        PresentationPacingProbe.noteDraw(2.5)
        assertEquals(countBefore + 1, PresentationPacingProbe.drawCount)
        assertEquals(2.5, PresentationPacingProbe.lastCpuDrawMs)
    }

    @Test
    fun diagnosticsSubtitleSeparatesFramePacingCpuDrawAndFallbackMode() {
        val instrumentedDiagnostics = SovereignGraphicsDiagnostics(
            currentTier = RenderTier.Tier2_Balanced,
            hardwareCeiling = RenderTier.Tier1_Ultra,
            shaderCapability = ShaderCapability.RUNTIME_SHADER,
            rendererDescription = "Vulkan/Skia",
            runtimeShaderCompileSupported = true,
            compileProbeFailureReason = null,
            isEngineBound = true,
            isFallbackActive = false,
            totalTierTransitions = 2L,
            totalThermalAlerts = 1L,
            thermalStatus = ThermalStatus.LIGHT,
            p99FrameTimeMs = 11.4,
            timingSource = FrameTimingSource.PLATFORM_FRAME_METRICS,
            fallbackMode = TimingFallbackMode.NONE,
            lastBottleneck = WorkloadBottleneck.GPU_OR_PRESENTATION_BOUND,
            cpuDrawP99Ms = 2.8,
            gpuP99Ms = 9.2,
        )

        val subtitle = SovereignGraphicsBetaController.formatDiagnosticsSubtitle(
            baseDescription = "Beta toggle",
            diagnostics = instrumentedDiagnostics,
            betaEnabled = true,
            remoteKilled = false,
        )

        assertTrue(subtitle.contains("thermal=LIGHT"))
        assertTrue(subtitle.contains("transitions=2"))
        assertTrue(subtitle.contains("frame-p99=11.4ms"))
        assertTrue(subtitle.contains("cpu-draw-p99=2.8ms"))
        assertTrue(subtitle.contains("gpu-p99=9.2ms"))
        assertTrue(subtitle.contains("timing=PLATFORM_FRAME_METRICS"))
        assertTrue(subtitle.contains("bottleneck=GPU_OR_PRESENTATION_BOUND"))

        val fallbackDiagnostics = instrumentedDiagnostics.copy(
            p99FrameTimeMs = 0.0,
            gpuP99Ms = 0.0,
            timingSource = FrameTimingSource.CPU_DRAW_TRAVERSAL_ONLY,
            fallbackMode = TimingFallbackMode.CONSERVATIVE_HOLD,
            lastBottleneck = WorkloadBottleneck.NONE,
        )
        val fallbackSubtitle = SovereignGraphicsBetaController.formatDiagnosticsSubtitle(
            baseDescription = "Beta toggle",
            diagnostics = fallbackDiagnostics,
            betaEnabled = true,
        )
        assertFalse(fallbackSubtitle.contains("frame-p99="))
        assertTrue(fallbackSubtitle.contains("cpu-draw-p99=2.8ms"))
        assertTrue(fallbackSubtitle.contains("timing=cpu-fallback-hold"))
    }
}
