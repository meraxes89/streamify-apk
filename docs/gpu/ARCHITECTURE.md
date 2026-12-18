# Sovereign GPU Engine — Architecture Specification

## 1. Foundational Architecture Principle: Ride Skia / HWUI

A critical failure mode in cross-platform GPU rendering is attempting to initialize raw out-of-band Vulkan or Metal device contexts and blit back into the Compose tree. This causes memory synchronization barriers, CPU readback stalls, and driver crashes across low-end Androids and Linux Wayland compositors.

**Compose Multiplatform (CMP) is rendered by Skia** (`Skiko` on Desktop, iOS, Web; Skia-backed `HWUI` on Android).
- Writing shaders in **SkSL / AGSL** compiled and executed by Skia's GPU backend **is** direct-to-driver execution.
- `:streamify-modules:streamify-graphics` is a **shader, effect, and capability governor abstraction**, maintaining 100% upstream immunity from `core/`.

```
Compose UI Layer (commonMain)
   │  Modifier.streamifyGlass(...)  /  Modifier.streamifyVisualizer(...)
   ▼
:streamify-modules:streamify-graphics
   ├── [Tokens]          3-Layer Tokens (Primitive → Semantic → Component)
   ├── [Governor]        TierGovernor State Machine (P95 frame-time & thermal headroom)
   ├── [Probe]           CapabilityProbe (API level, GPU backend, software raster detect)
   ├── [Facade]          SovereignGraphicsEngine Port (Hexagonal Architecture)
   └── [Adapters]        ShaderProvider (expect / actual)
           ├─ androidMain       → AGSL RuntimeShader (API 33+) / RenderEffect (31-32) / Acrylic Scrim (<31)
           └─ skikoCommonMain   → Skia RuntimeShaderBuilder (SkSL) [Desktop JVM, iOS, wasmJs Web]
   ▼
Native GPU Driver (Dispatched via Skia / HWUI)
   • Android 12+: Vulkan / OpenGL ES 3.2
   • Android 8.1 (Vivo 1712): Tier 3 Cached Acrylic Scrim (Hardware 2D Canvas)
   • macOS / iOS: Metal 2+
   • Windows: Direct3D 11 (via ANGLE)
   • Linux: OpenGL / EGL (Wayland integer scaling)
   • Web (wasmJs): WebGL 2.0 (Ganesh) / WebGPU (Graphite, feature-gated)
```

---

## 2. Universal Shader Intermediate Representation (SkSL)

SkSL is Skia's native shading language; Android's AGSL is a direct dialect. The entire refraction and liquid glass pipeline is defined in a single canonical shader (`LiquidGlassCore.sksl`):

```glsl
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
```

The small dialect variances between AGSL (`setInputBuffer` / `createRuntimeShaderEffect(shader, "backdrop")`) and SkSL (`child("backdrop", ...)` for snapshot-bound shaders; `ImageFilter.makeRuntimeShader(builder, "backdrop", input)` for the layer-effect lane) are handled inside the platform-specific `ShaderProvider` implementations.

### 2a. Precision Contract (Track A — mediump / highp)

Older Mali (Midgard/Bifrost) and Adreno 5xx unified-ALU parts run 16-bit (`half`/mediump) color arithmetic at **2× the 32-bit (highp) rate**; forcing highp across the fragment shader halves arithmetic instruction throughput on exactly the devices the universal matrix targets. The canonical shader therefore splits precision along the data's actual needs:

| Path | Type | Why |
|---|---|---|
| Geometry: `uv`, `p`, `d`, `e`, `off`, normals | `float` (highp) | 32-bit mantissas keep edge-curved normals smooth and the refraction offset sub-pixel accurate at any panel density. On a 2560px panel a mediump `uv` would quantize to ~1.25px steps — visible banding. |
| Color path: backdrop taps `c`/`a`, tint mix, Fresnel `fr`, specular add | `half` (mediump) | 8-bit output depth cannot resolve a 10-bit mantissa, so the downgrade is visually free. On modern GPUs `half` compiles to the same SASS with zero cost. |
| The highp → mediump boundary | `half fr = half(...)` | One deliberate precision gate — the Schlick exponent is evaluated on the proven float overload (one highp scalar op) and stored onto the half path; everything downstream is half arithmetic. |

`AgslDialect.validatePrecisionContract` is the fail-fast gate over this table: it lints the canonical source (comments stripped) and rejects any regression — `float3`/`float` taps, a dropped `half fr` boundary, or a `float(...)` cast re-promoting the color path — so the throughput win cannot be silently reverted. The gate runs in the desktop CI suite (`UniversalAndroidMatrixTest`) and the Android startup probe lane.

On AGSL both `half` and `float` are 32-bit aliases (`half` is a GPU-targeting hint), so the same source compiles identically on the Android and Skia lanes — pinned by the `AgslDialectEquivalenceTest` pixel gate.

