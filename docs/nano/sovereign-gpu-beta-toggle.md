# Elite plan — Sovereign GPU as a toggle-gated beta, zero change when off

**Scope:** wire existing app rendering through `streamify-modules/streamify-graphics`
(S24 / ADR-010*) **without breaking current UI**, **only when `sovereignGraphicsBeta` is on**.
KMP `@kmp` + Compose `@jetpack-compose` + `@kmp-compose-visuals` + `@compose-graphics`
+ `@sksl-writer`. **Project rules win.** **No timings.** **No `core/`.** **No build.**

> \* Branch already sits on `integration/sovereign-graphics` (no merge needed; all
> work done & committed locally). Graphics **ADR-010** still collides in-tree with
> **ADR-010-kmp-spatial-navigation** + **ADR-011**; **renumber graphics → ADR-012**
> locally, and the new beta-toggle ADR gets the next free number.

---

## 0. Principles (non-negotiable)

1. **Off = byte-identical UI.** `sovereignGraphicsBeta` default **off**. Off path
   returns existing `Modifier.liquidGlass`, `drawInteractiveGlass`, Kyant
   `drawBackdrop`, Haze, `Modifier.blur`, `PlatformBlur`, `Modifier.shadow`,
   `Modifier.background`, `Canvas`, custom `DrawScope` **unchanged**.
2. **On = Sovereign draw-phase**, **never breaks a draw.** `Modifier.streamify*`
   is `drawBehind`; never recomposition; request built once; dynamic inputs are
   `() ->` read **inside draw**. `SovereignGraphicsEngineLocator` →
   `LegacyRedirectGlassEngine`; Tier-4; shader-compile failure; `minTier`;
   `GraphicsEffectRegistry` miss; Koin missing → **fall back to current off output**;
   hard kill-switch.
3. **One choke point per primitive, not per screen.** ~10 `Modifier.liquidGlass`
   + `drawInteractiveGlass` + `drawBackdrop*` inherit; no per-screen rewrite.
4. **Keep names.** `Modifier.liquidGlass`, `PlatformBackdrop`, `GlassInteraction`,
   `rememberGlassInteraction`, `LocalLiquidGlassEnabled`, `isLiquidGlassEnabled`.
   `GlassInteraction` already typealiased to `com.streamify.graphics.api.GlassInteraction`
   (source-compatible; **binary recompile**).
5. **KMP `commonMain` first.** Pure Kotlin/Compose; **no `android.*`/`platform.*`/
   `java.*` in `commonMain`.** Platform only in `androidMain` / `iosMain` /
   `jvmMain` / `desktopMain` / `wasmJsMain` / `skikoCommonMain`. **No `jvmAndroid`.**
   No new expect/actual unless a second platform needs it. Reuse `streamify-graphics`.
6. **Shader discipline.** One canonical **SkSL** source; Android **AGSL** via
   `AgslDialect.transpile` + `validateAgslCompatible`. Android `RuntimeShader`
   **API 33+** in `@RequiresApi` isolated class + `Build.VERSION.SDK_INT` gate;
   **API 26–32 fallback**; minSdk **26**; Vivo 1712 acrylic. **API 27 never links**
   `RenderEffect`/`RuntimeShader`. Skiko `RuntimeEffect.makeForShader` compile
   wrapped. iOS `RuntimeShaderBuilder.makeShader` **bakes uniforms → rebuild per
   frame**; `asComposeShader`. `Skia Shader` ≠ Compose `Shader`. **1 shader > chain.**
7. **No per-frame waste.** `remember`, no uncached `RuntimeShader`/`RuntimeEffect`/
   `Paint`/`Path`/`Brush`, `rememberGraphicsLayer`, remembered/rewound `Path`,
   `@Stable`, `key`, `derivedStateOf`, read in draw not composition. `@Volatile`;
   **no `@Synchronized`.**
