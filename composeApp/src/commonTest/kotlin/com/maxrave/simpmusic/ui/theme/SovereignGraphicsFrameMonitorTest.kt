package com.maxrave.simpmusic.ui.theme

import com.streamify.graphics.api.SovereignGraphicsDiagnostics
import com.streamify.graphics.governor.RenderTier
import com.streamify.graphics.governor.ShaderCapability
import com.streamify.graphics.governor.ThermalStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SovereignGraphicsFrameMonitorTest {

    @Test
    fun recordMeasuredDrawDurationNanosFiltersOutliersAndForwardsValidSamples() {
        val recorded = mutableListOf<Double>()

        // Non-positive, sub-threshold, and stall/resume gaps (> 150ms) are ignored.
        assertFalse(recordMeasuredDrawDurationNanos(0L, recorded::add))
        assertFalse(recordMeasuredDrawDurationNanos(-500_000L, recorded::add))
        assertFalse(recordMeasuredDrawDurationNanos(10_000L, recorded::add)) // 0.01ms < 0.05ms
        assertFalse(recordMeasuredDrawDurationNanos(250_000_000L, recorded::add)) // 250ms > 150ms
        assertTrue(recorded.isEmpty())

        // Valid rendered draw durations reach the runtime sink in milliseconds.
        assertTrue(recordMeasuredDrawDurationNanos(3_500_000L, recorded::add)) // 3.5ms
        assertTrue(recordMeasuredDrawDurationNanos(18_250_000L, recorded::add)) // 18.25ms
        assertEquals(listOf(3.5, 18.25), recorded)
    }

    @Test
    fun diagnosticsSubtitleSurfacesThermalStatusAndP99WhenRecorded() {
        val diagnostics = SovereignGraphicsDiagnostics(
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
        )

        val subtitle = SovereignGraphicsBetaController.formatDiagnosticsSubtitle(
            baseDescription = "Beta toggle",
            diagnostics = diagnostics,
            betaEnabled = true,
            remoteKilled = false,
        )

        assertTrue(subtitle.contains("thermal=LIGHT"))
        assertTrue(subtitle.contains("transitions=2"))
        assertTrue(subtitle.contains("p99=11.4ms"))
    }
}
