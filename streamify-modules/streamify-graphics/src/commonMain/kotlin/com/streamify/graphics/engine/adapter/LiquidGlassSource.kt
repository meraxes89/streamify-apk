package com.streamify.graphics.engine.adapter

/**
 * Shared in-memory representation of `LiquidGlassCore.sksl` for multiplatform
 * targets that embed shaders as compile-time string constants.
 *
 * Byte-for-byte mirrors the canonical resource file at
 * `streamify-modules/streamify-graphics/src/commonMain/resources/shaders/LiquidGlassCore.sksl`.
 *
 * Cross-platform consistency between this source string and the file on disk
 * is pinned by `DialectTranspileTest.canonicalSkslMatchesSourceResource()`.
 */
internal object LiquidGlassSource {

    val SKSL: String = """
// Streamify Sovereign Graphics — LiquidGlassCore
// Canonical SkSL surface shader (S24 Phase 2 — Universal 4-Corner SDF Optics)
//
// Dialect notes: canonical SkSL. AGSL variances (`uniform half4` -> `uniform float4`)
// are resolved by AgslDialect.transpile; Skia child binding is resolved in
// ShaderProvider.skiko.kt.
//
// Precision contract (docs/gpu/ARCHITECTURE.md §2a):
//   float (highp) — SDF geometry, normals, inward Snell refraction, tap clamping.
//   half (mediump) — backdrop samples (`half3 c = half3(`), Fresnel/rim (`half fr =`),
//     vibrancy, tint mix, inner shadow, and adaptive scrim.

uniform shader backdrop;
uniform float2 uSize;          // Surface dimensions in physical pixels
uniform float4 uCornerRadii;   // (topRight, bottomRight, bottomLeft, topLeft) in px
uniform float  uRimWidthPx;    // Optical bevel width in px
uniform float  uRefractPx;     // Max inward lens displacement in px
uniform float  uDispersion;    // 0.0 on Tier 2, > 0.0 on Tier 1 (chromatic)
uniform float  uPressProgress; // 0.0..1.0 interactive press/drag depth
uniform half4  uTintColor;     // Straight-alpha surface tint
uniform float  uVibrancy;      // Luminance-preserving saturation multiplier (1.5)
uniform float  uDarkenAmount;  // Adaptive luminance scrim ("đục đen"), 0..1

float sdRoundedBox(float2 p, float2 b, float4 r) {
    float2 rr = (p.x > 0.0) ? r.xy : r.wz;
    float rad = min((p.y > 0.0) ? rr.y : rr.x, min(b.x, b.y));
    float2 q = abs(p) - b + float2(rad);
    return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - rad;
}

float2 gradRoundedBox(float2 p, float2 b, float4 r) {
    float2 e = float2(0.75, 0.0);
    float2 g = float2(
        sdRoundedBox(p + e.xy, b, r) - sdRoundedBox(p - e.xy, b, r),
        sdRoundedBox(p + e.yx, b, r) - sdRoundedBox(p - e.yx, b, r)
    );
    return g * inversesqrt(max(dot(g, g), 1e-5));
}

half4 main(float2 fragCoord) {
    float2 halfSize = uSize * 0.5;
    float2 p = fragCoord - halfSize;

    float sd = sdRoundedBox(p, halfSize, uCornerRadii);
    half mask = half(clamp(0.5 - sd, 0.0, 1.0));
    if (mask <= half(0.001)) return half4(0.0);

    float edgeT = clamp(1.0 + sd / max(uRimWidthPx, 1.0), 0.0, 1.0);
    float2 normal2D = (edgeT > 0.001) ? gradRoundedBox(p, halfSize, uCornerRadii) : float2(0.0);

    // Convex inward Snell bend: sample coords stay strictly inside [0..uSize]
    float lensSlope = edgeT * edgeT * (3.0 - 2.0 * edgeT);
    float2 baseOffset = -normal2D * (uRefractPx * lensSlope);
    float2 maxCoord = max(uSize - float2(0.5), float2(0.5));

    half4 glass;
    if (uDispersion > 0.001 && edgeT > 0.02) {
        float2 offR = baseOffset * (1.0 + uDispersion);
        float2 offB = baseOffset * (1.0 - uDispersion);
        half rCh = backdrop.eval(clamp(fragCoord + offR, float2(0.5), maxCoord)).r;
        half gCh = backdrop.eval(clamp(fragCoord + baseOffset, float2(0.5), maxCoord)).g;
        half bCh = backdrop.eval(clamp(fragCoord + offB, float2(0.5), maxCoord)).b;
        glass = half4(rCh, gCh, bCh, half(1.0));
    } else {
        glass = backdrop.eval(clamp(fragCoord + baseOffset, float2(0.5), maxCoord));
    }

    // Precision-contract boundary: half3 c + half fr
    half3 c = half3(glass.rgb);
    half luma = dot(c, half3(0.2126, 0.7152, 0.0722));
    half3 vibrant = clamp(mix(half3(luma), c, half3(uVibrancy)), half3(0.0), half3(1.0));

    half hEdge = half(edgeT);
    half fr = smoothstep(half(0.68), half(0.98), hEdge);

    half2 hNorm = half2(normal2D);
    half2 lightDir = half2(-0.65, -0.76);
    half specTop = pow(max(dot(hNorm, lightDir), half(0.0)), half(2.5));
    half specBot = pow(max(dot(hNorm, -lightDir), half(0.0)), half(3.5)) * half(0.45);
    half3 rim = half3(1.0) * fr * (half(0.14) + half(0.42) * specTop + half(0.25) * specBot);

    half3 composite = mix(vibrant, uTintColor.rgb, uTintColor.a);
    half innerShadow = smoothstep(half(0.45), half(1.0), hEdge) * (half(0.08) + half(0.18) * half(uPressProgress));
    half3 darkened = clamp((composite + rim) * (half(1.0) - innerShadow) * half3(1.0 - uDarkenAmount), half3(0.0), half3(1.0));

    return half4(darkened * mask, mask);
}
""".trimIndent()
}
