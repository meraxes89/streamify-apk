# ADR-013: Sovereign GPU Engine opt-in beta toggle and runtime diagnostics

* Status: Accepted
* Date: 2026-11-29
* Verified against: 6b4da10e3bfb431074881ae9cc02beaae8134856 (see the staleness protocol in [README.md](README.md))

## Context

The Sovereign GPU Engine (`:streamify-modules:streamify-graphics`, [ADR-012](ADR-012-sovereign-gpu-engine.md)) ships KMP adapters across Android, Vivo, Desktop, iOS, and Web/Wasm, while the existing app UI renders through Kyant `backdrop`, Haze, and standard Compose drawing primitives. Shipping a big-bang replacement of app-wide rendering carries regression risk across OEM GPUs (such as Vivo 1712 / API 27) and desktop drivers.

Constraints:
* `core/` is an external/upstream submodule and must remain untouched (`DataStoreManager` already exposes generic `getString` / `putString` persistence).
* Turning the beta off must guarantee byte-identical existing UI with zero extra backdrop readback, shader probes, or governor frame hooks.
* `SkikoDesktopBackendConfig.install()` runs at JVM startup before Koin, Compose, or `DataStore` exist, so Windows D3D11 backend pinning cannot be live-toggled at runtime.
* Silent fallback (`LegacyRedirectGlassEngine`, `AcrylicScrimGlassEngine`, `Tier4_Safe`) prevents crashes in production but hides fallback bugs during beta testing unless surfaced.

## Decision

Gate Sovereign GPU app-shell integration behind a default-off `sovereignGraphicsBeta` opt-in toggle and an immutable diagnostics surface:

1. **Persistence without touching `core/`:** `SovereignGraphicsBetaController` (`composeApp/src/commonMain/.../ui/theme/SovereignGraphicsBetaController.kt`) persists `sovereign_graphics_beta` via `DataStoreManager.getString` / `putString`, exposes a `StateFlow<Boolean>` defaulting to `false`, and honors a synchronous `remoteKilled` kill-switch fed by `RemoteGreetingManager` (`sovereign_graphics_beta_killed`).
2. **CompositionLocal boundary:** `App.kt` collects `SovereignGraphicsBetaController.sovereignGraphicsBeta` and feeds `LocalSovereignGraphicsBeta` (`staticCompositionLocalOf { false }`) in `AppTheme`. ViewModels stay free of GPU/tier wiring.
3. **Lazy DI without runtime Koin rebinding:** `streamifyGraphicsModule` remains bound lazily at startup across Android, Vivo (`vivoAndroidApp` shares `SimpMusicApplication` + `composeApp`), Desktop, iOS, and Web. Toggling `sovereignGraphicsBeta` calls `SovereignGraphicsRuntime.resetEngineCache()` (`SovereignGraphicsEngineLocator.reset()`) instead of unloading/reloading Koin modules at runtime. Windows `SkikoDesktopBackendConfig.install()` remains startup-only in `desktopApp/.../Main.kt`.
4. **Visible beta diagnostics:** `streamifyGraphicsModule` binds `GraphicsTelemetry` and forwards `TierGovernor.onTierChanged` transitions to both `GraphicsTelemetry` and `SovereignGraphicsEngineLocator.reset()`. `SovereignGraphicsRuntime.diagnostics()` exposes `RenderTier`, `hardwareCeiling`, `ShaderCapability`, `rendererDescription`, fallback status, and transition counts to the Settings toggle subtitle (queried only when beta is enabled).

## Consequences

* Positive: Zero UI or runtime overhead when `sovereignGraphicsBeta` is off; clean 3-state test matrix (`LocalLiquidGlassEnabled` × `LocalSovereignGraphicsBeta`); remote kill-switch can disable the beta without an app release; beta testers see immediately whether Tier 1/2 GPU shaders or a fallback lane is active.
* Negative: Windows `skiko.renderApi` selection remains startup-time (not live-toggleable from Settings).
* Follow-up: Phases 2–5 wire `LocalSovereignGraphicsBeta` into the glass primitives (`Modifier.liquidGlass`, `drawInteractiveGlass`), gated backdrop/effect adapters, GPU FFT data textures, and frame/environment governor hooks.

## Compliance

* Contract documented in [docs/systems/S24-sovereign-graphics.md](../systems/S24-sovereign-graphics.md) and indexed in [docs/SYSTEMS.md](../SYSTEMS.md).
* Unit coverage: `SovereignGraphicsBetaControllerTest` (`composeApp/src/commonTest`) and `SovereignGraphicsRuntimeTest` (`streamify-modules/streamify-graphics/src/desktopTest`).
* Verified locally by `scripts/verify_docs.py` and `scripts/docs_ledger_check.py`.
