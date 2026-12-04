package com.streamify.graphics.governor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TierGovernorPhase4Test {

    private fun shaderProbe(apiLevel: Int = 34) = CapabilityProbe(
        apiLevel = apiLevel,
        rendererDescription = "Adreno (TM) 613",
        runtimeShaderCompileSupported = true,
    )

    @Test
    fun warmupShieldIgnoresInitial25ColdStartFrames() {
        val governor = TierGovernor.forRefreshRate(shaderProbe(), refreshRateHz = 120.0)
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)

        // 25 slow cold-start frames must NOT trigger demotion
        repeat(TierGovernor.WARMUP_FRAME_COUNT) {
            governor.onFrameRendered(25.0)
        }
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)
    }

    @Test
    fun demotionRequiresTwoConsecutiveBad60FrameP90Windows() {
        val governor = TierGovernor.forRefreshRate(shaderProbe(), refreshRateHz = 120.0)
        // Calibrate as HIGH_REFRESH_GPU on fast post-warmup frames
        repeat(TierGovernor.WARMUP_FRAME_COUNT + TierGovernor.CALIBRATION_WINDOW_FRAMES) {
            governor.onFrameRendered(3.0)
        }
        assertEquals(DisplayCadenceClass.HIGH_REFRESH_GPU, governor.cadenceClass)

        // First bad 60-frame window (> 7.17ms P90) -> holds Tier2
        repeat(TierGovernor.P95_WINDOW_FRAMES) { governor.onFrameRendered(12.0) }
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)

        // Second consecutive bad 60-frame window -> steps down to Tier3_Legacy
        repeat(TierGovernor.P95_WINDOW_FRAMES) { governor.onFrameRendered(12.0) }
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
    }

    @Test
    fun standard60OnHrrCalibratesBudgetForAdreno613At120Hz() {
        val governor = TierGovernor.forRefreshRate(shaderProbe(), refreshRateHz = 120.0)
        repeat(TierGovernor.WARMUP_FRAME_COUNT) { governor.onFrameRendered(15.0) }
        // 60 calibration frames with GPU P50 = 10.0 ms (> 6.0 ms threshold)
        repeat(TierGovernor.CALIBRATION_WINDOW_FRAMES) {
            governor.onFrameTiming(
                FrameTimingSample(
                    framePacingMs = 12.0,
                    cpuDrawDurationMs = 2.0,
                    gpuExecutionMs = 10.0,
                    source = FrameTimingSource.PLATFORM_FRAME_METRICS,
                ),
            )
        }
        assertEquals(DisplayCadenceClass.STANDARD_60_ON_HRR, governor.cadenceClass)
        assertTrue(governor.p95FrameBudgetMs > 14.0, "Expected ~14.33 ms budget, got ${governor.p95FrameBudgetMs}")

        // 12.0 ms sustained frames stay comfortably in Tier2_Balanced (no 7.1 ms cliff!)
        repeat(TierGovernor.P95_WINDOW_FRAMES * TierGovernor.DEMOTE_CONSECUTIVE_WINDOWS) {
            governor.onFrameRendered(12.0)
        }
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)

        // Exceeding the calibrated 14.33 ms budget for 2 windows demotes cleanly
        repeat(TierGovernor.P95_WINDOW_FRAMES * TierGovernor.DEMOTE_CONSECUTIVE_WINDOWS) {
            governor.onFrameRendered(18.0)
        }
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
    }

    @Test
    fun singleGcSpikeDoesNotResetP90PromotionWindow() {
        val governor = TierGovernor.forRefreshRate(shaderProbe(), refreshRateHz = 120.0)
        repeat(TierGovernor.WARMUP_FRAME_COUNT) { governor.onFrameRendered(3.0) }

        // 89 fast frames (< 4.8ms) + 1 GC spike (14ms) -> P90 is still <= 4.8ms -> promotes!
        repeat(TierGovernor.PROMOTION_WINDOW_FRAMES - 1) {
            governor.onFrameRendered(3.2)
        }
        governor.onFrameRendered(14.0)
        assertEquals(RenderTier.Tier1_Ultra, governor.currentTier)
    }

    @Test
    fun batterySaverDropsDirectlyToTier4SafeAndBlocksPromotion() {
        val governor = TierGovernor.forRefreshRate(shaderProbe(), refreshRateHz = 120.0)
        governor.onLowPowerModeEnabled(true)
        assertEquals(RenderTier.Tier4_Safe, governor.currentTier)

        repeat(TierGovernor.WARMUP_FRAME_COUNT + TierGovernor.PROMOTION_WINDOW_FRAMES) {
            governor.onFrameRendered(2.0)
        }
        assertEquals(RenderTier.Tier4_Safe, governor.currentTier)
    }

    @Test
    fun agslFaultLatchCapsSessionAtTier3Legacy() {
        val governor = TierGovernor.forRefreshRate(shaderProbe(), refreshRateHz = 120.0)
        governor.onAgslFault("test fault")
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)

        repeat(TierGovernor.WARMUP_FRAME_COUNT + TierGovernor.HYSTERESIS_FRAME_COUNT + TierGovernor.PROMOTION_WINDOW_FRAMES) {
            governor.onFrameRendered(2.0)
        }
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
    }

    @Test
    fun softwareRasterizerLatchLocksAtTier4Safe() {
        val governor = TierGovernor.forRefreshRate(shaderProbe(), refreshRateHz = 60.0)
        governor.onSoftwareRasterizerDetected("SwiftShader Device")
        assertEquals(RenderTier.Tier4_Safe, governor.currentTier)
    }
}
