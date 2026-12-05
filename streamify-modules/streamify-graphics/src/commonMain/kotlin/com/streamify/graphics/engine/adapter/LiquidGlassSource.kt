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
// Canonical SkSL surface shader (S24 v2 — Analytical SDF + Inline Kawase Cropped-Optics)
//
// Dialect notes: canonical SkSL. AGSL variances (`uniform half/half4` -> `uniform float/float4`)
// are resolved by AgslDialect.transpile; Skia child binding is resolved in
// ShaderProvider.skiko.kt.
//
// Precision contract (docs/gpu/ARCHITECTURE.md §2a):
//   float (highp) — SDF geometry, normals, inward Snell refraction, tap clamping.
//   half (mediump) — backdrop samples (`half3 c = half3(`), Fresnel/rim (`half fr =`),
//     vibrancy, adaptive dark scrim, and inner press shadow.

uniform shader backdrop;
uniform float2 uSize;                 // Scaled widget size (W * S, H * S) in FBO px
uniform float  uPadPx;                // Scaled halo padding (P * S) in FBO px
uniform float4 uCornerRadii;          // (TR, BR, BL, TL) * S in FBO px
uniform float  uRimWidthPx;           // Optical bevel width * S
uniform float  uRefractPx;            // Max lens displacement * S
uniform float  uDispersion;           // 0.0 (1-tap) or 0.16..0.22 (3-tap rim chromatic)
uniform float  uInlineBlurPx;         // 0.0 when RenderEffect blur ran; >0 for inline 4-tap Kawase
uniform float  uPressProgress;        // 0.0..1.0 interactive press/drag depth
uniform half4  uTintColor;            // Base glass tint (rgb, baseAlpha)
uniform half   uVibrancy;             // 1.20..1.50 saturation boost (Apple vibrancy)
uniform half   uAdaptiveDarkStrength; // 0.18..0.35 adaptive dark scrim ("đục đen") on bright content

// Analytical rounded-box SDF + outward unit normal in ONE evaluation (zero finite diffs!)
// Returns float3(signedDist, normal.x, normal.y)
float3 sdgRoundedBox(float2 p, float2 b, float4 r) {
    float2 rr = (p.x > 0.0) ? r.xy : r.wz;
    float rad = min((p.y > 0.0) ? rr.y : rr.x, min(b.x, b.y));

    float2 s = float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
    float2 w = abs(p) - (b - float2(rad));
    float2 q = max(w, float2(0.0));
    float  m = max(w.x, w.y);

    float lSq = dot(q, q);
    float invL = inversesqrt(max(lSq, 1e-6));
    float sd = (m > 0.0) ? (lSq * invL - rad) : (m - rad);

    float2 nAbs = (m > 0.0)
        ? (q * invL)
        : ((w.x > w.y) ? float2(1.0, 0.0) : float2(0.0, 1.0));

    return float3(sd, s * nAbs);
}

// Inline 8-tap dual-ring rotated Kawase blur (0 extra FBOs; dissolves sharp text on Tier 3)
half3 sampleGlass(float2 coord, float2 minC, float2 maxC) {
    if (uInlineBlurPx <= 0.01) {
        return backdrop.eval(clamp(coord, minC, maxC)).rgb;
    }
    float r1 = uInlineBlurPx * 0.45;
    float r2 = uInlineBlurPx;
    half3 acc = backdrop.eval(clamp(coord, minC, maxC)).rgb * half(0.20);
    acc      += backdrop.eval(clamp(coord + float2( r1,  r1), minC, maxC)).rgb * half(0.12);
    acc      += backdrop.eval(clamp(coord + float2(-r1,  r1), minC, maxC)).rgb * half(0.12);
    acc      += backdrop.eval(clamp(coord + float2( r1, -r1), minC, maxC)).rgb * half(0.12);
    acc      += backdrop.eval(clamp(coord + float2(-r1, -r1), minC, maxC)).rgb * half(0.12);
    acc      += backdrop.eval(clamp(coord + float2( r2,  0.0), minC, maxC)).rgb * half(0.08);
    acc      += backdrop.eval(clamp(coord + float2(-r2,  0.0), minC, maxC)).rgb * half(0.08);
    acc      += backdrop.eval(clamp(coord + float2( 0.0,  r2), minC, maxC)).rgb * half(0.08);
    acc      += backdrop.eval(clamp(coord + float2( 0.0, -r2), minC, maxC)).rgb * half(0.08);
    return acc;
}

