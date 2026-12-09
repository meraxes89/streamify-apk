---
id: S24
title: Sovereign GPU Engine
tier: client
status: active
owner: graphics
sources: [streamify-modules/streamify-graphics/, docs/gpu/]
tests: [streamify-modules/streamify-graphics/src/desktopTest/]
---

# S24 — Sovereign GPU Engine: Apple Silicon & iOS/macOS GPU Spectrum Matrix

* System: `S24` — Sovereign GPU Engine (`:streamify-modules:streamify-graphics`)
* Status: **Active** (Apple matrix landed on `feat/gpu-universal-apple-matrix` → `integration/sovereign-graphics`)
* Owner: graphics subsystem (`docs/gpu/`)
* Decision record: [ADR-012](../adr/ADR-012-sovereign-gpu-engine.md) · [ADR-013](../adr/ADR-013-sovereign-gpu-beta-toggle.md)
* Specification: [docs/gpu/ARCHITECTURE.md](../gpu/ARCHITECTURE.md) · [docs/gpu/CI_TESTING_SPEC.md](../gpu/CI_TESTING_SPEC.md)
* Module root: `streamify-modules/streamify-graphics/`

<!-- doc-verified-against: 8deaa8811d56aa793071eef5dd4de9cd0e23f232 -->

---

## 1. Purpose & Scope

The Sovereign GPU Engine renders Liquid Glass through Skia on every Apple
target — `iosArm64`, `iosSimulatorArm64`, and the desktop macOS JVM — via the
shared `skikoCommonMain` adapter (`ShaderProvider.skiko.kt`), where SkSL is
lowered to **Metal Shading Language** by Skia's Metal backend.

This document is the **contract home for the Apple capability matrix**: how
the engine adapts to the four Apple-ecosystem constraints that otherwise cause
dropped frames, battery drain, or thermal throttling:

1. **TBDR tile cache flushes** — Apple Silicon renders through small on-chip
2. **Android GPU spectrum & pixel-rate ceiling (`GpuProfileClassifier`, `TierGovernor`)** — `DisplayGpuWorkload` computes `mpixPerSec = pixelCount * refreshRateHz / 1e6`; low-core mid-tier GPUs driving `>= 250 Mpix/s` panels (e.g. `Mali-G57 MC2` @ `2560×1600 × 90 Hz` = `368.6 Mpix/s`) clamp to `Tier3_Legacy` (`preferScrollFastPath = true`), `SovereignEnvironmentMonitor.android.kt` caches `GL_RENDERER` per `Build.FINGERPRINT`, and a 30-frame `GPU_DURATION > 0.75 * frameBudgetMs` circuit breaker steps down 1 tier with a 30s promotion lock. `LiquidGlass.kt` & `LiquidGlassTabBar.android.kt` preserve real `drawBackdrop` blur and lens refraction on `Tier3_Legacy` and fall back to calibrated acrylic + specular rim only when `isTier4Safe()`.
   tile memories; full-resolution backdrop capture + multi-pass refraction at
   Retina 3x (1290 × 2796 on iPhone Pro Max, over 3.6M pixels) repeatedly
   flushes tile memory to system RAM, choking older A-series parts (A10–A13).
2. **ProMotion variable refresh (10–120 Hz)** — at 120 Hz the frame budget
   drops from 16.6 ms to 8.33 ms.
3. **Thermal & Low Power Mode throttling** — `NSProcessInfo.thermalState`
   (`serious`/`critical`) and `isLowPowerModeEnabled` demand instant,
   synchronous demotion.
4. **Simulator vs. device parity** — headless macOS CI runners and iOS
   Simulators must never crash on uninitialized Metal layers or headless
   framebuffers.

The engine's two invariants hold throughout: **zero recomposition and zero
steady-state allocation on the draw path**, and the **2-axis capability
matrix** — no marketing-name whitelists, only API/driver compilation
capability and rasterizer/thermal state.

## 2. Track A — Native Apple Thermal & Low Power Mode Bridge (`iosMain`)

**Files:** `src/iosMain/kotlin/com/streamify/graphics/di/GraphicsEnvironmentBridge.ios.kt`,
`src/iosMain/kotlin/com/streamify/graphics/governor/AppleThermalStateMapping.ios.kt`,
`src/commonMain/kotlin/com/streamify/graphics/governor/AppleThermalStateMapping.kt`,
`src/commonMain/kotlin/com/streamify/graphics/di/GraphicsEnvironmentBridge.kt`

`NSProcessInfo.thermalState` welds onto the multiplatform `ThermalStatus`
ladder (the common table is pure and desktop-testable; the iosMain weld is
pinned by `iosTest`):

| `NSProcessInfoThermalState` | raw | `ThermalStatus` | Governor consequence |
|---|---|---|---|
| `Nominal`  | 0 | `NOMINAL`  | promotion gate open |
| `Fair`     | 1 | `LIGHT`    | below demotion threshold |
| `Serious`  | 2 | `MODERATE` | instant synchronous demotion to **Tier 3** (scrim) |
| `Critical` | 3 | `CRITICAL` | instant synchronous demotion to **Tier 4** (safe tint) |

