package com.streamify.graphics.governor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GpuProfileClassifierTest {

    @Test
    fun `mali g57 mc2 on 2560x1600 at 90hz clamps to tier 3 with scroll fast path`() {
        val rec = GpuProfileClassifier.classify(
            rendererDescription = "Mali-G57 MC2",
            pixelCount = 2560L * 1600L,
            refreshRateHz = 90.0,
            apiLevel = 36,
        )
        assertEquals(GpuBandClass.MID_TIER_BANDWIDTH_CONSTRAINED, rec.bandClass)
        assertTrue(rec.workload.isHighPixelRate)
        assertEquals(RenderTier.Tier3_Legacy, rec.ceilingTier)
        assertTrue(rec.preferScrollFastPath)
    }

    @Test
    fun `mali g57 mc2 on 1080p at 60hz allows tier 1 ceiling with scroll fast path`() {
        val rec = GpuProfileClassifier.classify(
            rendererDescription = "Mali-G57 MC2",
            pixelCount = 1080L * 2400L,
            refreshRateHz = 60.0,
            apiLevel = 34,
        )
        assertEquals(GpuBandClass.MID_TIER_BANDWIDTH_CONSTRAINED, rec.bandClass)
        assertFalse(rec.workload.isHighPixelRate)
        assertEquals(RenderTier.Tier1_Ultra, rec.ceilingTier)
        assertTrue(rec.preferScrollFastPath)
    }

    @Test
    fun `flagship adreno 750 keeps tier 1 ultra ceiling`() {
        val rec = GpuProfileClassifier.classify(
            rendererDescription = "Adreno (TM) 750",
            pixelCount = 1440L * 3120L,
            refreshRateHz = 120.0,
            apiLevel = 35,
        )
        assertEquals(GpuBandClass.FLAGSHIP_OR_DESKTOP, rec.bandClass)
        assertEquals(RenderTier.Tier1_Ultra, rec.ceilingTier)
        assertFalse(rec.preferScrollFastPath)
    }

    @Test
    fun `entry gpus and api 26_30 clamp to tier 3 legacy`() {
        val adreno610 = GpuProfileClassifier.classify("Adreno (TM) 610", 1080L * 2400L, 60.0, 33)
        val powerVr = GpuProfileClassifier.classify("PowerVR Rogue GE8320", 720L * 1600L, 60.0, 31)
        val legacyApi = GpuProfileClassifier.classify("Adreno (TM) 640", 1080L * 2400L, 60.0, 28)
        assertEquals(RenderTier.Tier3_Legacy, adreno610.ceilingTier)
        assertEquals(RenderTier.Tier3_Legacy, powerVr.ceilingTier)
        assertEquals(RenderTier.Tier3_Legacy, legacyApi.ceilingTier)
    }

    @Test
    fun `software rasterizer pins to tier 4 safe`() {
        val rec = GpuProfileClassifier.classify("Android Emulator (SwiftShader)", 1080L * 1920L, 60.0, 34)
        assertEquals(GpuBandClass.SOFTWARE, rec.bandClass)
        assertEquals(RenderTier.Tier4_Safe, rec.ceilingTier)
    }

    @Test
    fun `governor clamps immediately when display workload and mali g57 mc2 are reported`() {
        val probe = CapabilityProbe(
            apiLevel = 36,
            rendererDescription = "",
            runtimeShaderCompileSupported = true,
        )
        val governor = TierGovernor.forRefreshRate(probe, refreshRateHz = 90.0)
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)

        governor.onDisplayWorkloadChanged(2560L * 1600L, 90.0)
        governor.onGpuRendererDetected("Mali-G57 MC2")

        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
        assertTrue(governor.preferScrollFastPath)
    }

    @Test
    fun `sustained over budget gpu frames demote across two 60 frame windows`() {
        val probe = CapabilityProbe(
            apiLevel = 35,
            rendererDescription = "Adreno (TM) 750",
            runtimeShaderCompileSupported = true,
        )
        val governor = TierGovernor.forRefreshRate(probe, refreshRateHz = 90.0)
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)

        // Pass warmup (25 frames)
        repeat(TierGovernor.WARMUP_FRAME_COUNT) {
            governor.onFrameTiming(
                FrameTimingSample(
                    framePacingMs = 11.0,
                    cpuDrawDurationMs = 2.0,
                    gpuExecutionMs = 4.0,
                    source = FrameTimingSource.PLATFORM_FRAME_METRICS,
                ),
            )
        }
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)

        // Feed 2 consecutive bad 60-frame windows (> 9.55ms budget at 90Hz)
        repeat(TierGovernor.P95_WINDOW_FRAMES * TierGovernor.DEMOTE_CONSECUTIVE_WINDOWS) {
            governor.onFrameTiming(
                FrameTimingSample(
                    framePacingMs = 15.0,
                    cpuDrawDurationMs = 2.0,
                    gpuExecutionMs = 13.0,
                    source = FrameTimingSource.PLATFORM_FRAME_METRICS,
                ),
            )
        }
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
    }
}