half4 main(float2 fragCoord) {
    float2 halfSize = uSize * 0.5;
    float2 p = fragCoord - (float2(uPadPx) + halfSize);

    float3 sdg = sdgRoundedBox(p, halfSize, uCornerRadii);
    float sd = sdg.x;

    // Crisp antialiased SDF mask; zeroes out the padded halo cleanly
    half mask = half(clamp(0.5 - sd, 0.0, 1.0));
    if (mask <= half(0.001)) return half4(0.0);

    // Normalized rim band: 1.0 at border, 0.0 in flat interior
    float edgeT = clamp(1.0 + sd / max(uRimWidthPx, 1.0), 0.0, 1.0);
    float2 normal2D = sdg.yz;

    // Convex inward Snell lens displacement (amplified slightly on interactive press)
    float lensSlope = edgeT * edgeT * (3.0 - 2.0 * edgeT);
    float pressBoost = 1.0 + 0.25 * uPressProgress;
    float2 baseOffset = -normal2D * (uRefractPx * lensSlope * pressBoost);

    float2 minC = float2(0.5);
    float2 maxC = max(uSize + float2(uPadPx * 2.0 - 0.5), float2(1.0));
    float2 sampleCoord = fragCoord + baseOffset;

    // 1. Refraction + rim-only chromatic dispersion (interior skips 3-tap automatically)
    // Precision-contract boundary: half3 c = half3(
    half3 sampled;
    if (uDispersion > 0.001 && edgeT > 0.04) {
        float2 offR = baseOffset * (1.0 + uDispersion);
        float2 offB = baseOffset * (1.0 - uDispersion);
        half rCh = sampleGlass(fragCoord + offR, minC, maxC).r;
        half gCh = sampleGlass(sampleCoord,      minC, maxC).g;
        half bCh = sampleGlass(fragCoord + offB, minC, maxC).b;
        sampled = half3(rCh, gCh, bCh);
    } else {
        sampled = sampleGlass(sampleCoord, minC, maxC);
    }
    half3 c = half3(sampled);

    // 2. Luminance-preserving vibrancy + adaptive dark scrim ("đục đen")
    half luma = dot(c, half3(0.2126, 0.7152, 0.0722));
    c = clamp(mix(half3(luma), c, uVibrancy), half3(0.0), half3(1.0));
    half adaptiveAlpha = clamp(uTintColor.a + luma * uAdaptiveDarkStrength, half(0.0), half(0.96));
    c = mix(c, uTintColor.rgb, adaptiveAlpha);

    // 3. Zero-pow() Schlick/polynomial directional Fresnel specular rim (4 MULs total)
    half hEdge = half(edgeT);
    half fr = smoothstep(half(0.64), half(0.99), hEdge);
    half2 hNorm = half2(normal2D);
    half2 lightDir = half2(-0.62, -0.78);

    half d1 = max(dot(hNorm, lightDir), half(0.0));
    half specTop = (d1 * d1) * d1;
    half d2 = max(dot(hNorm, -lightDir), half(0.0));
    half d2Sq = d2 * d2;
    half specBot = d2Sq * d2Sq;

    half rimBoost = half(0.14) + half(0.46) * specTop + half(0.26) * specBot;
    c += half3(1.0) * fr * rimBoost * (half(1.0) + half(0.20) * half(uPressProgress));

    // 4. Single-pass press/drag inner depth shadow
    half innerShadow = smoothstep(half(0.42), half(1.0), hEdge) * (half(0.07) + half(0.17) * half(uPressProgress));
    c = clamp(c * (half(1.0) - innerShadow), half3(0.0), half3(1.0));

    return half4(c * mask, mask);
}
""".trimIndent()
}
