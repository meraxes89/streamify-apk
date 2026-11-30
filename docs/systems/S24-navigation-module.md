---
id: S24
title: Navigation module
tier: client
status: active
owner: core-engineering
sources: [streamify-modules/navigation/]
tests: [streamify-modules/navigation/src/commonTest/kotlin/com/streamify/navigation/]
---

# S24 — Navigation module

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Pure KMP navigation mechanism (`:streamify-navigation`, package `com.streamify.navigation`):
  - `MotionKind`, `ChromePolicy`, `ScreenPolicy`, `PolicyResolver`, `policyResolverOf`
  - `MotionSpec` and pair-based `MotionResolver.resolve(initial, target, pop)`
  - `NavigationCapability.heroesAllowed(reduceMotion, tier4SoftwareRasterizer)`
  - `StreamifyNavHost`, `rememberChromePolicy`, `streamifyComposable`
  - `StreamifySharedTransitionLayout`, `HeroKey` (with explicit `mount` discriminator), `Modifier.sharedHero`
  - `PlatformPredictiveBackHandler` (`expect`/`actual` for Android, JVM, iOS, WasmJS) and `settlePredictiveRelease`

## Does not own

- App `@Serializable` route destinations, navigation graphs, route → `ScreenPolicy` mappings, `ForceDarkContent` theme wrapping, or shell chrome layout (owned by `composeApp` / S01–S05).

## Current truth

- Scaffolded as a standalone KMP library (`android`, `jvm`, `wasmJs`, `iosArm64`, `iosSimulatorArm64`) with `compose.compiler` and `navigation-compose 2.9.2`.
- `StreamifyNavHost` keeps `NavGraphBuilder` identity stable across policy/config updates: `policies` is evaluated inside NavHost-level transition lambdas and `rememberChromePolicy`, never captured in `builder`.
- `composeApp` declares `api(projects.streamifyNavigation)` (Phase B); app graph adoption follows in Phase C.

## Interfaces

- `composeApp` → `:streamify-navigation` (`PolicyResolver`, `StreamifyNavHost`, `rememberChromePolicy`, `StreamifySharedTransitionLayout`, `streamifyComposable`, `Modifier.sharedHero`, `PlatformPredictiveBackHandler`).

## Decisions and specs

- Idea log: [I-002](../IDEA_LOG.md) (#355)

## Known limits / debt

- App routes and shell overlays are not yet wired to `:streamify-navigation` in Phase B.

## Refinement backlog

- Complete Phase C app adoption (`App.kt`, 5 navigation graphs, shell overlays) and add `RFC-006` / `ADR-012`.

<!-- doc-verified-against: 358012400edeb418f4cdcda0da281139abc10650 -->
