package com.streamify.graphics.di

import com.streamify.graphics.governor.CapabilityProbe
import com.streamify.graphics.governor.RenderTier
import com.streamify.graphics.governor.ThermalStatus
import com.streamify.graphics.governor.TierGovernor
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Tier-dispatch pinning gate (#552): a glass request recorded at a pinned
 * composition tier must dispatch to that tier's engine even when the
 * governor has since transitioned, so crop recording and shader evaluation
 * never mix two tier lanes in one frame.
 */
class TierGovernedDispatchTest {

    private fun tier1CapableProbe() = CapabilityProbe(
        apiLevel = 34,
        rendererDescription = "Adreno (TM) 750",
        runtimeShaderCompileSupported = true,
    )

    /** Cold-starts at Tier2, then synchronously thermal-demotes to Tier3. */
    private fun governorDemotedToTier3(): TierGovernor {
        val governor = TierGovernor(tier1CapableProbe())
        assertEquals(RenderTier.Tier2_Balanced, governor.currentTier)
        governor.onThermalStatusChanged(ThermalStatus.MODERATE)
        assertEquals(RenderTier.Tier3_Legacy, governor.currentTier)
        return governor
    }

    @Test
    fun pinnedTierWinsOverLiveGovernorTier() {
        val governor = governorDemotedToTier3()

        assertEquals(
            RenderTier.Tier2_Balanced,
            resolveGlassDispatchTier(
                pinnedTier = RenderTier.Tier2_Balanced,
                liveTier = governor.currentTier,
            ),
        )
        assertEquals(
            RenderTier.Tier1_Ultra,
            resolveGlassDispatchTier(
                pinnedTier = RenderTier.Tier1_Ultra,
                liveTier = governor.currentTier,
            ),
        )
        assertEquals(
            RenderTier.Tier4_Safe,
            resolveGlassDispatchTier(
                pinnedTier = RenderTier.Tier4_Safe,
                liveTier = governor.currentTier,
            ),
        )
    }

    @Test
    fun unpinnedRequestFollowsLiveGovernorTier() {
        val governor = governorDemotedToTier3()

        assertEquals(
            RenderTier.Tier3_Legacy,
            resolveGlassDispatchTier(
                pinnedTier = null,
                liveTier = governor.currentTier,
            ),
        )
    }
}