8. **GPU scope honesty.** Compose already GPU-renders via Skia. Sovereign adds
   glass + effects + **GPU data textures**. **Not** GPU-offloadable: network, DB/
   Room, **audio DSP (S08)**, sync (S11), ViewModels, navigation. **Don’t** route
   every `Canvas.drawRect` to SkSL.
9. **Koin, not Hilt.** `streamifyGraphicsModule`. Flag lives in `DataStore` →
   `StateFlow`; VM exposes flag only; **GPU wiring stays in UI/draw + module**.
10. **Contract.** `core/` no; no new module; **no new dep** (branch adds
    `compose-animation` + `koin-core`, rationale required); `check_agent_skills`
    pass; `verify_docs` + `docs_ledger_check`; `S24` + pin; `CHANGELOG`; ADRs;
    tests + docs same PR; small PRs. **Not run.**

---

## 1. Current truth (scanned full Kotlin tree, read-only; `core/` untouched)

- `:streamify-modules:streamify-graphics` (`com.streamify.graphics`) **inert**;
  **no app `Modifier.streamify*` call sites.** `streamifyGraphicsModule` loaded
  on **Android / iOS / JVM / wasm** (not **Vivo**). `GlassInteraction` already
  routed through module. **No `PowerManager`→`TierGovernor`. Android refresh `60.0`.**
- App rendering = **Kyant `com.kyant.backdrop`** (`PlatformBackdrop`, `rememberBackdrop`,
  `layerBackdrop`, `drawBackdrop`, `drawBackdropCustomShape`, `vibrancy`,
  `colorControls`, `blur`, `lens`, `Highlight`, `Shadow`, `InnerShadow`) +
  `Modifier.drawInteractiveGlass`, `Modifier.liquidGlass` + `LocalLiquidGlassEnabled`
  + `isLiquidGlassEnabled`, `rememberGlassLuminance`, **Haze** `hazeSource`,
  `hazeBlur`, `rememberHazeState`, `barBlurStyle`, `ultraThinBarStyle`, `HazeMaterials`,
  `Modifier.blur`, `PlatformBlur`, `isLyricsBlurSupported`, `Modifier.shadow`,
  `Modifier.background/border/alpha/clip`, `Modifier.graphicsLayer`, `RenderEffect`,
  `Brush`, `BlendMode`, `Canvas`, `DrawScope`, `drawBehind`, `drawWithContent`,
  `drawWithCache`, `rememberGraphicsLayer`, `withFrameNanos`, `DesktopFrameGovernor`;
  ~**122** custom-draw sites. **`GlassInteraction` identical** (0.5/300/0.001,
  observe-only, `1.12×`, glow `BlendMode.Plus` α0.18 r1.2).
- **Existing liquid-glass toggle.** Keep it; add second flag.
- `Modifier.streamifyVisualizer` = **CPU `drawSpectrum`**, **not GPU**. Real GPU
  visualizer = `VisualizerEffect` + `Modifier.streamifyEffect` + `FftDataTexture`
  + `EffectUniformSlot.DataTexture`.
- Compose already GPU; **Skiko** common. New skills `kmp-compose-visuals`,
  `compose-graphics`, `sksl-writer`, `kmp` **additive**, project rules win;
  **Skia-Labs `// kind=shader`/`iTime`/`iResolution` is not project canonical**;
  `sksl-writer` says Skia Labs, **`streamify-graphics` + `AgslDialect` win.**

---

## 2. Two independent flags

- **Existing `isLiquidGlassEnabled`** + `LocalLiquidGlassEnabled`. Off →
  `surfaceContainerHighest@0.8` for `liquidGlass`; Desktop forces true. **Keep.**