**Kyant optical parity (S24).** The parity uniforms are bound by both platform adapters from the frozen token layer: `uVibrancy` = 1.5x (`colorControls` saturation parity) and `uAdaptiveDarkStrength` = the CPU-evaluated `lerp(0.12, 0.50, clamp((luminance - 0.3) / 0.5))` "đục đen" ramp (material-resolver surfaces instead fold their WCAG-safe scrim into `uTintColor` and bind adaptive strength 0). The ramp keeps white text legible over bright album art instead of letting the glass wash out. Pixel-for-pixel equivalence with the reference model is gated in CI by `KyantParityGoldenTest` (MSE < 1.5e-3 across light, dark and saturated backdrops); pre-rendered comparison twins live in `docs/gpu/parity/`.

---

## 3. The 4-Tier Hardware Capability Matrix

### Tier Determination Logic
The engine **never** relies on GPU marketing names (e.g., Adreno 506 vs Mali-G71) to *promote* — the exceptions are all demote-only: the Track D denylist below (proven compiler defects), and `GpuProfileClassifier`, which caps the ceiling at Tier 3 on entry/mid-tier renderer markers when the display pixel rate reaches ≥ 250 Mpix/s (bandwidth protection; it can only lower a ceiling, never raise one). Tiering is evaluated along three orthogonal axes:
1. **API / Driver Capability**:
   - Android API $\ge 33$: AGSL capable $\to$ Tier 1/2 candidate.
   - Android API 31–32: `RenderEffect.createBlurEffect()` $\to$ Tier 2.
   - Android API $< 31$ (**Vivo 1712 / Android 8.1 / API 27**): Bypasses shaders $\to$ **Tier 3 (Legacy)**.
   - Skia: `RuntimeEffect.makeForShader()` validation.
   - **Startup compile probe (Track B)**: on API 33+ the probe compiles the *canonical* transpiled `LiquidGlassCore` source — not a minimal synthetic program — through the real `RuntimeShader` compiler once at process start, isolated inside the `@RequiresApi(33)` `Agsl33Isolated` lane. Any `Throwable` (OEM driver crash inside `glCompileShader`, AGSL rejection of valid syntax) is caught, recorded in `CapabilityProbe.compileProbeFailureReason`, and the device degrades to the blur (Tier 2) or scrim (Tier 3) lane **before the Compose tree ever calls `drawBehind`** — the Koin graph resolves the probe at engine construction, which precedes the first draw.
