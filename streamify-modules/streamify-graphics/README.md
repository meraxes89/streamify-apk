# :streamify-modules:streamify-graphics — Sovereign GPU Engine

Multiplatform shader, liquid-glass, custom fragment effect, GPU data-texture visualizer, and capability/thermal governor module for Streamify (**S24**).

- **Architecture & system contract:** [S24-sovereign-graphics.md](../../docs/systems/S24-sovereign-graphics.md) · [docs/gpu/ARCHITECTURE.md](../../docs/gpu/ARCHITECTURE.md) · [docs/gpu/README.md](../../docs/gpu/README.md)
- **Decisions & rollout plan:** [ADR-012](../../docs/adr/ADR-012-sovereign-gpu-engine.md) (engine architecture) · [ADR-013](../../docs/adr/ADR-013-sovereign-gpu-beta-toggle.md) (opt-in beta toggle) · [sovereign-gpu-beta-toggle.md](../../docs/nano/sovereign-gpu-beta-toggle.md)
- **Module suite conventions:** [streamify-modules/README.md](../README.md)

---

## Core Toggle Model (`sovereignGraphicsBeta`)

All app integrations in `composeApp` are gated behind **`LocalSovereignGraphicsBeta`** (default **on**; a persisted opt-out in `DataStore` or the remote kill-switch turns it off) driven by `SovereignGraphicsBetaController` and `DataStore`:

- **When `sovereignGraphicsBeta == false`:**
  - App UI stays on the shipped Kyant `drawBackdrop` / Haze / Compose / CPU path (byte-identical visuals).
  - `SovereignBackdropRegistry` stays empty (**zero** extra backdrop capture or GPU→CPU readback).
  - `SovereignGraphicsFrameMonitor`, `Modifier.sovereignFrameTiming`, and Android/Desktop environment listeners attach **nothing**.
  - `streamifyGraphicsModule` remains lazily bound in Koin (zero runtime Koin rebind/unload) so toggling on/off is instant.
- **When `sovereignGraphicsBeta == true` (and `isLiquidGlassEnabled` where applicable):**
  - Surfaces route into `:streamify-modules:streamify-graphics` draw-phase modifiers (`Modifier.streamifyGlass`, `Modifier.streamifyInteractiveGlass`, `Modifier.streamifyEffect`, `Modifier.streamifyGpuVisualizer`).
  - `TierGovernor` + `GraphicsTelemetry` adapt live quality across `Tier1_Ultra` → `Tier4_Safe` based on capability probe, frame budgets, display cadence, Low Power Mode, and thermal state.
  - A remote kill-switch (`RemoteGreetingManager.sovereign_graphics_beta_killed`) overrides user opt-in immediately and drops the engine cache via `SovereignGraphicsRuntime.resetEngineCache()`.

---

## Module Package Map

| Package / Path | Purpose |
|---|---|
| `api/` | Frozen public facades & runtime bridge: `Modifier.streamifyGlass`, `Modifier.streamifyInteractiveGlass`, `Modifier.streamifyEffect`, `Modifier.streamifyGpuVisualizer`, `Modifier.streamifyVisualizer` (CPU), `GlassInteraction`, `GlassRenderRequest`, `EffectRenderRequest`, `EffectUniformSlot`, `SovereignGraphicsRuntime`, `SovereignGraphicsDiagnostics` |
| `effect/` | Pluggable shader effects: `GraphicsEffect`, `GraphicsEffectRegistry`, `VisualizerEffect`, `AmbientGlowEffect` (`AmbientGlowSource.kt`) |
| `visualizer/` | Zero-alloc FFT staging: `FftDataTexture` (`1024×1` `RGBA_8888`, resamples shorter arrays), `GpuDataTexture`, `VisualizerSource` |
| `governor/` | `CapabilityProbe`, `RenderTier` (`Tier1_Ultra`..`Tier4_Safe`), `ThermalStatus`, `TierGovernor`, `BackdropResolutionPolicy`, `PlatformDisplayRefresh` |
| `engine/` | Platform adapters (`ShaderProvider.android.kt`, `ShaderProvider.skiko.kt` — Skiko primary lane is the layer-effect `ImageFilter.makeRuntimeShader` path, snapshot offscreen pass retained as fallback), `SkikoOffscreenGlassPass`, `SkikoDesktopBackendConfig`, `AcrylicScrimGlassEngine`, `LegacyRedirectGlassEngine`, `ShaderTierLadder`, `AgslDialect` |
| `telemetry/` | `GraphicsTelemetry`, `TelemetrySnapshot` (P50 / P90 / P99, bounded `TierTransitionEvent` ring) |
| `tokens/` | Frozen 3-layer design tokens: `PrimitiveTokens`, `SemanticTokens`, `ComponentTokens` |
| `di/` | `streamifyGraphicsModule` (Koin) and `GraphicsEnvironmentBridge` (`iosMain` native thermal/LPM/refresh attachment) |
| `src/commonMain/resources/shaders/` | Canonical `.sksl` sources: `LiquidGlassCore.sksl`, `VisualizerShader.sksl`, `AmbientGlow.sksl` |

