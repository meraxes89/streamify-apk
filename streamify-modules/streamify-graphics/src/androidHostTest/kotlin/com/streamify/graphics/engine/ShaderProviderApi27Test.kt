package com.streamify.graphics.engine

import android.os.Build
import com.streamify.graphics.engine.adapter.ShaderTierLadder
import com.streamify.graphics.governor.RenderTier
import com.streamify.graphics.governor.ShaderCapability
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * Job 2 of docs/gpu/CI_TESTING_SPEC.md (#631): the Android 8.1 / API 27
 * (Vivo 1712 profile) class-loading gate. The desktop-lane
 * `ShaderTierLadderTest` pins the *decision* (API 27 → Tier 3 scrim, zero
 * shader programs); this host test pins the *linking* half — touching
 * [ShaderProvider] at SDK 27 must never resolve `RuntimeShader` (API 33+)
 * or `RenderEffect` (API 31+) classes, so no `NoClassDefFoundError` can
 * surface on a real API 27 process.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27], manifest = Config.NONE)
class ShaderProviderApi27Test {
    @Test
    fun api27ProbeClassifiesFixedFunctionWithTier3Ceiling() {
        assertEquals(27, Build.VERSION.SDK_INT)
        val probe = ShaderProvider.probe()
        assertEquals(27, probe.apiLevel)
        assertEquals(ShaderCapability.FIXED_FUNCTION, probe.shaderCapability)
        assertEquals(RenderTier.Tier3_Legacy, probe.hardwareCeiling)
    }

    @Test
    fun api27EngineForTier3IsTheZeroShaderScrimEngine() {
        val engine = ShaderProvider.engineFor(RenderTier.Tier3_Legacy)
        assertSame(AcrylicScrimGlassEngine, engine)
    }

    @Test
    fun api27EngineForHigherTiersDegradesToScrimWithoutLinkingShaderClasses() {
        // Even a Tier 1 request must degrade to the scrim lane at API 27:
        // the ladder maps FIXED_FUNCTION to ACRYLIC_SCRIM for every tier.
        assertSame(AcrylicScrimGlassEngine, ShaderProvider.engineFor(RenderTier.Tier1_Ultra))
        assertSame(AcrylicScrimGlassEngine, ShaderProvider.engineFor(RenderTier.Tier2_Balanced))
    }

    @Test
    fun api27PlanAllocatesZeroGpuShaderPrograms() {
        val plan = ShaderTierLadder.bestPlanFor(apiLevel = 27)
        assertEquals(RenderTier.Tier3_Legacy, plan.tier)
        assertEquals(0, plan.shaderProgramCount)
    }
}