package com.streamify.graphics.effect

import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.di.streamifyGraphicsModule
import com.streamify.graphics.engine.adapter.AgslDialect
import com.streamify.graphics.governor.RenderTier
import com.streamify.graphics.governor.ThermalStatus
import com.streamify.graphics.governor.TierGovernor
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.Surface
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.mp.KoinPlatform

/**
 * Phase 3 gates for [AmbientGlowEffect] and [SovereignGraphicsRuntime] blur/tier helpers.
 */
class AmbientGlowEffectTest {

    @AfterTest
    fun tearDown() {
        runCatching { stopKoin() }
        SovereignGraphicsRuntime.resetEngineCache()
    }

    @Test
    fun ambientGlowRegisteredAndCanonicalSkslMatchesResource() {
        val registered = assertNotNull(GraphicsEffectRegistry.get(AmbientGlowEffect.ID))
        assertEquals(RenderTier.Tier2_Balanced, registered.minTier)

        val resource = File("src/commonMain/resources/shaders/AmbientGlow.sksl")
        if (resource.exists()) {
            assertEquals(resource.readText(), AmbientGlowEffect.canonicalSkSl)
        }
    }

    @Test
    fun ambientGlowPassesAgslDialectAndRendersThroughSkiaRuntimeEffect() {
        AgslDialect.validateAgslCompatible(AmbientGlowEffect.canonicalSkSl)
        val agsl = AmbientGlowEffect.transpileToAgsl()
        assertTrue(agsl.contains("uniform float4"))
        assertFalse(agsl.contains("uniform half4"))

        for (source in listOf(AmbientGlowEffect.canonicalSkSl, agsl)) {
            val effect = RuntimeEffect.makeForShader(source)
            val builder = RuntimeShaderBuilder(effect).apply {
                uniform("resolution", 64f, 64f)
                uniform("topColor", 0.9f, 0.2f, 0.3f, 1.0f)
                uniform("bottomColor", 0.1f, 0.1f, 0.15f, 1.0f)
                uniform("alphaScale", 0.62f)
            }
            val surface = Surface.makeRasterN32Premul(64, 64)
            surface.canvas.drawRect(
                Rect.makeWH(64f, 64f),
                Paint().apply { shader = builder.makeShader() },
            )
            val snap = surface.makeImageSnapshot()
            assertEquals(64, snap.width)
            assertEquals(64, snap.height)
            snap.close()
            surface.close()
            effect.close()
        }
    }

    @Test
    fun runtimeBlurAndTier4ChecksTrackGovernorTransitions() {
        runCatching { stopKoin() }
        assertFalse(SovereignGraphicsRuntime.allowsBlurEffects())
        assertFalse(SovereignGraphicsRuntime.isTier4Safe())

        startKoin { modules(streamifyGraphicsModule) }
        val governor = KoinPlatform.getKoin().get<TierGovernor>()
        assertTrue(SovereignGraphicsRuntime.allowsBlurEffects())
        assertFalse(SovereignGraphicsRuntime.isTier4Safe())

        governor.onThermalStatusChanged(ThermalStatus.MODERATE)
        assertFalse(SovereignGraphicsRuntime.allowsBlurEffects())
        assertFalse(SovereignGraphicsRuntime.isTier4Safe())

        governor.onThermalStatusChanged(ThermalStatus.CRITICAL)
        assertFalse(SovereignGraphicsRuntime.allowsBlurEffects())
        assertTrue(SovereignGraphicsRuntime.isTier4Safe())
    }
}