- **New `sovereignGraphicsBeta`**, default **off**, per-user + remote kill.
  `off` ⇒ current everything (zero backdrop readback/capture, zero governor hooks).
  `on` **and** (`isLiquidGlassEnabled` for glass) ⇒ Sovereign.
  **Windows `SkikoDesktopBackendConfig.install()` runs pre-Compose in `Main.kt`**
  (cannot live-toggle via `DataStore`; keep startup D3D11 pinning or gate via
  restart/env only). Keep `streamifyGraphicsModule` bound lazily — **no runtime
  Koin unload/rebind**; toggle gates UI/capture/governor hooks +
  `SovereignGraphicsEngineLocator.reset()`. Expose read-only diagnostics
  (`RenderTier`, renderer description, `GraphicsTelemetry` fallback/error count)
  next to the beta toggle so silent fallback is visible during testing.
  `@kmp` commonMain.

---

## 3. Rendering decision tree (`@compose-graphics` + `@kmp-compose-visuals` + `@kmp`)

| Need | Off / current | On (`sovereignGraphicsBeta`) | KMP home |
|---|---|---|---|
| Liquid glass | Kyant `liquidGlass` / `drawInteractiveGlass` | `Modifier.streamifyGlass` / `streamifyInteractiveGlass` | `commonMain` |
| Backdrop snapshot | `PlatformBackdrop` (`LayerBackdrop`) / `layerBackdrop` / `rememberBackdrop` | `beta`-gated `LayerBackdrop` → `GraphicsLayer` / `rememberGlassBackdrop` bridge + source-to-target bounds/UV mapping → `streamifyGlass`; **zero capture/readback when off; no feedback loop** | `commonMain` |
| Luminance | `rememberGlassLuminance` (5×5 GPU→CPU) | `luminance`, `scrimColor`, `darkenAmount`, `vibrancy`, `specularIntensity`; `rememberGlassBackdrop` | `commonMain` |
| Press | `GlassInteraction` / `rememberGlassInteraction` | **same** `GlassInteraction`; `pressedScale`; observe-only | `commonMain` |
| Blur | `Modifier.blur`, `PlatformBlur`, Kyant `blur`, Haze | Sovereign effect/glass; **don’t blanket replace Haze** | `commonMain` + platform |
| Backdrop effects | `vibrancy`, `colorControls`, `lens`, `drawBackdropCustomShape` | `GlassRenderRequest`, `PrimitiveTokens`, `streamifyGlass` | `commonMain` |
| Bar blur | `hazeBlur` / `barBlurStyle` / `ultraThinBarStyle` | only if parity; **fallback** | `commonMain` |
| Custom fragment | `RenderEffect` / `RuntimeShader` / `Canvas` | `Modifier.streamifyEffect`, `GraphicsEffect`, `GraphicsEffectRegistry`, `EffectUniformSlot`, `fallbackColor`; or `SovereignGraphicsEngine` | `commonMain` SkSL + platform adapters |
| Non-fragment `Canvas` | unchanged | **not convertible**; leave | unchanged |
| Pixel shader direct | app `graphicsLayer renderEffect` | prefer `Modifier.streamifyEffect` + `GraphicsEffect` under flag | `commonMain` + platform |
| GPU data texture | CPU `streamifyVisualizer` / app spectrum | `VisualizerEffect` + `streamifyEffect` + `FftDataTexture` + `GpuDataTexture` + `DataTexture` + `VisualizerSource` | `commonMain`; **S08 DSP stays CPU** |
| Glass backdrop | `rememberGraphicsLayer` + Kyant | `rememberGlassBackdrop`, `GlassBackdropSnapshot` | `commonMain` |
| Frame pacing | `DesktopFrameGovernor`, vsync | `TierGovernor.onFrameRendered`, budgets; **don’t double-pace** | `commonMain` + `desktopMain` |
| Thermal/LPM/refresh | app-layer / stubs | `GraphicsEnvironmentBridge`, `PlatformDisplayRefresh`, `onThermalStatusChanged`, `onLowPowerModeEnabled`, `onDisplayRefreshRateChanged`; iOS wired; Android/Desktop hooks | `commonMain` + actuals |
| Tier | none | `CapabilityProbe`, `ShaderCapability`, `RenderTier`, `ShaderTierLadder`, `GlassRenderStrategy`, `minTier`, `AcrylicScrimGlassEngine`, `LegacyRedirectGlassEngine` | `commonMain` + actuals |
| Telemetry | app | `GraphicsTelemetry`, `TierTransitionEvent`, `TelemetrySnapshot`, `onTierChanged`; **beta debug readout (tier + fallback count)** | `commonMain` |
| Windows render API | Skiko default | `SkikoDesktopBackendConfig.install()` at startup (`Main.kt`, pre-Compose/Koin); D3D11; **not live-toggleable** (restart/env only); respects `SKIKO_RENDER_API`/`skiko.renderApi`; no-op non-Windows | **`desktopMain`/`jvmMain` only** |