Unknown raw values fail conservative (→ `CRITICAL`).

`NSProcessInfoThermalStateDidChangeNotification` and
`NSProcessInfoPowerStateDidChangeNotification` are observed via
`NSNotificationCenter.defaultCenter` with `queue = null` — the observer runs
**synchronously on the posting thread**, and `TierGovernor` absorbs it from
any thread (CAS-transitioned state). When `isLowPowerModeEnabled` turns on,
the governor caps the promotion ceiling at `Tier2_Balanced`, demotes a live
Tier 1 immediately, and pins frame budgets to the 60 Hz lane. The bridge is
attached exactly once from the Koin wiring (`di/GraphicsModule.kt`) and is
idempotent (attach → detach-then-attach).

Android/desktop/wasm actuals are documented no-ops: Android thermal stays
with the app-layer `ThermalGovernorManager` (zero `PowerManager` references
in-module, so API 27 processes never class-link through the bridge).

## 3. Track B — ProMotion Adaptive Frame Budgeting

**Files:** `src/commonMain/.../governor/TierGovernor.kt` (+ `forRefreshRate`,
`onDisplayRefreshRateChanged`, `onLowPowerModeEnabled`),
`src/commonMain/.../governor/PlatformDisplayMetadata.kt` (expect),
`src/iosMain/.../governor/AppleDisplayMetadata.ios.kt` (`UIScreen
.mainScreen.maximumFramesPerSecond`), desktop/Android/wasm actuals.

Cold start budgets come from the platform's real display cadence —
`TierGovernor.forRefreshRate(probe, platformDisplayRefreshRateHz())`:

| Display link | Fast-frame budget | P95 budget |
|---|---|---|
| 120 Hz ProMotion | 4.16 ms | 8.33 ms |
| 60 Hz standard | 8.3 ms | 16.66 ms |
| Low Power Mode (any) | 8.3 ms | 16.6 ms |

Runtime cadence shifts (ProMotion 10–120 Hz downshifts) recalibrate the live
budgets through `TierGovernor.onDisplayRefreshRateChanged(hz)` — reported by
the host display-link owner (`CADisplayLink.targetTimestamp - timestamp` on
iOS, AWT display mode on desktop).

**Micro-stutter prevention:** P95 violations now demote **one tier at a
time** (Tier 1 → Tier 2 single-tap → Tier 3). An intense liquid-glass pass
dropping from 120 FPS to 90 FPS on an iPhone 13 Pro lands on the cheaper
single-tap shader and keeps rendering glass instead of bouncing visually to
the scrim; a further violated window steps to Tier 3. Thermal demotions stay
instant and absolute.

## 4. Track C — TBDR-Friendly Dynamic Resolution Scaling (Retina 3x)

**Files:** `src/commonMain/.../governor/BackdropResolutionPolicy.kt`,
`src/skikoCommonMain/.../engine/DynamicResolutionOffscreenPass.kt`,
`src/skikoCommonMain/.../engine/ShaderProvider.skiko.kt`,
`src/skikoCommonMain/.../engine/SkikoPlatformSignals.kt` (density expect),
`src/iosMain/.../engine/AppleSkikoSignals.ios.kt` (`UIScreen.mainScreen.scale`).

The 2-axis decision table (no chipset names — older A-series devices
converge on the Tier 2 + Retina row *through the governor*):

| Live tier | Density scale | Capture scale | Rationale |
|---|---|---|---|
| Tier 1 | any | 1.0 | earned full resolution |
| Tier 2 | ≥ 2.0 | 1/density (≥ 1/3) | logical 1x: 0.5 at 2x, 0.33 at 3x |
| Tier 2 | < 2.0 | 1.0 | logical 1x is full resolution |
| Tier 3 / 4 | any | 1.0 | scrim lanes: no blur/refraction pass |

When the Tier 2 engine runs on a Retina-class display and the program's
`backdrop` child is bound (the facade offscreen snapshot seam), the
`DynamicResolutionOffscreenPass` renders the refraction composite at the
reduced capture resolution into a cached raster surface and the engine
upscales it into the destination outline with hardware bilinear filtering
(`FilterQuality.Low`). At 3x that is 1/9th the pixels and ~75% less TBDR
tile-flush traffic during rapid sheet/modal scrolling. The pass surface is
allocated per capture size (steady draw loops reuse it); the Tier 1 and
scrim lanes construct no pass.

## 5. Track D — Metal Resilience & Simulator/Headless Safety

**Files:** `src/skikoCommonMain/.../engine/ShaderProvider.skiko.kt`
(`SkikoLiquidGlassProgram` init), platform signal actuals.

