package com.streamify.graphics.effect

/**
 * Shared in-memory representation of `AmbientGlow.sksl` for KMP targets.
 *
 * Byte-for-byte mirrors
 * `streamify-modules/streamify-graphics/src/commonMain/resources/shaders/AmbientGlow.sksl`.
 */
internal object AmbientGlowSource {

    val SKSL: String = """
// Streamify Sovereign Graphics — AmbientGlow
// Canonical SkSL ambient wash fragment shader (Phase 3, S24)
//
// Dialect notes: canonical SkSL; half4 color uniforms promote to float4 under
// AgslDialect.transpile(). Uses strict float2 geometry and half4 color outputs
// with premultiplied alpha so Skia RuntimeEffect and Android AGSL match.

uniform float2 resolution;
uniform half4  topColor;
uniform half4  bottomColor;
uniform float  alphaScale;

half4 main(float2 coord) {
    float2 safeRes = max(resolution, float2(1.0, 1.0));
    float2 uv = clamp(coord / safeRes, float2(0.0, 0.0), float2(1.0, 1.0));
    float t = smoothstep(0.0, 1.0, uv.y);
    // Gentle top-center radial lift keeps bright artwork luminous without washing text.
    float2 centered = uv - float2(0.5, 0.35);
    float radial = 1.0 - clamp(length(centered) * 1.35, 0.0, 1.0);
    half4 grad = mix(topColor, bottomColor, half(t));
    half a = clamp(grad.a * half(alphaScale) * half(0.88 + 0.12 * radial), half(0.0), half(1.0));
    return half4(grad.rgb * a, a);
}
""".trimStart()
}
