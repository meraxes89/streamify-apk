# SDUI Engineer Instructions (`feat/sdui-foundation`)

Read **`docs/nano/reply10.md`** and **`docs/nano/reply10.1.md`** in full before writing code. They are the
authoritative architecture spec (upstream docs, not yet committed on this branch — until they land,
the per-module `README.md` files carry the distilled authoritative contract).

## 1. Strict Ownership Boundary

You own **only** these four isolated directories:
- [`streamify-modules/sdui-contract/`](./sdui-contract/README.md) (`com.streamify.sdui.contract`)
- [`streamify-modules/sdui-core/`](./sdui-core/README.md) (`com.streamify.sdui.core`)
- [`streamify-modules/sdui-compose/`](./sdui-compose/README.md) (`com.streamify.sdui.compose`)
- [`tools/sdui-studio/`](../tools/sdui-studio/README.md) (`com.streamify.sdui.studio`)

**DO NOT EDIT:**
- `core/` (upstream submodule — never touch)
- `composeApp/`, `androidApp/`, `vivoAndroidApp/`, `desktopApp/`, `iosApp/`
- `settings.gradle.kts`, `build.gradle.kts`, `gradle/libs.versions.toml`
- `.github/workflows/`

All app wiring (Gradle includes, Koin DI, `HomeBrain` / Room `LocalSlot` adapters, `StreamifyNavigator` / `NavigationSeedStore` action dispatch, `SovereignGraphics` / `ArtworkPaletteCache` bridges, `SduiPreloader` startup hooks, and CI/Cloudflare deployment) will be handled separately after each module passes its unit tests.

## 2. KMP & Code Rules

- **Pure KMP (`commonMain`)** for all `sdui-*` modules (must compile for Android, JVM Desktop, iOS, and WasmJS):
  - **No** `java.io.File`, `java.nio.*`, `android.*`, or reflection (`::class.members`, `Class.forName`).
  - **No** JVM-only `synchronized(...)` — use `kotlinx.coroutines.sync.Mutex` or `kotlinx.atomicfu` / `expect` locks (see `RateLimitedSduiTelemetry` in `reply10.1.md`).
- **Port/Adapter pattern:** Whenever `:streamify-sdui-core` or `:streamify-sdui-compose` needs crypto, disk I/O, network, string resources, clock, telemetry, or native domain widgets, define a clean Kotlin `interface` (`*Port`) in the module and test against in-memory fakes in `commonTest`.
- **Tests are mandatory:** Every validator rule, expression operator, pagination race guard, circuit breaker, bucketer, and DSL compiler rule must have unit tests in `commonTest` (or `src/test/kotlin` for `tools/sdui-studio`).

## 3. Recommended Build Order

1. **Phase 1A — `:streamify-sdui-contract`:** Models, sealed hierarchies, token enums, `SignedEnvelope`, `SduiText`, `SduiA11ySpec`, `SduiPaginationSpec`, and JSON round-trip + golden fixture tests.
2. **Phase 1B — `:streamify-sdui-core`:** Ports + `SduiValidator`, `SduiExprEvaluator`, `SduiTextResolver`, `SduiPatchEngine`, `SectionPaginationState` machine, `SduiExperimentBucketer`, `SduiTriggerEngine`, `SduiBundleStore`, `SduiPreloader`, and `RateLimitedSduiTelemetry`.
3. **Phase 1C — `tools/sdui-studio/`:** Type-safe Kotlin DSL (`sduiScreen { ... }`), canonical JSON emitter, validator runner, and `schemaVersion - 1` backwards-compatibility diff check.
4. **Phase 1D — `:streamify-sdui-compose`:** `SduiInteractiveWrapper`, layout primitives (`VStack`, `HStack`, `Carousel`, `Grid`), `SduiSectionRenderer`, and native `SduiDiagnosticsCard` against `SduiComposePorts`.