---

## 4. Wiring phases (no per-screen rewrites)

**0. Baseline & local prep.** Already on `integration/sovereign-graphics` (no merge).
Fix **duplicate ADR-010→ADR-012** locally; re-pin; `CHANGELOG`.
Screenshot/golden baseline flag off. No call-site changes.

**1. Flag + DI.** `SovereignGraphicsBetaController` (`DataStore` bool +
`MutableStateFlow`); `LocalSovereignGraphicsBeta`; `AppTheme`; read-only beta
diagnostics (`currentTier`, renderer description, `GraphicsTelemetry`
fallback/error counts) beside toggle. Keep `streamifyGraphicsModule` loaded
lazily (**no runtime Koin rebind**); gate UI/governor hooks via flag; reset
`SovereignGraphicsEngineLocator` on toggle and `onTierChanged`. Add **Vivo**.
Keep startup `SkikoDesktopBackendConfig.install()` (not live-toggleable). Off unchanged.

**2. Glass primitive.** In `commonMain` `Modifier.liquidGlass` (both overloads),
`drawInteractiveGlass`, `LiquidGlass`: `if (beta) ... else <existing>`. On →
`streamifyGlass` / `streamifyInteractiveGlass`. Build `beta`-gated `LayerBackdrop`
→ `GraphicsLayer` / `rememberGlassBackdrop` bridge (zero capture/readback when
off) with explicit source-to-target `LayoutCoordinates`/UV bounds; preserve
`blurScale`, `minScrim/maxScrim`, `pressedScale`, `Highlight`, `isDark`,
`luminance`, `scrimColor`; don’t double-backdrop. `GlassInteraction` shared.
Inherit all call sites.

**3. Effects.** Gate `Modifier.blur`, `PlatformBlur`, `drawBackdropCustomShape`,
`drawBackdrop`, `Modifier.shadow` (semantic match), `haze*` behind flag; map to
`GlassRenderRequest`/`PrimitiveTokens`; **not** `renderEffect` chaining; **fallback**.
Custom fragment → `GraphicsEffect` + `GraphicsEffectRegistry` + `streamifyEffect`
(+ `AgslDialect`, `@sksl-writer`, `@compose-graphics`, `@kmp-compose-visuals`);
non-fragment `Canvas` untouched. Remember caches.

**4. GPU data textures.** `FftDataTexture.update`, `VisualizerEffect`,
`streamifyEffect`, `DataTexture`, style/colors; **don’t** call `streamifyVisualizer`
a GPU lane; `rememberGlassBackdrop`, `rememberGlassLuminance` unchanged; **S08** CPU.

**5. Governor & hardening.** `onFrameRendered(ms)`, `onTierChanged`, `forRefreshRate`,
`fastFrameBudgetMs`/`p95FrameBudgetMs`, `currentTier`, `thermalStatus`, `GraphicsTelemetry`;
not in ViewModel. iOS `NSProcessInfo`/`UIScreen`; `AppleThermalStateMapping`;
Android API gating; Vivo; software-raster→Tier4; wasm conservative; `SkikoBitmapInterop`
null → fallback; `kotlin.concurrent.atomics`; `kotlin.concurrent.Volatile`;
keep `DesktopFrameGovernor`; **`core/` no.**

