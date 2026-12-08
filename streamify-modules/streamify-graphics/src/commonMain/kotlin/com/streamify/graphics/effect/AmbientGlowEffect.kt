package com.streamify.graphics.effect

import com.streamify.graphics.engine.adapter.AgslDialect
import com.streamify.graphics.governor.RenderTier

/**
 * Registered [GraphicsEffect] rendering a smooth vertical + radial ambient tint
 * wash for player backdrops via `Modifier.weftShaderDraw(...)`.
 *
 * Runs at [RenderTier.Tier2_Balanced] or higher; Tier 3/4 and compile failures
 * degrade cleanly to `fallbackColor` / gradient draw.
 */
object AmbientGlowEffect : GraphicsEffect {

    const val ID: String = "com.streamify.effect.ambient_glow"

    override val id: String = ID

    override val name: String = "Ambient Backdrop Glow"

    override val canonicalSkSl: String = AmbientGlowSource.SKSL

    val canonicalAgsl: String by lazy { AgslDialect.transpile(AmbientGlowSource.SKSL) }

    override val minTier: RenderTier = RenderTier.Tier2_Balanced

    override val uniforms: List<EffectUniform> = listOf(
        EffectUniform("resolution", UniformType.FLOAT2, "Surface size in physical pixels"),
        EffectUniform("topColor", UniformType.FLOAT4, "Top gradient tint color"),
        EffectUniform("bottomColor", UniformType.FLOAT4, "Bottom gradient tint color"),
        EffectUniform("alphaScale", UniformType.FLOAT, "Overall wash opacity multiplier"),
    )
}