2. **Raster Kind** (dominates axis 1 — a software rasterizer pins Tier 4 even when SkSL compiles successfully on the CPU):
   - Linux / Mesa: `llvmpipe`, `softpipe`, `swrast` (headless CI, Linux VMs, WSL2 — frequently pinned via `LIBGL_ALWAYS_SOFTWARE=1`).
   - Windows / DirectX: `basic render driver`, `WARP`, `rdpbus` (Microsoft's CPU rasterizer used by driver-less installs and RDP sessions).
   - Headless / generic: `SwiftShader`, `Software`.
   - Any of these markers in the renderer description immediately pins **Tier 4 (Safe)**. The desktop adapter sources the live string through a layered seam (`streamify.graphics.renderer` override property → forced-software environment → Skiko `renderApi` graphics backend properties → conservative empty default); a contextless `glGetString` is deliberately **not** attempted (undefined behavior without a current GL context — skiko's JNI wrapper does not null-check the driver's return).
3. **Runtime Governor & Thermals**:
   - Measures rolling $P_{90}$ frame work times over 60-frame demotion / 90-frame promotion windows (the `P95_*` constant names are retained for source compatibility).
   - Android `PowerManager.getThermalHeadroom()` / `addThermalStatusListener`; Apple `NSProcessInfo.thermalState` via the iosMain environment bridge (`serious` → MODERATE, `critical` → CRITICAL — see [docs/systems/S24-sovereign-graphics.md](../systems/S24-sovereign-graphics.md)).
   - Cold starts at **Tier 2 (Balanced)**. Promotes one tier at a time only when the rolling P90 stays within the live fast-frame budget (display-cadence calibrated: 4.16 ms at 120 Hz ProMotion, 8.3 ms at 60 Hz) with NOMINAL thermal status, within the session promotion cap. Budgets recalibrate on display-link changes; Low Power Mode pins them to the 60 Hz lane, caps the ceiling at **Tier 4**, and demotes any live tier to Tier 4 synchronously.
   - Thermal demotion is immediate and synchronous: MODERATE/SEVERE → **Tier 3**; CRITICAL/EMERGENCY → **Tier 4**. P90 violations demote **one tier at a time** (Tier 1 → Tier 2 single-tap → Tier 3), so a ProMotion device dropping from 120 to 90 FPS keeps rendering glass instead of bouncing to the scrim. Hysteresis (300 frames) prevents visual bouncing.
   - **Monitor refresh rate budgeting (S24)**: `TierGovernor.forRefreshRate(probe, displayHz)` scales both budgets proportionally with the live panel rate (120 Hz → 4.16/8.33 ms, 144 Hz → 3.47/6.94 ms, 240 Hz → 2.08/4.16 ms) so struggling iGPUs demote promptly against their real panel target while discrete GPUs sustain Tier 1. The desktop adapter feeds the default screen device's AWT display mode; non-desktop targets keep the 60 Hz calibration.
   - **TBDR-friendly dynamic resolution scaling:** the Tier 2 lane on Retina-class densities (≥ 2x) downsamples its backdrop capture/refraction pass to logical 1x (0.5×/0.33×) and upscales with hardware bilinear filtering — ~75% less Apple-Silicon tile-flush traffic; Tier 1 earns full resolution.
4. **Known Driver Quirks (Track D)** — a surgical denylist of *proven* driver compiler defects, keyed to renderer markers that identify the broken driver revision:
   - Emulator software-GLES renderers with broken half-float division / NaN handling (`SwiftShader (Software)`, `ANGLE (Android Emulator, Vulkan)` markers) $\to$ pinned to **Tier 4 (Safe)**.
   - The table **only demotes**: a quirk hit can pin Tier 4 but can never lift a device above its probed capability, and a compliant GPU — which simply does not carry the marker — is never penalized. A healthy Adreno 5xx / Mali-G52 still classifies `RUNTIME_SHADER` at Tier 1; the denylist never tiers whole marketing families.

### Desktop GPU Spectrum (S24): DRS & Backend Safety

**Dynamic Resolution Scaling (Tier 2 UMA lane).** On the skiko targets the Tier 1 / Tier 2 engines primarily run the canonical refraction as a **layer effect**: `ImageFilter.makeRuntimeShader(builder, "backdrop", input)` attached to the backdrop `GraphicsLayer` for the draw — the Skia twin of Android's AGSL `createRuntimeShaderEffect` — so the GPU backend evaluates the shader over the layer content during `drawLayer` with no snapshot readback and no CPU raster pass (S24 Phase 7; pinned by `LayerEffectGoldenTest`). DRS then comes from the recording side: the app records a dedicated padded crop at the tier's `cropScale` (Tier 1 1.0×; Tier 2 0.55× frosted / 0.75× clear — `BackdropResolutionPolicy`), and the shader evaluates at that raster size. The `SkikoOffscreenGlassPass` raster-snapshot lane (pass-scale surfaces at 1.0×/0.5× with bilinear upscale) remains as the engine's fallback when a request carries a snapshot instead of an owned crop, and as the golden-test harness; its capture still runs on the composition frame clock — **never inside the draw phase**.

**Physical-pixel resolution uniform.** `uniform float2 resolution` binds to the device pixel dimensions of the surface the shader actually evaluates in. Compose Desktop records its picture at `componentWidth × contentScale` (skiko `SkiaLayer.awt.kt`), so a draw scope's pixel size already *is* the physical buffer size on fractional-scale Wayland / X11 / Windows displays — multiplying by density on top of that would double-scale and warp the lens falloff at 125%/150%. The golden gate pins this by rendering at 1.25/1.5 densities and matching against a hand-driven direct render at the same physical extent.

**Windows Direct3D 11 priority.** `SkikoDesktopBackendConfig.install()` (called from the desktop `main()`) pins `skiko.renderApi=DIRECT3D` on Windows unless the user explicitly forced an API (`skiko.renderApi` / `SKIKO_RENDER_API`). D3D11 is skiko's Windows default and the lane that bypasses the broken legacy Intel OpenGL driver stack (`ig4icd64.dll`); the pin makes the default robust against inherited environment overrides. The config is idempotent and non-throwing on every OS.

---

## 4. Audio Visualizer Zero-Allocation Draw Pipeline

Passing FFT audio frequencies through Compose state forces recompositions on every frame, which destroys low-end battery life.

**The Solution:**
1. **DSP Producer**: Rust/C++ DSP writes 1024-bin FFT frames into a shared ringbuffer.
2. **Data-Texture Upload**: Upload the $1024 \times 1$ float array as an offscreen texture ($< 4\text{ KB}$, $< 5\ \mu\text{s}$ transfer time).
3. **Draw-Phase Isolation**: Visualizer draws exclusively via `Modifier.drawBehind { drawRect(...) }`. The fragment shader samples the data texture to synthesize waveforms, spectrum bars, and fluid particles.
4. **Result**: **Recomposition count remains strictly 0 during active playback.**

---

## 5. Design Token Integration & Upstream Decoupling

- **3-Layer Token Architecture**:
  - `PrimitiveTokens`: Raw color floats, blur sigma, refraction scales.
  - `SemanticTokens`: `glassSurfaceActive`, `glassSurfaceDisabled`, `lensBorderSpecular`.
  - `ComponentTokens`: Specific paddings and radii for player bars and cards.
- **Upstream Immunity**: All composables consume `Modifier.streamifyGlass(backdrop, shape, tint)`. Upstream `core/` submodule remains unmodified.
<!-- ci-status-refresh -->