---

## 5. KMP source-set placement (`@kmp`)

| Content | Source set |
|---|---|
| flag, `SovereignGraphicsBetaController`, `LocalSovereignGraphicsBeta`, `Modifier` branch, `GlassRenderRequest`, `EffectRenderRequest`, `EffectUniformSlot`, `GlassInteraction`, `SovereignGraphicsEngine`, `streamify*`, `rememberGlassBackdrop`, `FftDataTexture`, `GpuDataTexture`, `TierGovernor`, `CapabilityProbe`, `GraphicsTelemetry`, `GraphicsEffect`, `GraphicsEffectRegistry`, `PrimitiveTokens`, `SemanticTokens`, `ComponentTokens`, canonical `.sksl`, embedded SkSL, `AgslDialect` | **`commonMain` pure** (`streamify-modules/streamify-graphics` + app `commonMain`) |
| `Skiko*`, `RendererDescription`, `SkikoBitmapInterop`, `SkikoDesktopBackendConfig`, `DesktopFrameGovernor`, `java.awt`, `System` | `desktopMain` / `jvmMain`; **not common** |
| `RenderEffect`, AGSL **31/33**, `RuntimeShader`, `android.graphics`, `Build`, `PowerManager`, `Display` | `androidMain` `@RequiresApi`, minSdk26; **`@kmp-compose-visuals` fallback** |
| `platform.*`, `NSProcessInfo`, `NSNotificationCenter`, `UIScreen`, `AppleThermalStateMapping`, `AppleSkikoSignals`, `kotlin.concurrent.atomics` | `iosMain`; not `@Synchronized` |
| conservative stubs | `wasmJsMain` |
| shared Skia `RuntimeEffect`/`RuntimeShaderBuilder`/`Shader` | `skikoCommonMain` (desktop+wasm+iOS; **not android**) |
| expect/actual | `ShaderProvider`, `GraphicsEnvironmentBridge`, `PlatformDisplayRefresh`, `liveRendererDescription`, `toSkiaBitmapOrNull`, `skikoRendererDescription`, `SkikoPlatformSignals`, `SkikoBitmapInterop`; **no new unless needed** |
| tests | `commonTest` + `desktopTest` + `iosTest` + app screenshot; **no new dep** |
| **`core/`** | **untouched**; `native/rust/server/supabase` untouched |

---

## 6. Compose (`@jetpack-compose` + `@kmp-compose-visuals` + `@compose-graphics`)

- `Modifier` first; `remember`; `rememberCoroutineScope`; `rememberGraphicsLayer`;
  `collectAsStateWithLifecycle`; `StateFlow`; `derivedStateOf`; `key`; `@Stable`.
- Flag = composition-time only; **`LocalSovereignGraphicsBeta` + `LocalLiquidGlassEnabled`.**
- **Draw-phase only:** `drawBehind`, `drawWithContent`, `drawWithCache`,
  `graphicsLayer`, `drawIntoCanvas`; `Modifier.streamify*` zero-recomposition;
  **no** `Modifier.blur`/shader reading state in composition; **no** per-frame
  `Path`/`Paint`/`Brush`/`RuntimeShader`/`RuntimeEffect`; `rewind`; no effects in
  `@Composable` body without memo; **no render-feedback loop** (glass sibling of backdrop).
- `GlassInteraction` observe-only; doesn’t consume clicks; `pressedScale`.
- **Project rules win** over `@compose-graphics` Android-only recipes, `@kmp-compose-visuals`
  CMP versions, `@sksl-writer` Skia-Labs signature, `@kmp` Amethyst `commons`/`jvmAndroid`/Hilt.

