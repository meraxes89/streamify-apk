package com.streamify.graphics.effect

import com.streamify.graphics.engine.adapter.LiquidGlassSource
import com.streamify.graphics.governor.RenderTier

/**
 * First-class [GraphicsEffect] representation of the canonical LiquidGlassCore shader.
 */
object LiquidGlassEffect : GraphicsEffect {

    override val id: String = "com.streamify.effect.liquid_glass"

    override val name: String = "Liquid Glass Refraction"

    override val canonicalSkSl: String = LiquidGlassSource.SKSL

    override val minTier: RenderTier = RenderTier.Tier2_Balanced

    override val uniforms: List<EffectUniform> = listOf(
        EffectUniform("backdrop", UniformType.SHADER_CHILD, "Captured blurred backdrop texture"),
        EffectUniform("uSize", UniformType.FLOAT2, "Surface dimensions in physical pixels"),
        EffectUniform("uCornerRadii", UniformType.FLOAT4, "Per-corner radii (TR, BR, BL, TL) in px"),
        EffectUniform("uRimWidthPx", UniformType.FLOAT, "Optical bevel width in px"),
        EffectUniform("uRefractPx", UniformType.FLOAT, "Max inward lens displacement in px"),
        EffectUniform("uDispersion", UniformType.FLOAT, "Chromatic dispersion delta (Tier 1 only)"),
        EffectUniform("uPressProgress", UniformType.FLOAT, "Interactive press/drag depth 0..1"),
        EffectUniform("uTintColor", UniformType.FLOAT4, "Surface tint overlay color"),
        EffectUniform("uVibrancy", UniformType.FLOAT, "Luminance-preserving saturation multiplier (Kyant parity: 1.5)"),
        EffectUniform("uDarkenAmount", UniformType.FLOAT, "Adaptive luminance scrim alpha, 0..1 (Kyant parity ramp)"),
    )
}