* `SkikoLiquidGlassProgram`'s constructor validates the **full** pipeline —
  `RuntimeEffect.makeForShader` **plus** one child-bound `makeShader()`
  round-trip — so unexpected Metal pipeline-state creation errors surface at
  construction, the lazy holder converts them to `null`, and every lane
  degrades to `AcrylicScrimGlassEngine`. A draw never sees them.
* Per-draw, the DRS pass is wrapped in `runCatching`; any failure falls back
  to the stable composite (clipped backdrop + tint + rim).
* Headless/CI/simulator detection feeds the probe's renderer description
  (`skikoRendererDescription()`): the strings are deliberately free of the
  `llvmpipe`/`SwiftShader`/`Software` marker vocabulary — headless JVM and
  the iOS Simulator (host Metal, paravirtualized) still validate
  `RuntimeEffect` and stay on the full capability matrix; markers are
  reserved for genuinely forced software rasterization
  (CI_TESTING_SPEC.md Job 4).

## 6. Verification Matrix (Track E)

| Gate | Where | What it pins |
|---|---|---|
| Thermal mapping table | `desktopTest/.../governor/AppleThermalStateMappingTest.kt` | nominal/fair/serious/critical → status + demotion consequence; conservative unknowns |
| Foundation-constant weld | `iosTest/.../governor/AppleThermalStateWeldTest.kt` | iosMain `mapThermalState` == common table |
| Governor transitions | `desktopTest/.../governor/TierGovernorTest.kt` | thermal ladder (T3/T4), stepped P95, LPM cap + 60 Hz pin, 120 Hz vs 60 Hz budgets, cadence recalibration, hysteresis, race-freedom |
| DRS policy | `desktopTest/.../governor/BackdropResolutionPolicyTest.kt` | the full (tier × density) decision table |
| DRS offscreen pass | `desktopTest/.../engine/DynamicResolutionOffscreenPassTest.kt` | 1/3-raster dimensions, spatially varying alpha-preserving output, surface reuse, engine wiring |
| Bridge smoke | `iosTest/.../di/GraphicsEnvironmentBridgeTest.kt` | attach/detach/idempotency on the simulator, live thermal read |
| Kotlin/Native compile | `.github/workflows/_ci-graphics.yml` | `compileKotlinIosArm64` + `compileKotlinIosSimulatorArm64` (ubuntu, klib) and `iosSimulatorArm64Test` (macOS runner) — zero warnings, zero linker failures |

Pre-push local gates (mirrored in CI):

```bash
./gradlew :streamify-modules:streamify-graphics:compileKotlinIosArm64
./gradlew :streamify-modules:streamify-graphics:compileKotlinIosSimulatorArm64
./gradlew :streamify-modules:streamify-graphics:testDesktopUnitTest
./gradlew :streamify-modules:streamify-graphics:desktopTest
python3 scripts/docs_ledger_check.py
python3 scripts/verify_docs.py
```

## 7. Architecture Boundaries

* The governor is pure common code; every platform input enters through
  expect/actual seams (`platformDisplayRefreshRateHz`,
  `GraphicsEnvironmentBridge`, `skikoRendererDescription`,
  `skikoDisplayDensityScale`) — no platform type leaks into `commonMain`.
* The frozen public facade (`Modifier.streamifyGlass`) is untouched; all
  changes are additive behind the `SovereignGraphicsEngine` port and the
  Koin graph.
* The refraction composite's live backdrop *snapshot* remains the documented
  facade-level offscreen seam (`GraphicsLayer.toImageBitmap()` is suspend);
  the DRS pass is the machinery that seam feeds, exercised end-to-end by the
  CI offscreen gates.
* **Beta toggle & diagnostics (Phase 1, ADR-013):** `SovereignGraphicsBetaController`
  (`composeApp/.../ui/theme/SovereignGraphicsBetaController.kt`) owns the
  default-on `sovereign_graphics_beta` flag over `DataStoreManager.getString` /
  `putString` plus the `RemoteGreetingManager` remote kill-switch
  (`sovereign_graphics_beta_killed`), exposing `LocalSovereignGraphicsBeta`
  through `AppTheme`. `streamifyGraphicsModule` remains bound lazily on Android,
  Vivo (`vivoAndroidApp` shares `SimpMusicApplication` + `composeApp`), Desktop,
  iOS, and Web, binds `GraphicsTelemetry`, and feeds `SovereignGraphicsRuntime`
  (`diagnostics()` / `resetEngineCache()`) for the Settings status readout.
* **Glass primitive gating & backdrop bridge (Phase 2, ADR-013):** `Modifier.liquidGlass`
  and `Modifier.drawInteractiveGlass` (`composeApp/.../LiquidGlassContainer.kt`)
  preserve Kyant's `drawBackdrop` path unchanged when `LocalSovereignGraphicsBeta` is
  `false`, and route through `Modifier.streamifyGlass(request, interaction)` when
  `true`. `rememberBackdrop` / `Modifier.layerBackdrop` (`composeApp/.../expect/ui/LiquidGlass.kt`)
  attach `SovereignBackdropRegistry` only while the beta flag is `true` (zero
  capture/readback when off; Skiko targets run `rememberGlassBackdrop` while Android
  consumes `GraphicsLayer` directly without CPU readback), mapping source-to-target
  `LayoutCoordinates` offsets (`GlassRenderRequest.sourceOffset`) into both
  `SkikoOffscreenGlassPass` and Android per-surface layer recording while preserving
  `minScrim`, `maxScrim`, `blurScale`, `pressedScale`, `isDark`, `luminance`, and
  shared `GlassInteraction`.