---

## What IS Wired with Sovereign GPU Beta

### 1. Flag, Persistence, Kill-Switch & Settings Diagnostics
- **`SovereignGraphicsBetaController`** (`composeApp/src/commonMain/.../ui/theme/SovereignGraphicsBetaController.kt`)
  - Persists `"sovereign_graphics_beta"` via `DataStoreManager.getString` / `putString` (default on; only a persisted `false` opts out).
  - Enforces remote kill-switch `"sovereign_graphics_beta_killed"` from `RemoteGreetingManager`.
  - Calls `SovereignGraphicsRuntime.resetEngineCache()` whenever effective beta state changes.
- **`AppTheme` & Root Composition** (`composeApp/src/commonMain/.../ui/theme/Theme.kt`, `App.kt`)
  - Provides `LocalSovereignGraphicsBeta` across Android, Vivo (`vivoAndroidApp`), Desktop, iOS, and Web/Wasm.
- **Settings UI** (`composeApp/src/commonMain/.../ui/screen/home/SettingScreen.kt`)
  - Exposes the **Sovereign GPU Beta** switch and live diagnostics subtitle (`SovereignGraphicsBetaController.formatDiagnosticsSubtitle`) reading `SovereignGraphicsRuntime.diagnostics()`: active `RenderTier`, hardware ceiling, shader vs. fallback lane, renderer string, `thermal=<status>`, transition count, and `p99` frame time.
- **DI Wiring**
  - `streamifyGraphicsModule` binds `CapabilityProbe`, `GraphicsTelemetry`, `TierGovernor`, and `SovereignGraphicsEngine`.

### 2. Liquid Glass Primitives & Backdrop Capture
- **`Modifier.liquidGlass` (both overloads) & `Modifier.drawInteractiveGlass`** (`composeApp/src/commonMain/.../ui/component/LiquidGlassContainer.kt`)
  - Off: runs shipped Kyant `drawBackdrop` unchanged.
  - On: routes via `Modifier.streamifyGlass(request, interaction)` / `Modifier.streamifyInteractiveGlass`, preserving `minScrim`, `maxScrim`, `blurScale`, `pressedScale`, `isDark`, `luminance`, `scrimColor`, and shared `GlassInteraction` (`0.5` damping, `300` stiffness, `1.12×` press swell, pointer glow).
- **`rememberBackdrop` & `Modifier.layerBackdrop`** (`composeApp/src/commonMain/.../expect/ui/LiquidGlass.kt`)
  - Attaches beta-only `SovereignBackdropRegistry` mappings from Kyant `LayerBackdrop` to either direct `GraphicsLayer` (`androidMain`, avoiding CPU readback) or `rememberGlassBackdrop` (`skikoCommonMain`).
  - Records source/target `LayoutCoordinates` into `GlassRenderRequest.sourceOffset` for accurate sub-region UV/offset cropping in `SkikoOffscreenGlassPass` and Android/legacy passes.
- **Custom-Shape & Tab-Bar Surfaces**
  - `Modifier.drawBackdropCustomShape` (`composeApp/src/commonMain/.../expect/ui/LiquidGlass.kt`): gated for custom non-rounded backdrop shapes when beta is enabled.
  - `LiquidGlassTabBar.android.kt` (`sovereignBlobModifier`): beta-gates the frosted selection blob inside the Android tab bar.

