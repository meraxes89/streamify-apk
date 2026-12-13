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
* Status: **Active** (Apple matrix landed on `feat/gpu-universal-apple-matrix` → `integration/sovereign-graphics`; presentation-pacing feeds + Skiko layer-effect GPU lane on `feat/sovereign-gpu-pacing-skiko`, Phases 6–8)
* Owner: graphics subsystem (`docs/gpu/`)
* Decision record: [ADR-012](../adr/ADR-012-sovereign-gpu-engine.md) · [ADR-013](../adr/ADR-013-sovereign-gpu-beta-toggle.md)
* Specification: [docs/gpu/ARCHITECTURE.md](../gpu/ARCHITECTURE.md) · [docs/gpu/CI_TESTING_SPEC.md](../gpu/CI_TESTING_SPEC.md)
* Module root: `streamify-modules/streamify-graphics/`

<!-- doc-verified-against: ce77bd5bde2afdb8a9aa196149e20efeac868777 -->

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

**Android API 26–30 blur fallbacks (#538 P2).** Live `RenderEffect` blur exists only from
API 31, so composeApp splits the gate: `isLyricsBlurSupported()` is true on all of Android 8+
while `isLiveRenderEffectBlurSupported()` (API 31+) decides live vs pre-blurred routing
(pure SDK predicate pinned by `PlatformBlurGateTest`). The LYRICS/QUEUE frosted backdrop
runs through `SovereignArtBlurCache` whenever live blur is unavailable (not only under the
beta), and the top band paints the mesh `topEdge` or the cache-blurred still. The mesh
backdrop itself was already CPU pre-blurred on every API. Lyrics depth-of-field follows the
same pattern (#538 P4): distant lines crossfade to 0.25× pre-blurred bitmaps from
`LyricsLineBlurCache` (LRU 24, plain integer box blur off the draw path) and the
held-word glow masks its pre-blurred copy per letter, so API 26–30 matches the API 31+
picture with zero per-frame CPU blur and no RenderScript.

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
`src/skikoCommonMain/.../engine/ShaderProvider.skiko.kt` (layer-effect lane +
snapshot fallback),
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

On the primary layer-effect lane, DRS comes from the recording side: the app
records the dedicated backdrop crop at the tier's `cropScale` (Tier 2 frosted
0.55× / clear 0.75×; see Phase 7), so the shader evaluates at the reduced
raster size — at 3x density the Tier 2 frosted crop is ~1/9th the pixels of a
full-res capture. On the snapshot fallback lane, the density-based
`captureScale` row above still applies: the pass renders at the reduced
capture resolution and the engine upscales with hardware bilinear filtering
(`FilterQuality.Low`). (The former dedicated `DynamicResolutionOffscreenPass`
was deleted in Phase 8 — zero production callers.)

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
| Governor transitions | `desktopTest/.../governor/TierGovernorTest.kt` | thermal ladder (T3/T4), stepped P90, LPM Tier 4 clamp + 60 Hz pin, 120 Hz vs 60 Hz budgets, cadence recalibration, hysteresis, race-freedom |
| DRS policy | `desktopTest/.../governor/BackdropResolutionPolicyTest.kt` | the full (tier × density) decision table |
| Layer-effect seam | `desktopTest/.../engine/LayerEffectGoldenTest.kt` | filter-input binding, blur chaining, builder snapshot semantics vs the child-shader reference |
| Bridge smoke | `iosTest/.../di/GraphicsEnvironmentBridgeTest.kt` | attach/detach/idempotency on the simulator, live thermal read |
| Kotlin/Native compile | `.github/workflows/_ci-graphics.yml` | `compileKotlinIosArm64` + `compileKotlinIosSimulatorArm64` (ubuntu, klib) and `iosSimulatorArm64Test` (macOS runner) — zero warnings, zero linker failures |
| API 27 class-loading (Job 2, #631) | `androidHostTest/.../engine/ShaderProviderApi27Test.kt` via `:testAndroidHostTest` | Robolectric `@Config(sdk = [27])`: `ShaderProvider.probe()` classifies `FIXED_FUNCTION`/`Tier3_Legacy` and every tier resolves the zero-shader scrim engine with no `NoClassDefFoundError` for `RuntimeShader`/`RenderEffect` |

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
* **Presentation-pacing feeds, off-Android (Phase 6, #405 follow-up):**
  `BindSovereignGraphicsEnvironment` iOS/Desktop/Web actuals now run the shared
  `PresentationPacingFeedEffect` (`composeApp/.../ui/theme/SovereignGraphicsFrameMonitor.kt`):
  each display-linked animation-frame tick (`withInfiniteAnimationFrameNanos` —
  CADisplayLink on iOS, Skiko vsync under `DesktopFrameGovernor` on Desktop,
  rAF on Web) forwards one `recordFramePacing(PRESENTATION_PACING)` sample, but
  **only when the root draw actually happened** since the previous tick
  (`Modifier.sovereignFrameTiming` pokes `PresentationPacingProbe` per draw;
  idle/static ticks feed nothing, zero idle wakeups, and minimized/hidden
  windows suspend the frame clock entirely). A raw vsync delta equals the frame
  period even for zero work, so it can never stand in as pacing work: cadence-held
  ticks feed the measured CPU draw duration as the pacing lower bound, while
  ticks beyond 1.5× the effective period feed the raw delta as dropped-frame
  evidence (GPU-bound workloads break cadence and demote even when CPU draw is
  fast). Desktop passes `DesktopFrameGovernor.currentFrameIntervalNanos()` as the
  effective period while unfocused, so its intentional 30 fps quantization never
  reads as dropped frames. The governor leaves `CONSERVATIVE_HOLD` on these
  targets on the first reliable sample; Android's `PLATFORM_FRAME_METRICS`
  path (and its `hasPlatformFrameMetricsBridge` suppression of the CPU probe)
  is unchanged.
* **Skiko layer-effect GPU lane & platform-free dedicated crops (Phase 7):**
  `SkikoRuntimeShaderEngine` gains a primary layer-effect lane mirroring
  Android's AGSL engine: per-surface `RuntimeShaderBuilder`s (filter creation
  snapshots builder state — pinned by `LayerEffectGoldenTest`), the canonical
  shader attached to the backdrop `GraphicsLayer` via
  `ImageFilter.makeRuntimeShader(builder, "backdrop", blurInput).asComposeRenderEffect()`
  for the draw (set/restore discipline and `ownsBackdropLayer` retention mirror
  Android), blur chained as the filter input with Compose's radius→sigma
  conversion, and press/tint/adaptive quantities quantized (1/32 and 1/255 steps)
  before the `AgslUniformState` change check so animated frames do not rebuild
  filters. Eligibility mirrors `shouldDegradeToAcrylicScrim` (owned recorded
  crop or pre-blurred input); ineligible/faulted requests fall through to the
  retained snapshot offscreen lane and stopgap composite, and a fault latches
  session-wide via `reportAgslFault`. `SkikoLiquidGlassProgram` construction
  now also materializes the runtime-shader filter (Track D). In `composeApp`,
  `drawSovereignInteractiveGlass` records dedicated padded crops on **all**
  platforms (the `isAndroid` gate is gone; `shouldUseDedicatedCropLayer` is the
  pure platform-free predicate, pinned in `SovereignBackdropPyramidTest`), so
  Skiko slot-holding surfaces get real GPU refraction at the tier `cropScale`
  instead of the stopgap composite. The Android-only parent-blob pyramid
  (`rememberParentGlassBackdrop`) is unchanged.
* **Dead-pass removal & doc reconciliation (Phase 8):** the dedicated
  `DynamicResolutionOffscreenPass` (131 LOC, zero production callers — only its
  own test and doc comments referenced it) is deleted with its test; DRS
  coverage now lives in `BackdropResolutionPolicyTest` (decision table) and
  `LayerEffectGoldenTest` (seam semantics), and doc references in
  `BackdropResolutionPolicy`, `ShaderProvider.skiko.kt`, and
  `docs/gpu/CI_TESTING_SPEC.md` point at the cropScale/layer-effect mechanism.
  The snapshot lane (`GlassBackdropSnapshot`, `SkikoOffscreenGlassPass`,
  engine fall-through, `GlassRenderRequest.snapshot` plumbing) is **retained**
  as the engine fallback and golden harness for now: its removal was gated on
  the layer-effect lane being proven green in CI on the macOS/Desktop runners,
  which has not happened yet at the time of writing, so deleting the fallback
  first would trade a known-safe lane for an unproven one. Also reconciled:
  `TierGovernor` KDoc (P90 windows, LPM → Tier 4, promotion contract),
  the beta default in the module README (default **on**), `ARCHITECTURE.md`
  §2 (canonical 12-uniform shader spliced verbatim) / §3 (P90 budgets,
  LPM Tier 4, demote-only `GpuProfileClassifier` exception), and the CI spec's
  governor bullets.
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
  from `LiquidGlassContainer.kt`; `TierGovernedGlassEngine`
  (`GraphicsModule.kt`, `resolveGlassDispatchTier`) dispatches on that pinned
  tier ahead of the governor's live tier, and `ShaderProvider.android.kt`
  re-resolves it via `resolveEffectiveRenderTier`, so engine strategy always
  matches the recorded crop when `TierGovernor` switches tiers before
  recomposition completes (#552). Full-optics slots are held through
  `OpticsSlotLease` (`LiquidGlassContainer.kt`): a keyless remembered lease
  that acquires once per backdrop owner and releases idempotently on
  visibility/tier flips and disposal, replacing the keyed-state
  `DisposableEffect` release that could leak a slot and degrade the
  MiniPlayer/tab bar to the sharp acrylic lane.
* **Pre-Blurred `AppleMusicMeshBackdrop` (Zero Full-Screen Blur Pass):**
  `AppleMusicMeshBackdrop.kt` replaces the `32×32` + full-screen
  `.sovereignBlur(44.dp)` pass with an aspect-matched `48×96` (portrait) /
  `96×48` (landscape) mesh resampled in linear RGB (`resampledLinear`) and
  pre-blurred once per track on `Dispatchers.Default` via a 2-pass separable
  clamp-to-edge Gaussian (`blurLinearMeshToArgb`, `radius = 8`, `sigma = 4.2`),
  drawn with `Paint(isDither = true, filterQuality = FilterQuality.Low)` for
  1-tap GPU bilinear upscaling without OLED banding or API < 31 / Tier 3–4
  unblurred fallback (`AppleMusicMeshBackdropTest`).
* **Native Performance Parity Phase 1 (Zero External Dependencies):**
  - `SovereignPyramidPacer.markSceneCaptured()` in `LiquidGlass.kt` eliminates
    the self-induced trailing VSYNC re-record loop after `layer.record`, and
    `Modifier.layerBackdrop` draws live `drawContent()` while freezing backdrop
    captures during `SovereignBackdropRegistry.isScrollInProgress` (refcounted via
    `BindSovereignScrollPacing`, #595) with a single trailing flush on scroll settle (`SovereignBackdropPyramidTest`).
  - `App.kt` gates `Modifier.layerBackdrop(backdrop)` with `!playerSheetState.isExpanded`
    and drops the unused `Modifier.hazeSource(hazeState)`; `NowPlayingContentAppleMusic.kt`
    gates `panelBackdrop` `layerBackdrop` to `Platform.Desktop` only.
  - `HomeScreen.kt` (`chipStripEdgeFades`) replaces `CompositingStrategy.Offscreen` +
    `BlendMode.DstIn` with direct gradient edge scrims, and caps Home artwork
    decodes (`HomeScreen.kt`, `HomeBrainShelves.kt`) to `360px`.
  - `SharedViewModel.kt` deduplicates `nowPlayingState` by `videoId` only, and
    `PlayerTimelineLeaf.kt` provides `Flow<TimeLine>.quantizeToSeconds()` (`1 Hz`
    text recomposition, verified by `PlayerTimelineRecompositionTest`) plus `~15 Hz`
    crossfade hue stepping.
  - **Backstack/off-screen residency audit (#599):** the Graphics PSS tour residue is
    dominated by Coil's decoded-bitmap cache (bounded to 64MB by #581) and driver-managed
    Skia/Vulkan caches, not by retained screens: Navigation Compose disposes stopped
    destinations' compositions (saveState retains ViewModels + saved scroll/query state only,
    no bitmaps — `SharedViewModel` holds exactly one artwork bitmap, overwritten per track),
    `rememberGraphicsLayer()` auto-releases on dispose (upstream `GraphicsContextObserver`),
    Kyant `rememberLayerBackdrop` delegates to it, and `SovereignBackdropRegistry` unregisters
    on dispose. In-memory caches are already strictly bounded and tiny (`AppleMusicMeshCache`
    8 grid entries, `SovereignArtBlurCache` 6×128px, `ArtworkPaletteCache` 128 color entries,
    seed cache 128 colors), so no trim wiring was added — clearing them under memory pressure
    would save ~0.5MB at the cost of recompute flashes on return. The one bitmap held outside
    Coil's eviction reach is `PlayerArtworkHandoff`'s single published bitmap; `publish` now
    rejects estimated decodes over 16MB (today's largest publisher is ~9MB at tablet prewarm
    sizes, so behaviour is unchanged; Coil memory-hit on expand is unaffected). Collapsed-sheet
    backdrop pyramids stay retained while collapsed (recording stops when unplaced; textures
    are reduced-scale) — releasing them would force an expand first-frame re-record.
  - **Scroll pacing refcount (#595):** `SovereignBackdropRegistry.isScrollInProgress` is now
    holder-counted (`acquireScrollPacing`/`releaseScrollPacing`; trailing flush only when the
    count reaches zero), replacing the single-writer boolean that Home alone drove — nested or
    concurrent screens (Search's five list/grid states, Library grid + list, Album/Playlist/
    Artist/LocalPlaylist main lists and Artist/Album horizontal rows) bind via
    `BindSovereignScrollPacing(scrollableState)`, which acquires on scroll start and releases
    on settle or dispose, so pacing can neither stick nor be cleared early by a sibling's
    dispose. `App.kt`'s route-change boolean reset is removed (binder dispose supersedes it).
    Stacked `layerBackdrop` + `hazeSource` captures on Search/Library/Album/Playlist/Artist are
    both genuinely consumed (glass chips/buttons refract `chipBackdrop`/hero backdrops while
    top scrims blur `hazeState`) and are kept; pacing freezes only the sovereign pyramid.
    Pinned by `SovereignBackdropPyramidTest` refcount cases.
* **Native Performance Parity Phase 2 (Sheet, Mesh Cache, & Draw-Phase Shimmer):**
  - `PlayerBottomSheet.kt` switches `CompositingStrategy.Offscreen` to
    `CompositingStrategy.ModulateAlpha` during sheet alpha fades and defers mounting
    expanded `NowPlayingScreen` content while `state.isDragging` (`App.kt` sets
    `preserveContentWhenCollapsed = false`).
  - `AppleMusicMeshBackdrop.kt` caches the blurred mesh + scrim in a `0.25×`
    quantized `GraphicsLayer` (`quantizedAmbientSize`, verified by
    `AppleMusicMeshBackdropTest`), re-recording only when `incoming != null` or
    mesh/seam inputs change.
  - `UIExt.kt` (`Modifier.shimmer()`) and `FullscreenLyricsContent.kt`
    (`AnimatedLyricsGradientBackground`) move `Brush` creation and animation reads
    into `drawBehind`, eliminating `onGloballyPositioned` and per-frame composition
    invalidations.
* **Native Performance Parity Phase 3 (AutoPark Loops, `NativePlayheadClock`, & Quantized Blur):**
  - `MotionLocals.kt` introduces `LocalPlaybackActive` (provided in `App.kt` from
    `controllerState.isPlaying`), `NativePlayheadClock` (updated by `SharedViewModel.kt`
    on `SimpleMediaState` transitions for zero-recomposition draw-phase extrapolation),
    and `findActiveLyricIndex` (binary-search lyric index helper).
  - `PlaybackIndicators.kt` (`AudioPlayingIndicator`), `SireenBrandingBadge.kt`, and
    `WrappedHomeCard.kt` replace unconditional `rememberInfiniteTransition` with
    `Animatable` gated on `LocalPlaybackActive` / `LocalReduceMotion`, parking idle
    loops at `0 Hz` when paused and reading `.value` only in draw/graphics layers.
  - `AppleMusicLyricsLines.kt` quantizes `sovereignBlur` radii via `quantizeBlurDp`
    (`0.5.dp` buckets) to bound `RenderEffect` allocations during lyric transitions
    (verified by `NativePlayheadAndBlurTest`).
* **Issue #515 Phase 1 — Mini-Player → Full-Screen Morph Optimizations:**
  - `App.kt` gates `Modifier.layerBackdrop(backdrop)` on derived `isBottomBarVisible`
    (`!playerSheetState.isExpanded && sheetMotion.collapsedAlpha(progress) > 0f`) so
    backdrop recording stays live while `bottomBar` fades out and stops once unplaced;
    skips placement of alpha-0 `Scaffold` when `isSettledExpanded`; passes
    `playerSheetState.isSettledExpanded` instead of mid-spring `isSheetHalfExpanded`;
    and folds predictive back scale into `PlayerBottomSheet`'s `contentScale`.
  - `PlayerBottomSheet.kt` and `PlayerSheetContainer.kt` preserve expanded content when
    collapsed (`preserveContentWhenCollapsed = true`, measuring always and gating
    placement), use `CompositingStrategy.Offscreen` while `0f < progress < 1f`, keep
    `clip = true` when visible, route both paths through `PlayerSheetMotion` midpoint
    alphas with full-alpha container fill, and cache exact-progress `MemoizedOutlineShape`
    + `Outline` + `Stroke` instances across `graphicsLayer` and `drawWithContent`
    (`PlayerSheetContainerTest`).
  - `PlayerSheetState.kt` dispatches direct `DraggableState` `snapTo` updates (no
    frame-batching lag) with a unified `spatialSpec`, while `MiniPlayer.kt` and
    `MiniPlayerSwipe.kt` keep local swipe-dismissal batching.
  - `PlayerTimelineLeaf.kt` introduces `rememberCrossfadeSweepHead` (`Animatable`
    gated behind `isCrossfading`, replacing unconditional `rememberInfiniteTransition`
    across Spotify, SoundCloud, Apple Music, and M3 Expressive) and wires
    `quantizeToSeconds()` to M3E, Apple Music, and SoundCloud time/status leaves.
* **Issue #515 Phase 2 — Per-Song Palette, Bitmap, & Theme Scheme Propagation:**
  - `ArtworkSeedColor.kt` fixes the Coil `memoryCache` fast-path key check
    (`"artwork-colors:$normalizedUrl"` fallback) and adds
    `getOrExtractSampledThemeSeedColor` so M3E `112px` seed extraction shares
    `ArtworkThemeSeedCache`; `NowPlayingScreen.kt` routes palette extraction through
    `ArtworkPaletteCache.shared.getOrExtract(...)`, removes duplicate
    `getColorFromPalette()` calls, and guards `endColor.animateTo(PlayerBackdropColor)`.
  - `SharedViewModel.kt` (`setBitmap`) deduplicates emissions by bitmap identity and
    `(videoId, thumbnailURL)` so dual Apple Music callbacks do not rebuild shell state.
  - `ColorSchemeMotion.kt` and `Theme.kt` quantize color interpolation to `1/255`
    steps (`quantizeColorSchemeFraction`, verified by `DynamicSongThemeTest`), alias
    both locals to one `ColorScheme` in dark mode and share one `Animatable` in light
    mode (`animateColorSchemePair`), remove `listOf(...)` allocations in `isLegible`,
    and `remember` `resolveArtworkPaletteStyle` / `parseThemeColorHex`.
  - `NowPlayingContentM3Expressive.kt` generates `targetScheme` once per resolved seed
    and animates via `animateColorScheme` instead of ~48 HCT regenerations;
    `NowPlayingContentAppleMusic.kt`, `NowPlayingContentSoundCloud.kt`, and
    `FullscreenLyricsContent.kt` pass `seedColorProvider` to draw-phase leaves instead
    of reading `startColor.value` in style roots.
* **Issue #515 Phase 3 — Artwork Decoding, Blur/Mesh Layer Caching, & Brush Allocations:**
  - `NowPlayingContentAppleMusic.kt` and `NowPlayingContentSoundCloud.kt` pass container
    dimensions via `.size(...)` on player artwork/backdrop requests, unify `diskCacheKey`
    (dropping the `"BIGGER"` suffix mismatch), and replace SoundCloud's second
    full-screen `Offscreen`+`DstIn`+blur copy with a single `AsyncImage` + cached
    `drawWithCache` gradient scrim.
  - `NowPlayingContentAppleMusic.kt` scales the non-Sovereign frosted artwork backdrop
    and `TopBandBlur` to `0.25×` (`fillMaxSize(0.25f)` + scaled blur radius + `4×`
    outer layer scale) and draws `TOP_WASH_UNIT_BRUSH` with `alpha` in `drawBehind`.
  - `AppleMusicMeshBackdrop.kt` adds `AppleMusicMeshCache` (8-entry LRU keyed by
    artwork, seed, and orientation) and `AppleMusicMeshBackdropState` so simultaneous
    backdrop instances share one `Animatable` + `0.25×` `GraphicsLayer` (`AppleMusicMeshBackdropTest`).
  - `AppleMusicShared.kt` adds `appleMusicGradientStops` (running
    `ensureLyricsBackdropContrast()` once per seed) and caches fade brushes in
    `drawWithCache` (`appleMusicVerticalFadeEdges`, `appleMusicFadeBetween`);
    `FullscreenLyricsContent.kt` (`AnimatedLyricsGradientBackground`) reads all
    animated gradient floats in `drawBehind`, and `NowPlayingContentSpotify.kt` caches
    its 25-stop `smoothScrimBrush` in `drawWithCache`.
* **Liquid Glass Audit Phase 1 (Zero-Overhead Off-State, Visibility Gating & Hot-Path Cleanup):**
  - Gated all remaining `Modifier.layerBackdrop(...)` call sites (`AlbumScreen`, `ArtistScreen`,
    `CollectionHeroScaffold`, `FullscreenLyricsContent`, `AnalyticsScreen`,
    `TasteCalibrationScreen`, `LocalPlaylistScreen`, `NowPlayingContentAppleMusic`,
    `PromoBanner`, `ListenTogetherSettingsScreen`, `ListenTogetherScreen`) on
    `LocalLiquidGlassEnabled.current`, plus a central `SovereignBackdropRegistry` disabled
    safeguard in `LiquidGlass.kt` and single-record Kyant `onDrawBackdrop` in
    `LiquidGlassContainer.kt`.
  - Added `LocalGlassSurfaceVisible` + `isVisible` gating in `LiquidGlassContainer.kt`
    (wired from `MiniPlayer.kt` and `App.kt`'s `bottomBar`) so `Gone`/alpha-0 glass
    surfaces release optics slots and skip crop/shader draws; initialized
    `SovereignOffsetHolder.isInViewport = false` until first positioned overlap.
  - Cached `currentTier()` and `currentRefreshRateHz()` in volatile fields in
    `SovereignGraphicsRuntime.kt`, reordered clean early-outs before `isTier4Safe()` in
    `LiquidGlass.kt`, and skipped the duplicate root `sovereignFrameTiming` wrapper when
    `Android24FrameMetricsBridge` is attached (`hasPlatformFrameMetricsBridge`, verified by
    `SovereignGraphicsRuntimeTest`).
  - Removed the unused Skiko offscreen `ImageBitmap` snapshot & dead `bindUniforms` work
    (`LiquidGlass.kt`, `ShaderProvider.skiko.kt`), quantized blur-effect cache keys to
    `0.5.dp` (`ShaderProvider.android.kt`), and wrapped `Modifier.streamifyGlass.kt`
    frozen overloads in `remember(...)`.
* **Liquid Glass Audit Phase 2 (Lazy Engines, Allocation Removal & EMA/Slot Fixes):**
  - Switched `AndroidShaderProvider.engineFor` (`ShaderProvider.android.kt`) to lazy
    per-tier engine construction and removed the throwaway `init` `RuntimeShader`
    compile in `AgslShaderGlassEngine`.
  - Eliminated per-draw allocations across `ShaderProvider.android.kt`,
    `AcrylicScrimGlassEngine.kt`, and `GlassMaterialResolver.kt` by reusing `Path`
    (`effectPath` / `outlinePath`), caching rim `Brush`/`Stroke`/`SolidColor`, removing
    `floatArrayOf(...)` corner arrays, and memoizing `GlassMaterialResolver.resolve`
    (verified by `GlassMaterialResolverTest`).
  - Updated `LiquidGlassContainer.kt` to seed luminance EMA lazily in draw, replace
    `onGloballyPositioned` `boundsInWindow()` `Rect` allocations with offset overlap math,
    and remove the duplicate `tryAcquireFullOpticsSlot()` call in `DisposableEffect`.
* **Liquid Glass Audit Phase 3 (Capture Replay, Split Ticks & Nested Source Unification):**
  - Split `SovereignBackdropState` invalidation into `sourceFlushTick` (trailing-flush source
    wakeups) and `captureTick` (bumped only on actual `layer.record` captures via
    `markCaptured()`), and added `replayOnCapture` on `Modifier.layerBackdrop` for opaque
    root captures in `App.kt` (`drawLayer(sovereignState.layer)` instead of a second live
    `drawContent()`).
  - Provided `LocalWindowBackdrop` from `App.kt` so `SearchScreen.kt` and
    `LibraryScreen.kt` sample the shared window-level capture instead of recording duplicate
    full-screen subtrees.
  - Added a viewport guard to `rememberParentGlassBackdrop` (`LiquidGlassContainer.kt`),
    reset `trailingFlushScheduled` inside `markSceneCaptured()` and wired JVM
    `SwingUtilities.invokeLater` in `SovereignEnvironmentMonitor.jvm.kt` (verified by
    `SovereignBackdropPyramidTest`), added `DisposableEffect` scroll-freeze reset in
    `HomeScreen.kt`, and removed unused `LocalContentScrollInProgress`.
