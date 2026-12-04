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

    override val minTier: RenderTier = RenderTier.Tier3_Legacy

    override val uniforms: List<EffectUniform> = listOf(
        EffectUniform("backdrop", UniformType.SHADER_CHILD, "Captured blurred backdrop texture"),
        EffectUniform("uSize", UniformType.FLOAT2, "Scaled widget size (W * S, H * S) in FBO px"),
        EffectUniform("uPadPx", UniformType.FLOAT, "Scaled halo padding (P * S) in FBO px"),
        EffectUniform("uCornerRadii", UniformType.FLOAT4, "Per-corner radii (TR, BR, BL, TL) * S in FBO px"),
        EffectUniform("uRimWidthPx", UniformType.FLOAT, "Optical bevel width * S"),
        EffectUniform("uRefractPx", UniformType.FLOAT, "Max inward lens displacement * S"),
        EffectUniform("uDispersion", UniformType.FLOAT, "Chromatic dispersion delta (rim-only)"),
        EffectUniform("uInlineBlurPx", UniformType.FLOAT, "Inline 4-tap rotated Kawase blur radius (0 when RenderEffect blur ran)"),
        EffectUniform("uPressProgress", UniformType.FLOAT, "Interactive press/drag depth 0..1"),
        EffectUniform("uTintColor", UniformType.FLOAT4, "Base glass tint (rgb, baseAlpha)"),
        EffectUniform("uVibrancy", UniformType.FLOAT, "Luminance-preserving saturation multiplier (1.20..1.50)"),
        EffectUniform("uAdaptiveDarkStrength", UniformType.FLOAT, "Adaptive dark scrim strength (0.18..0.35)"),
    )
}