---

## 7. Testing (project rules; not run)

- **Off=unchanged:** screenshot/golden flag off == baseline; **zero backdrop
  capture/readback and zero `TierGovernor` frame hooks when off.** **On:** golden
  for `LiquidGlassCore`, `VisualizerEffect`, `vibrancy`, `darkenAmount`,
  `specularIntensity`, `GlassInteraction`, `pressedScale`, `DRS`, `scrim`, `rim`,
  **sub-region UV alignment** on small `LiquidGlassIconButton` pills;
  **fallback** golden; shader-failure; `minTier`; Koin missing; **diagnostics
  readout distinguishes real Tier 1/2 SkSL from silent fallback.** **Kyant parity.**
- Unit `commonTest`/`desktopTest`/`iosTest`: flag routing; **no toggle break**;
  `SovereignGraphicsEngineLocator`; `reset`; request mapping; `EffectUniformSlot`;
  `AgslDialect`; **`validateAgslCompatible`**; `FftDataTexture`; `TierGovernor`;
  `AppleThermalStateMapping`; `GlassInteraction` parity; **no per-frame recomposition**.
- App screenshot on Android/API27, **Vivo**, iOS, wasm, desktop, **off & on**;
  existing UI unchanged off. `_ci-graphics`. **No Gradle.**

---

## 8. Skia/Skiko/AGSL details (apply, project rules win)

- **`@kmp-compose-visuals`:** one source string; AGSL/SkSL share `uniform shader`,
  `half4 main(float2)`, `eval`, common math; Android API33 + `@RequiresApi` +
  still-image fallback; `RuntimeShader` updates uniforms in place; Skiko
  `RuntimeShaderBuilder.makeShader()` bakes uniforms → rebuild; `asComposeShader`;
  `RuntimeEffect.makeForShader` throws → wrap. **Use `Modifier.streamify*`.**
- **`@compose-graphics`:** `Modifier.graphicsLayer { renderEffect = ... }`;
  `RenderEffect.createRuntimeShaderEffect`; `Modifier.blur`; `Canvas`/`DrawScope`;
  API33 gate; pre-13 fallback; remembered `Path`; no chaining; no per-frame alloc;
  `derivedStateOf`. **Sovereign `Modifier.streamifyEffect` preferred under flag.**
- **`@sksl-writer`:** strict `floatN`, `half4`, `half4 main(float2)`, `uniform`,
  `const`, **no `#define`**, no implicit int/float; Skia Y-down; `eval`; useful
  builtins. **Not** Skia Labs `// kind=shader` + `iTime/iResolution`;
  **`streamify-graphics` canonical SkSL + `AgslDialect` + `RuntimeEffect` win.**
- **`@kmp`:** commonMain pure; expect/actual; no platform in common; no `jvmAndroid`;
  no over-abstraction; `streamify-modules`; no new module/dep.

---

## 9. Docs / contract

`docs/nano` plan only. Same PRs: `CHANGELOG`; `docs/systems/S24-sovereign-graphics.md`
+ pin; `docs/gpu/*`; **ADR-012 renumber + new beta-toggle ADR**; `docs/adr/README`;
`docs/SYSTEMS`; `S01` etc. if touched; fix `PHASED_PLAN` refs; re-pin;
`python3 scripts/check_agent_skills.py`; `scripts/verify_docs.py`;
`scripts/docs_ledger_check.py`. **Not run.**

---

## 10. Non-goals / honest limits

Not literal “every `Modifier`/`Canvas`/`drawRect`→SkSL.” Not offloading **DSP/
network/DB/Room/sync/VM/navigation.** Not removing Kyant/Haze off. Not claiming
`Modifier.streamifyVisualizer`==GPU today. Not claiming Android real cadence/
thermal or full iOS DRS parity. Not `core/`. Not new skills. **No timings.**
<!-- ci-status-refresh -->