* **Effects gating & custom fragment pipeline (Phase 3, ADR-013):** `PlatformBlur.kt`
  exposes `isSovereignBlurAllowed()`, `Modifier.sovereignBlur`, and
  `Modifier.sovereignShadow` backed by `SovereignGraphicsRuntime.allowsBlurEffects()`
  and `isTier4Safe()`, keeping the off path byte-identical while skipping blur/shadow
  passes on Tier 3/4 (thermal demotion, Vivo/API 26–30, software rasterizer).
  `Modifier.drawBackdropCustomShape` (`LiquidGlass.kt`), `LiquidGlassTabBar.android.kt`'s
  frosted selection blob, SoundCloud `BlurEffect`, and `sovereignBarBlurStyle` /
  `ultraThinBarStyle` (`UIExt.kt`) preserve parity on Tier 1/2 and degrade cleanly
  to opaque fallback on Tier 3/4. Added `AmbientGlowEffect` (`AmbientGlow.sksl` +
  `AmbientGlowSource.kt`) registered in `GraphicsEffectRegistry`, wired into
  `NowPlayingContentAppleMusic.kt` via `Modifier.streamifyEffect(...)` under
  `LocalSovereignGraphicsBeta` + `isSovereignBlurAllowed()` (falling back to the
  vertical `backdropBrush` on Tier 3/4).
* **GPU data textures & Visualizer lane (Phase 4, ADR-013):** Added
  `Modifier.streamifyGpuVisualizer(...)` (`Modifier.streamifyGpuVisualizer.kt`)
  wiring `FftDataTexture.update` (with zero-allocation resampling for shorter
  app spectrum arrays), `VisualizerEffect`, `EffectUniformSlot.DataTexture`,
  and `Modifier.streamifyEffect` for GPU-evaluated waveform/spectrum/aura styles
  on Tier 1/2, keeping `Modifier.streamifyVisualizer` explicitly documented as
  the CPU `drawSpectrum` lane. `composeApp` exposes `Modifier.sovereignAudioVisualizer`
  (`SovereignGpuVisualizer.kt`) while `SireenBrandingBadge.kt` keeps its 3-bar
  translucent `Canvas` micro-spectrum beacon (`Modifier.liquidGlass` outer pill)
  and `rememberGlassLuminance` / S08 CPU DSP remain unchanged. (`GlassBackdropSnapshot`
  drives on-demand `withInfiniteAnimationFrameNanos` captures on Skiko when gated on
  `LocalSovereignGraphicsBeta && LocalLiquidGlassEnabled`, `SkikoOffscreenGlassPass`
  & `AgslRuntimeShaderEngine` isolate per-surface state/caches, and
  `SovereignGraphicsRuntime.tierFlow` pushes live tier transitions into Compose.)
