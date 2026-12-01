---
id: S24
title: Navigation module
tier: client
status: active
owner: core-engineering
sources: [streamify-modules/navigation/]
tests: [streamify-modules/navigation/src/commonTest/kotlin/com/streamify/navigation/, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/ui/navigation/AppScreenPoliciesTest.kt, composeApp/src/jvmTest/kotlin/com/maxrave/simpmusic/ui/navigation/NavigationRegressionTest.kt]
---

# S24 — Navigation module

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Pure KMP navigation mechanism (`:streamify-navigation`, package `com.streamify.navigation`):
  - `MotionKind`, `ChromePolicy`, `ScreenPolicy`, `PolicyResolver`, `policyResolverOf`
  - `MotionSpec` and pair-based `MotionResolver.resolve(initial, target, pop)`
  - `NavigationCapability.heroesAllowed(reduceMotion, tier4SoftwareRasterizer)`
  - `StreamifyNavHost`, `rememberChromePolicy`, `streamifyComposable`, `NavEntranceInfo`, `LocalNavEntranceInfo`
  - `StreamifySharedTransitionLayout`, `HeroKey` (with explicit `mount` discriminator), `Modifier.sharedHero`
  - `PlatformPredictiveBackHandler` (`expect`/`actual` for Android, JVM, iOS, WasmJS) and `settlePredictiveRelease`

## Does not own

- App `@Serializable` route destinations, navigation graphs, route → `ScreenPolicy` mappings, `ForceDarkContent` theme wrapping, or shell chrome layout (owned by `composeApp` / S01–S05).

## Current truth

- Scaffolded as a standalone KMP library (`android`, `jvm`, `wasmJs`, `iosArm64`, `iosSimulatorArm64`) with `compose.compiler` and `navigation-compose 2.9.2`.
- `StreamifyNavHost` keeps `NavGraphBuilder` identity stable across policy/config updates: `policies` is evaluated inside NavHost-level transition lambdas and `rememberChromePolicy`, never captured in `builder`.
- `composeApp` adopts `:streamify-navigation` across `App.kt`, all 5 navigation graphs (`StreamifyNavHost`, `streamifyComposable`, `StreamifySharedTransitionLayout(enabled = !reduceMotion)` with `reduceMotion = LocalReduceMotion.current`), `AppScreenPolicies` (29 destinations, `topLevelTab` using `MotionKind.SharedAxisX`), symmetric `NavController.navigateTopLevelTab` across `App.kt`/`AppBottomNavigationBar`/`LiquidGlassAppBottomNavigationBar`/`DesktopSidebar`, `LocalNavEntranceInfo`-keyed `StaggeredEntranceHost` across `HomeScreen`/`SearchScreen`/`SettingScreen`/`LibraryScreen`/`AlbumScreen`/`PlaylistScreen`, `NowPlayingScreen`, `NowPlayingContentSoundCloud`, and `SearchScreen` (`PlatformPredictiveBackHandler`).

## Interfaces

- `composeApp` → `:streamify-navigation` (`PolicyResolver`, `StreamifyNavHost`, `rememberChromePolicy`, `StreamifySharedTransitionLayout`, `streamifyComposable`, `Modifier.sharedHero`, `PlatformPredictiveBackHandler`, `LocalFallbackBackHandler`).

## Decisions and specs

- Idea log: [I-002](../IDEA_LOG.md) (#355)
- Spec: [RFC-006](../rfc/RFC-006-kmp-navigation-module.md)
- Decision: [ADR-012](../adr/ADR-012-streamify-navigation-module.md)

## Known limits / debt

- `MiniPlayer` ↔ `NowPlayingScreen` hero morphing awaits moving shell overlays into a shared `AnimatedVisibilityScope`; `sharedHero` is not attached to non-scoped overlays.

## Refinement backlog

- Evaluate Felicity-style item-level spring overscroll (`I-003`) as a separate follow-up.

<!-- doc-verified-against: cb026119899de4bdc2bbdbce94c846080d936f7c -->
