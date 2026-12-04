package com.streamify.graphics.governor

import kotlin.test.Test
import kotlin.test.assertEquals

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
        repeat(TierGovernor.WARMUP_FRAME_COUNT) { governor.onFrameRendered(3.0) }

        // First bad 60-frame window (> 7.2ms P90) -> holds Tier2
        repeat(TierGovernor.P95_WINDOW_FRAMES) { governor.onFrameRendered(12.0) }
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)

        // Second consecutive bad 60-frame window -> steps down to Tier3_Legacy
        repeat(TierGovernor.P95_WINDOW_FRAMES) { governor.onFrameRendered(12.0) }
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