* **Governor wiring, environment signals & actual frame-pacing governance (Phase 5, ADR-013, #405):**
  `SovereignGraphicsRuntime` extends `SovereignGraphicsDiagnostics` with
  `thermalStatus`, `fastFrameBudgetMs`, `p95FrameBudgetMs`, rolling frame-pacing
  (`p50FrameTimeMs`/`p90FrameTimeMs`/`p99FrameTimeMs`), separate CPU
  draw-traversal percentiles (`cpuDrawP50Ms`/`cpuDrawP90Ms`/`cpuDrawP99Ms`),
  instrumented GPU execution (`gpuP99Ms`), `timingSource` (`FrameTimingSource`),
  `fallbackMode` (`TimingFallbackMode`), and `lastBottleneck` (`WorkloadBottleneck`),
  exposing `recordFramePacing`, `recordCpuDrawDuration`, `reportThermalStatus`,
  `reportLowPowerMode`, and `reportDisplayRefreshRate`.
  `TierGovernor` (`FrameTimingSignal.kt` + `onFrameTiming` / `onCpuDrawDuration`)
  strictly separates synchronous CPU Compose draw duration from actual
  presentation pacing and GPU execution: CPU draw duration alone keeps the
  governor in explicit `TimingFallbackMode.CONSERVATIVE_HOLD` (holding
  `Tier2_Balanced` / hardware ceiling — never promoting to `Tier1_Ultra` on fast
  CPU draws and never falsely demoting GPU shaders on CPU-only spikes), while
  `PLATFORM_FRAME_METRICS` / `PRESENTATION_PACING` distinguish `CPU_BOUND` vs.
  `GPU_OR_PRESENTATION_BOUND` workloads when GPU timing is instrumented.
  In `composeApp`, `SovereignGraphicsFrameMonitor` attaches
  `BindSovereignGraphicsEnvironment` (Android Low Power Mode `BroadcastReceiver`,
  `DisplayManager.DisplayListener`, `@RequiresApi(24)` `Window.OnFrameMetricsAvailableListener`
  with `@RequiresApi(31)` `FrameMetrics.GPU_DURATION`, and API 29+
  `PowerManager.OnThermalStatusChangedListener` kept out of
  `:streamify-modules:streamify-graphics` for the Job 2 API-27 `PowerManager`
  invariant; Desktop display refresh sync preserving `DesktopFrameGovernor`
  without double-pacing and running in explicit `CONSERVATIVE_HOLD` fallback) and
  `Modifier.sovereignFrameTiming` samples CPU Compose `drawWithContent` duration
  via `recordCpuDrawDuration` with zero idle wakeups only while
  `LocalSovereignGraphicsBeta` is `true`. Settings diagnostics surface thermal
  state, separated frame/CPU/GPU P99s, active timing source/fallback, and retired
  `docs/gpu/PHASED_PLAN.md` comment references in `streamify-graphics` were
  updated to `docs/systems/S24-sovereign-graphics.md` / `docs/gpu/README.md`.
* **Universal Android Shared Downsampled Pyramid & Read-Only Telemetry (Phase 1):**
  `LiquidGlass.kt` (`SovereignBackdropState` + `SovereignPyramidPacer`) now
  skips `.nativeBackdrop(backdrop)` when `LocalSovereignGraphicsBeta` is `true`
  (mutually exclusive single capture), tracks mount-time glass consumer refcounts
  (`acquireLevel` / `releaseLevel` for `GlassBackdropLevel.CLEAR` 0.5× and
  `GlassBackdropLevel.FROSTED` 0.25×), skips `sceneLayer.record` on non-glass
  screens, paces pyramid updates at 60 Hz on `>= 90 Hz` displays (non-Tier-1)
  with a coalesced `Choreographer` trailing-edge vsync flush, and isolates all
  pyramid allocation behind `isSovereignPyramidSupported()` (`SDK_INT >= 31` on
  Android). `ShaderProvider.android.kt` skips per-widget `RenderEffect.createBlurEffect`
  whenever `GlassRenderRequest.backdropPreBlurred` is `true` (both in
  `AgslRuntimeShaderEngine` and `RenderEffectBlurEngine`), scaling the shared
  pyramid layer via `GlassRenderRequest.backdropScale`. `SovereignGpuLog`
  (`adb logcat -s SovereignGPU`) emits low-noise lifecycle diagnostics for
  startup capability probe and pyramid mount/unmount transitions.
* **Universal 4-Corner SDF Optics & Tab-Bar Subpixel Motion (Phase 2):**
  `LiquidGlassCore.sksl` and `LiquidGlassSource.kt` now implement a unified
  pixel-space 4-corner `sdRoundedBox` SDF (`uSize`, `uCornerRadii`,
  `uRimWidthPx`, `uRefractPx`, `uDispersion`, `uPressProgress`, `uTintColor`,
  `uVibrancy`, `uDarkenAmount`) with inward `-normal2D` Snell refraction
  (clamped inside `[0..uSize]`), interior chromatic dispersion early-out,
  single-pass directional specular rim, and press inner shadow while preserving
  `AgslDialect.validatePrecisionContract`. `ShaderProvider.android.kt` and
  `ShaderProvider.skiko.kt` extract exact 4-corner radii from `Outline.Rounded`
  and bind `pressProgress`/`refractDepthDp`. `LiquidGlassTabBar.android.kt`
  removes the nested `blurScale = 2.0f` double-blur, routes the bar capsule to
  `GlassBackdropLevel.FROSTED` (`refractDepthDp = 6f`) and the active tab blob
  to `GlassBackdropLevel.CLEAR` (`refractDepthDp = 12f`), and moves blob
  translation to subpixel `graphicsLayer { translationX }`.
* **128×128 Now Playing Art Pre-Blur & Haze Decoupling (Phase 3):**
  `SovereignArtBlurCache` (`composeApp/.../expect/ui/SovereignArtBlurCache.kt`,
  backed by `argbPixelsToImageBitmap` in `Bitmap.*.kt`) downscales album artwork
  to `128×128`, runs pure-KMP integer StackBlur (`radius = 20`) with a `1.18×`
  saturation boost and `0.12..0.72` luminance clamp on `Dispatchers.Default`,
  and stores up to 6 entries in an LRU cache (logging hit/miss + `elapsedMs`
  under `SovereignGPU`). `NowPlayingContentAppleMusic.kt` renders the cached
  bitmap with a `450 ms` `Crossfade` when `LocalSovereignGraphicsBeta` is
  `true` across all tiers (including API 26–30 and `Tier4_Safe`).
  `PlatformBlur.kt` adds `isSovereignFrostedBlurAllowed()` (true through
  `Tier3_Legacy`, false only on `Tier4_Safe`), and `UIExt.kt`
  (`sovereignBarBlurStyle`, `ultraThinBarStyle`) uses it so Haze bars stay
  frosted on `Tier3_Legacy` without altering `allowsBlurEffects()`.
* **Universal Android Governance, EGL14 Quirk Probe & AGSL Fault Latch (Phase 4):**
  `TierGovernor.kt` adds a 25-frame cold-start warmup shield (`WARMUP_FRAME_COUNT`),
  replaces consecutive-frame streaks with rolling P90 `workMs` windows
  (`90`-frame promotion tolerating single GC spikes, `2 × 60`-frame demotion,
  max 2 promotions/session, idle/LTPO-sleep frame filtering), anchors LTPO
  refresh budgets to `display.mode.refreshRate` with asymmetric hysteresis
  (immediate tighten on upward shift, `15 s` sustained loosen), and routes
  `isPowerSaveMode` directly to `Tier4_Safe`. `ShaderTierLadder.kt` maps
  `Tier3_Legacy` on `RUNTIME_SHADER`/`RENDER_EFFECT` to `BLUR_RENDER_EFFECT`
  (consuming the shared `L1` pyramid) while keeping `FIXED_FUNCTION` on
  `ACRYLIC_SCRIM`. `ShaderProvider.android.kt` adds an async 1×1 `EGL14`
  `GL_RENDERER` probe for diagnostics + software-rasterizer clamping and an AGSL
  session fault latch (exception or 3 consecutive `> 25 ms` GPU spikes in
  `SovereignEnvironmentMonitor.android.kt`, which also combines
  `DRAW + SYNC + COMMAND_ISSUE/GPU` metrics and emits a 5 s throttled
  `SovereignGPU` heartbeat).
* **S24 v2 Achievable-Cadence Calibration & Analytical SDF / Inline Kawase (Phases 1–2):**
  `TierGovernor.kt` adds 60-frame post-warmup cadence calibration (`DisplayCadenceClass`):
  on `>= 90 Hz` panels where `calibrationGpuP50 > 6.0 ms` (e.g. Adreno 613 @ 120 Hz),
  `STANDARD_60_ON_HRR` calibrates `T_target = 16.67 ms` (`promoteP90 = 9.67 ms`,
  `demoteP90 = 14.33 ms`) while leaving list scrolling unlocked at display Hz.
  `ShaderTierLadder.kt` adds `GlassRenderStrategy.RUNTIME_SHADER_KAWASE` (`Tier3_EcoGlass`)
  so `RUNTIME_SHADER` devices at `Tier3_Legacy` keep full refraction, Fresnel rim,
  vibrancy, and inline 4-tap rotated Kawase micro-blur (`uInlineBlurPx > 0`, 0 blur FBOs)
  instead of dropping to flat `ACRYLIC_SCRIM`/`BLUR_RENDER_EFFECT`.
  `LiquidGlassCore.sksl` and `LiquidGlassSource.kt` upgrade to the 12-uniform contract
  (`uSize`, `uPadPx`, `uCornerRadii`, `uRimWidthPx`, `uRefractPx`, `uDispersion`,
  `uInlineBlurPx`, `uPressProgress`, `uTintColor`, `uVibrancy`, `uAdaptiveDarkStrength`,
  `backdrop`), replacing 4 finite-difference SDF evaluations with analytical `sdgRoundedBox`,
  eliminating `pow()` with 4-MUL polynomial Fresnel, and adding `uPadPx` halo zeroing.
  `AgslDialect.kt` promotes `uniform half[234]` to `uniform float[234]`, and
  `ShaderProvider.android.kt` / `ShaderProvider.skiko.kt` bind all 12 uniforms across
  `RUNTIME_SHADER_DISPERSION`, `RUNTIME_SHADER_SINGLE_TAP`, and `RUNTIME_SHADER_KAWASE`.
* **S24 v2 Single-FBO Padded Widget Crops & Shared Container Backdrop (Phase 3):**
  `LiquidGlass.kt` deletes the full-screen `clearLayer` (`0.5×`) and `frostedLayer`
  (`0.25×`) pyramid FBOs, keeping a single `sovereignLayer` `RenderNode` display list
  with `sceneVersion` dirty tracking and per-frame `30 / 60 / 120 Hz` scroll pacing
  (`SovereignPyramidPacer`). `LiquidGlassContainer.kt` (`drawSovereignInteractiveGlass`)
  records one padded `widgetCropLayer` per widget (`P = min(max(blurRadiusPx, refractPx), 16.dp)`,
  scale `S` from `BackdropResolutionPolicy.frostedCropScale` / `clearCropScale`), skips
  re-recording when `sceneVersion`, window position, scale, and size are unchanged, and
  draws a `0.5.dp` hairline outer bevel on the `1.0×` host canvas when `S < 0.70`.
  `LiquidGlassTabBar.android.kt` provides `LocalParentGlassBackdrop` from the capsule's
  single padded crop so the sliding TabBar blob reads directly from its parent crop using
  draw-phase `localOffsetInParent` (`0` scene captures, `0` blur passes, and `0` drag lag).
* **S24 v2 Surface Budget Cap, Viewport Culling & Driver Guardrails (Phase 4):**
  `LiquidGlass.kt` and `LiquidGlassContainer.kt` cap simultaneous full-optics
  `LiquidGlassCore.sksl` crops to `MAX_FULL_OPTICS_SURFACES = 3` (preventing `frosted=6`
  over-allocation; `LocalParentGlassBackdrop` child overlays are exempt because they
  reuse the parent crop, capped `ownsBackdropLayer == false` surfaces degrade on
  API 33+ to `AcrylicScrimGlassEngine` instead of mutating `sourceLayer.renderEffect`,
  `opticsSlotTick` lets overlapping `AnimatedVisibility` surfaces re-acquire freed
  slots once exiting bars dispose, `shouldCaptureDedicatedCrop` + `readFlushTick()` keep
  both Tier 2/3 fold-morph crops and `rememberParentGlassBackdrop` parent crops aligned
  with changing size/position during `slideInVertically` and fold/unfold transitions,
  `shouldDegradeToAcrylicScrim` degrades unrecorded `0x0` dedicated crops to
  `AcrylicScrimGlassEngine` instead of feeding empty layers into `LiquidGlassCore.sksl`,
  `MiniPlayer` aligns its `liquidGlass` and `Card` shape to `RoundedCornerShape(16.dp)`
  so the `8.dp`-inset thumbnail clears the corner curve, and
  `acrylicBackdropTranslateOffset` subtracts `padPx` when `ownsBackdropLayer == true`)
  and cull off-screen/zero-alpha widgets via `boundsInWindow()` overlap
  checks before `widgetCropLayer.record`. `UIExt.kt` (`sovereignBarBlurStyle`) adds an
  `isScrolled` gate so Haze TopBars skip blur when `scrollOffset == 0` while preserving
  `remember` stability. `SovereignEnvironmentMonitor.android.kt` raises the AGSL fault
  latch to 3 consecutive `> 35 ms` GPU spikes and logs `tierLabel` + `cadenceClass` in
  the 5 s `SovereignGPU` heartbeat.
* **Unified `GlassMaterialResolver` & Multi-Tier Contrast Parity:**
  `GlassMaterialResolver.kt` (`:streamify-graphics` `commonMain`) owns the Blur-to-Opacity
  Compensation Law (`TIER_1_FULL_GAUSSIAN` `0.30..0.62` dark / `0.62..0.82` light through
  `TIER_4_SOLID_TINT` `0.84..0.92` dark / `0.90..0.95` light), theme-inverted luminance
  curves (`smoothstep(0.12, 0.85, luma)` in Dark Mode vs. `smoothstep(0.88, 0.15, luma)`
  in Light Mode), and role polarity (`CHROME_BAR`, `FLOATING_FAB`, zero-FBO `ACTIVE_PILL`
  with luminous white elevation in Dark Mode, and `SHEET_SURFACE`). `LiquidGlassCore.sksl`
  and `LiquidGlassSource.kt` upgrade Tier 3 inline Kawase to 8-tap dual-ring (`7.5.dp`)
  and raise the scrim clamp ceiling to `0.96`; `ShaderProvider.android.kt`,
  `ShaderProvider.skiko.kt`, `AcrylicScrimGlassEngine.kt`, and `LegacyRedirectGlassEngine.kt`
  (retained as Tier 4 fallback with explicit tech-debt marker) consume `ResolvedGlassMaterial`
  uniformly. `LiquidGlassContainer.kt` smooths `backdropLuma` via draw-phase EMA, adds
  stationary `8.dp` `sovereignShadow`, and skips nested FBO capture for `ACTIVE_PILL` in
  `LiquidGlassTabBar.android.kt`; `App.kt` keeps a calibrated bottom edge vignette (`0.44f`
  dark / `0.34f` light); and `SettingScreen.kt` + `SovereignGraphicsRuntime` expose a
  live `ManualGlassTierOverride` preview selector (`GlassMaterialResolverTest`).
* **Atomic Tier Pinning on `GlassRenderRequest`:** `GlassRenderRequest.renderTier`
  carries the composition-time `activeTier` alongside its recorded `cropScale`
  from `LiquidGlassContainer.kt` into `ShaderProvider.android.kt`
  (`resolveEffectiveRenderTier`), preventing mixed-tier rendering when
  `TierGovernor` switches tiers before recomposition completes.
* **Pre-Blurred `AppleMusicMeshBackdrop` (Zero Full-Screen Blur Pass):**
  `AppleMusicMeshBackdrop.kt` replaces the `32×32` + full-screen
  `.sovereignBlur(44.dp)` pass with an aspect-matched `48×96` (portrait) /
  `96×48` (landscape) mesh resampled in linear RGB (`resampledLinear`) and
  pre-blurred once per track on `Dispatchers.Default` via a 2-pass separable
  clamp-to-edge Gaussian (`blurLinearMeshToArgb`, `radius = 8`, `sigma = 4.2`),
  drawn with `Paint(isDither = true, filterQuality = FilterQuality.Low)` for
  1-tap GPU bilinear upscaling without OLED banding or API < 31 / Tier 3–4
  unblurred fallback (`AppleMusicMeshBackdropTest`).
* **Weft `0.4.0` Draw-Phase Isolation, Zero-Collector `PlayerBottomSheet`, `WeftBackdropGate` & `360 px` Hardware Textures (`dev.weft:weft-*`):**
  - **Draw-Phase-Only 120 Hz Motion:** Replaced all 10 `rememberWeftAnimatedPhase` (`State<Float>`) call sites with `rememberWeftPhaseSource` + `Modifier.weftPhaseCanvas` / `Modifier.weftPhaseLayer` + `CrossfadeShimmerText` (`WeftMotionLocals.kt`, `SireenBrandingBadge`, `WrappedHomeCard`, `PlaybackIndicators`, `FullscreenLyricsContent`, `MiniPlayer`, `AppleMusicShared`, `NowPlayingContent*`), and quantized `rememberTimelineProgressState` (`PlayerTimelineLeaf.kt`) to 1-second boundaries when `WeftPlayheadChannel` drives the 120 Hz seekbar (`PlayerTimelineRecompositionTest`).
  - **Zero-Collector Collapsed Sheet:** Set `preserveContentWhenCollapsed = false` on `PlayerBottomSheet` in `App.kt` so `NowPlayingScreenContent` unmounts completely while collapsed (0 `StateFlow` collectors on Home / cold start) while preserving `PlayerSheetState` spring physics.
  - **Backdrop Fling Gate & Hardware Cover Sizing:** Wired `WeftBackdropGate` (`0.25×` `32 px` config, `33.3 ms` min interval, fling freeze) into `SovereignBackdropState` (`LiquidGlass.kt`), enabled `allowHardware(true)` + `Precision.INEXACT` on Coil `ImageLoader` (`SimpMusicApplication.kt`), and clamped Home shelf/header `ImageRequest`s to `360 px` (`HomeScreen.kt`, `HomeSpeedDialShelf.kt`, `HomeBrainShelves.kt`).
* **Weft `0.5.0` Boot Gate, Morph Deferral, `0.25×` Ambient Plane, Scroll Bus & Draw-Phase Shimmer (`dev.weft:weft-*`):**
  - **Cold-Start `WeftBootGate` & Shimmer Fix:** Wired `WeftBootGate` into `ColdStartGate` (`ColdStartGate.kt`) and `LiquidGlass.kt` (`!WeftBootGate.isWarmed` Frame-0 scrim fast-path), and replaced `Modifier.shimmer()` (`UIExt.kt`) `composed { rememberInfiniteTransition }` with draw-phase `rememberWeftPhaseSource` + `Modifier.weftPhaseCanvas`.
  - **Morph Deferral & `0.25×` Ambient Plane:** Gated `PlayerBottomSheet` (`PlayerBottomSheet.kt`) expanded content mounting until `state.isExpanded && !state.isDragging` under `WeftConfig.enableSheetMorphProxy`, and routed `AppleMusicMeshBackdrop` (`AppleMusicMeshBackdrop.kt`) through `0.25×` quantized `WeftRenderPlaneState` under `WeftConfig.multiRatePlaybackPlanes`.
  - **Scroll Velocity Bus & `32×32` Palette Decode:** Wired `WeftScrollVelocityBus` + `Modifier.weftTrackScroll` on `HomeScreen.kt`'s `LazyColumn` and clamped `ArtworkPaletteCache` extraction `ImageRequest` to `.size(32, 32)`.
* **Weft `0.6.0` Warm Sheet Slot & Full-Screen Recorder Cuts (`dev.weft:weft-*`):**
  - **Unused Recorder Deletions:** Deleted `Modifier.hazeSource(hazeState)` on `AppNavigationGraph` (`App.kt`), gated `App.kt` `layerBackdrop(backdrop)` with `!playerSheetState.isExpanded`, restricted `NowPlayingContentAppleMusic.panelBackdrop` (`layerBackdrop`) to `Platform.Desktop`, and replaced `CompositingStrategy.Offscreen` + `BlendMode.DstIn` in `HomeScreen.chipStripEdgeFades` with foreground gradient fades.
  - **Warm Sheet Slot & Wave Path Step:** Wired `WeftWarmSheetSlot` into `PlayerBottomSheet.kt` (`WeftConfig.enableWarmSheetSlot`, `LocalWeftCollectorActive` collector parking) and reduced `WavySeekBar` path vertex density (`wavelengthPx / 8f`).