### 3. Shader Effects, Tier-Governed Blur & Shadows
- **`AmbientGlowEffect`** (`streamify-graphics/.../effect/AmbientGlowEffect.kt`, `AmbientGlow.sksl`)
  - Registered in `GraphicsEffectRegistry`.
  - Wired into `NowPlayingContentAppleMusic.kt` via `Modifier.streamifyEffect(effectId = AmbientGlowEffect.ID, fallbackColor = ...)` behind `LocalSovereignGraphicsBeta`.
- **Blur & Shadow Gating Choke Points** (`composeApp/src/commonMain/.../expect/ui/PlatformBlur.kt`)
  - `isSovereignBlurAllowed()`, `Modifier.sovereignBlur(...)`, and `Modifier.sovereignShadow(...)` backed by `SovereignGraphicsRuntime.allowsBlurEffects()` / `isTier4Safe()`.
  - When `LocalSovereignGraphicsBeta` is `false`: 100% byte-identical `Modifier.blur` / `Modifier.shadow` / `BlurEffect`.
  - When `LocalSovereignGraphicsBeta` is `true`: full parity on `Tier1_Ultra` / `Tier2_Balanced`; skips GPU blur on `Tier3_Legacy` / `Tier4_Safe` (API 26–30, thermal demotion, compile probe failure, software rasterizer) and skips `shadow(...)` blur while preserving `clip(shape)` on `Tier4_Safe`.
  - Wired across:
    - **Lyrics & Now Playing:** `AppleMusicLyricsLines.kt`, `AppleMusicLyricsView.kt`, `FullscreenLyricsContent.kt`, `LyricsView.kt`, `NowPlayingContentAppleMusic.kt`, `NowPlayingContentSoundCloud.kt` (both `LOWER_BLUR` and paused card `BlurEffect`).
    - **Chrome & Navigation Shadows:** `AppBottomNavigationBar.kt`, `MiniPlayer.kt`.
    - **Haze Top/Side Bars (`sovereignBarBlurStyle` & `ultraThinBarStyle` in `UIExt.kt`):** `DesktopSidebar.kt`, `NotificationScreen.kt`, `SettingScreen.kt`, `LibraryDynamicPlaylistScreen.kt`, `LibraryScreen.kt`, `LocalPlaylistScreen.kt`, `MixForYouScreen.kt`, `LogInScreen.kt`, `SpotifyLoginScreen.kt`, `AlbumScreen.kt`, `ArtistScreen.kt`, `BrowseScreen.kt`, `CreditScreen.kt`, `MoreAlbumsScreen.kt`, `PlaylistScreen.kt`, `SearchScreen.kt` (preserves Haze blur on Tier 1/2; switches to opaque tint fallback on Tier 3/4).

### 4. Audio Visualizer GPU Data-Texture Lane
- **`Modifier.streamifyGpuVisualizer(...)`** (`streamify-graphics/.../api/Modifier.streamifyGpuVisualizer.kt`)
  - Stages FFT floats inside draw phase into `FftDataTexture` (`1024×1` `RGBA_8888`, zero-alloc resampling for shorter arrays) and evaluates `VisualizerEffect` (`VisualizerShader.sksl`) via `EffectUniformSlot.DataTexture` + `Modifier.streamifyEffect`.
  - Supports `VisualizerStyle.WAVEFORM`, `VisualizerStyle.SPECTRUM_BARS`, and `VisualizerStyle.AURA`.
- **`Modifier.sovereignAudioVisualizer(...)`** (`composeApp/src/commonMain/.../ui/component/SovereignGpuVisualizer.kt`)
  - Uses GPU `streamifyGpuVisualizer` when `LocalSovereignGraphicsBeta.current && SovereignGraphicsRuntime.allowsBlurEffects()`; delegates to CPU `Modifier.streamifyVisualizer` otherwise.
- **`SireenBrandingBadge.kt`**
  - Outer pill uses `Modifier.liquidGlass(...)`; its 3-bar translucent micro-spectrum acoustic beacon intentionally stays on the transparent `Canvas` path (`VisualizerShader.sksl` renders 64 bars over an opaque `alpha = 1.0` background).

### 5. Runtime Governor, Separated Frame-Pacing & CPU Draw Probes, and Environment Signals
- **Zero-Idle CPU Draw-Traversal Probe (`SovereignGraphicsFrameMonitor.kt`, `App.kt`)**
  - `Modifier.sovereignFrameTiming(isSovereignGraphicsBeta)` uses `Modifier.drawWithContent` + `TimeSource.Monotonic` on the root `Box` in `App.kt` to measure synchronous **CPU-side Compose draw traversal** (`> 0 ms` to `150 ms` accepted; pause/resume gaps ignored; zero background wakeups) and feeds `SovereignGraphicsRuntime.recordCpuDrawDuration(...)`.
  - CPU draw duration is tracked separately from actual presentation pacing (`cpuDrawP99Ms`); `TierGovernor` never uses CPU draw duration to promote to `Tier1_Ultra`, holding `TimingFallbackMode.CONSERVATIVE_HOLD` on targets without frame-pacing instrumentation.
  - On Skiko targets, `rememberGlassBackdrop(..., captureOnDemand = true)` uses `withInfiniteAnimationFrameNanos` (respecting `DesktopFrameGovernor`) and snapshots only when `Modifier.layerBackdrop` re-records or background color changes.
- **Platform Environment & Frame-Pacing Observers (`BindSovereignGraphicsEnvironment` in `composeApp/.../expect/ui/SovereignEnvironmentMonitor.*`)**
  - **Android:** `Android24FrameMetricsBridge` (`@RequiresApi(24)` `Window.OnFrameMetricsAvailableListener` + `@RequiresApi(31)` `FrameMetrics.GPU_DURATION`) reports `FrameTimingSource.PLATFORM_FRAME_METRICS` into `SovereignGraphicsRuntime.recordFramePacing(...)`, distinguishing `CPU_BOUND` vs. `GPU_OR_PRESENTATION_BOUND` workloads. `ACTION_POWER_SAVE_MODE_CHANGED` (`ContextCompat.RECEIVER_NOT_EXPORTED`), `DisplayManager.DisplayListener` (`Display.DEFAULT_DISPLAY`), and `@RequiresApi(29)` `Android29ThermalBridge` (`PowerManager.OnThermalStatusChangedListener`) forward into `SovereignGraphicsRuntime.reportLowPowerMode` / `reportDisplayRefreshRate` / `reportThermalStatus`. Kept in `composeApp/src/androidMain` so `streamify-graphics` keeps **zero** `android.os.PowerManager` or `FrameMetrics` references (Job 2 API-27 invariant).
  - **Desktop (`jvmMain`):** syncs monitor cadence via `SkikoDesktopBackendConfig.currentDisplayRefreshRateHz()` when beta attaches; runs in explicit `TimingFallbackMode.CONSERVATIVE_HOLD` (CPU draw probe only, no swap-time presentation hook).
  - **iOS (`iosMain`):** thermal + Low Power Mode + `UIScreen` cadence handled in `GraphicsEnvironmentBridge.ios.kt`; runs in explicit `TimingFallbackMode.CONSERVATIVE_HOLD` until a Metal / `CADisplayLink` presentation hook supplies `recordFramePacing`.
  - **Web/Wasm (`wasmJsMain`):** safe no-op monitor; runs in explicit `TimingFallbackMode.CONSERVATIVE_HOLD`.

---

## What is NOT Wired (Deliberately Kept Legacy / CPU / Unchanged)

Future contributors should **not** expect the items below to route through `:streamify-modules:streamify-graphics` unless explicitly designed and approved via an RFC/ADR:

1. **Everything when `sovereignGraphicsBeta == false`**: All Kyant `drawBackdrop`, Haze, `Modifier.blur`, `Modifier.shadow`, `rememberBackdrop`, and `SireenBrandingBadge` execution uses the untouched pre-beta render paths.
2. **`LiquidGlassTabBar.android.kt` Main Container & `LiquidGlassAppBottomNavigationBar.android.kt`**: While `sovereignBlobModifier` gates the active pill blob inside `LiquidGlassTabBar.android.kt`, the outer tab-bar container blur and `LiquidGlassAppBottomNavigationBar.android.kt` still use Kyant `drawBackdrop` directly.
3. **`rememberGlassLuminance` (`GlassLuminance.kt`)**: Still performs its existing 5×5 backdrop luminance sampling in `MiniPlayer.kt` and `LiquidGlassAppBottomNavigationBar.android.kt`; Sovereign glass surfaces read `GlassRenderRequest.luminance` inside draw phase instead.
4. **`Modifier.streamifyVisualizer` (`streamify-graphics/.../api/Modifier.streamifyVisualizer.kt`)**: Explicitly preserved as the **CPU** `drawSpectrum` lane (`drawBehind` + bar geometry). Only `Modifier.streamifyGpuVisualizer` / `VisualizerEffect` uses the `.sksl` shader + `FftDataTexture`.
5. **Other Visualizers & Interactive Waveforms (`SoundCloudWaveform.kt`, Seekbars, Charts)**: Interactive scrubber waveforms (`SoundCloudWaveform.kt`), playback timelines, and general vector/path graphics remain plain Compose `Canvas` draws (not ported to SkSL).
6. **Non-Fragment Compose UI & M3 Expressive Surfaces**: Standard Material components, `NowPlayingContentM3Expressive`, `NowPlayingExpressiveCards`, `NowPlayingContentSpotify`, icons, shapes, and gradients are already Skia-accelerated by Compose and are intentionally left untouched.
7. **Blanket Haze Shader Replacement**: Haze (`hazeSource` / `hazeBlur`) is **not** replaced by `Modifier.streamifyGlass`; only `sovereignBarBlurStyle` and `ultraThinBarStyle` consult `isSovereignBlurAllowed()` so demoted Tier 3/4 devices fall back to opaque tints cleanly.
8. **`DesktopFrameGovernor.kt` Pacing Policy**: Desktop window-focus/minimize animation throttling stays owned exclusively by `DesktopFrameGovernor.kt`. `Modifier.sovereignFrameTiming` only observes draw-pass latency and never injects a competing frame clock or `withInfiniteAnimationFrameNanos` loop.
9. **Windows Skiko Render Backend (`SkikoDesktopBackendConfig.install()`)**: Called once pre-Compose/pre-Koin in `desktopApp/.../Main.kt` (pinning D3D11 on Windows unless `SKIKO_RENDER_API` / `skiko.renderApi` overrides it). **Not** live-toggleable from `sovereignGraphicsBeta` (requires process restart).
10. **Non-Render Domains**:
    - **S08 Audio DSP / FFT generation**, **S11 SQLite ↔ Supabase Sync**, **Networking**, **Room**, **ViewModels**, and **Navigation**: all stay on CPU/coroutine lanes. ViewModels must never hold or inject `TierGovernor` or `GraphicsTelemetry`.
    - **`core/` submodule**: upstream C++/Rust/Kotlin submodule is strictly untouched.

---

## Guardrails for Future Contributors

- **Zero change when off:** Gate new hooks with `LocalSovereignGraphicsBeta.current`; return `this` or the existing modifier verbatim when `false`.
- **Draw-phase confinement:** Read dynamic values (`luminance`, `fftSource`, `timeSeconds`, animated floats) via `() ->` lambdas *inside* `drawBehind` / `drawWithContent`, never during composition.
- **Always provide fallbacks:** Every `streamifyEffect` needs a `fallbackColor` (for `Tier4_Safe`, compile failure, missing registry entry, or unloaded Koin), and every SkSL shader must declare `uniform shader ...` + pass `AgslDialect.transpile` & `validateAgslCompatible`.
- **Respect KMP & API boundaries:** Keep `commonMain` free of `android.*` / `java.*` / `platform.*` / `@Synchronized`; keep `PowerManager` references out of `:streamify-modules:streamify-graphics`'s `androidMain` (place API-29+ listeners behind `@RequiresApi(29)` in `composeApp/src/androidMain`).
- **Keep docs & tests paired:** Add unit/golden tests in the same PR and update [S24-sovereign-graphics.md](../../docs/systems/S24-sovereign-graphics.md) (plus pin) and `CHANGELOG.md`; remember repo rule **not** to run Gradle builds locally unless explicitly requested.
