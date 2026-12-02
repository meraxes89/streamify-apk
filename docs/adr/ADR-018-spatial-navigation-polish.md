---
id: ADR-018
title: Spatial navigation polish — opaque DepthPush, HeroExpand, tap-gated StreamifyNavigator, and Frame-0 NavigationSeedStore
status: Accepted
date: 2026-12-03
amends: ADR-016
---

# ADR-018: Spatial navigation polish (`DepthPush`, `HeroExpand`, `StreamifyNavigator`, `NavigationSeedStore`)

* Amends: [ADR-016](ADR-016-streamify-navigation-module.md)
* Related: [S25 — Navigation module](../systems/S25-navigation-module.md), Issue #468

## Context

Following the initial extraction of `:streamify-navigation` (`ADR-016`), real-device navigation from the Home feed to detail screens exhibited four structural UX defects:
1. Crossfading translucent destinations over an unbacked `NavHost` caused alpha ghosting and double-layer bleed during transitions.
2. Rapid card taps or taps during active exit animations pushed duplicate destinations onto the back stack.
3. Detail screens (`AlbumScreen`, `PlaylistScreen`, `MoodScreen`) mounted bare loading spinners (`CenterLoadingBox`) before network/database hydration completed, dropping tapped artwork and dominant color continuity.
4. Phone bottom-bar hiding on `detailScreen` routes lacked unified `NavigationRail` / docked `MiniPlayer` choreography, and `MotionKind.SharedAxisZ` parent scaling jittered shared-element overlays.

## Decision

1. **Opaque `DepthPush` (`MotionKind.SharedAxisX`) & `HeroExpand` (`MotionKind.SharedAxisZ`)**:
   - `StreamifyNavHost` wraps each `streamifyComposable` destination in an opaque `containerColor` canvas (`MaterialTheme.colorScheme.background` in `AppNavigationGraph`).
   - `MotionKind.SharedAxisX` uses an opaque horizontal parallax `DepthPush` (`100% -> 0%` incoming over `280 ms` enter / `240 ms` pop, `0% -> -12%` outgoing parallax) with `CubicBezierEasing(0.22f, 1f, 0.36f, 1f)` and zero crossfade.
   - `MotionKind.SharedAxisZ` runs `HeroExpand` (`200 ms` enter / `240 ms` exit fade with zero parent scale) when `hasActiveHero()` is true, and falls back to opaque `DepthPush` when no hero anchor exists.
2. **Lifecycle- and tap-gated `StreamifyNavigator`**:
   - `StreamifyNavigator` (`LocalStreamifyNavigator`, `NavController.navigateGuarded`) gates pushes on `Lifecycle.State.RESUMED` and a `350 ms` per-route `NavigationTapGate`, while `NavController.navigateTopLevelTab` resets the gate and clears any pending hero before switching tabs.
   - `StreamifyNavigator.popBack()` preserves `pendingHero` across the return transition; `StreamifyNavHost` clears `pendingHero` once `visibleEntries` settles away from the hero entry.
3. **Frame-0 `NavigationSeedStore` & `ArtworkPaletteCache`**:
   - `NavigationSeedStore` (`LocalNavigationSeedStore`, capacity `16`) transfers `DestinationSeed` metadata synchronously on tap so `SeededDetailLoadingSkeleton` / `SeededListLoadingSkeleton` hydrate immediately on Frame 0, with pure `peek()` reads and explicit `touch()` recency updates.
   - `ArtworkPaletteCache.shared` (capacity `128`, `Mutex`-deduplicated `getOrExtract`) caches extracted `Palette` color tokens across transitions for synchronous Frame-0 header tinting.
4. **Expanded-rail chrome policy (`ChromePolicy.showRailOnExpanded`)**:
   - `ChromePolicy` adds `showRailOnExpanded: Boolean = showNavBar` so `detailScreen` and `secondaryScreen` can collapse the phone bottom bar (docking `MiniPlayer` above `navigationBarsPadding()`) while keeping the tablet/desktop rail visible.

## Consequences

- `MotionResolver` removes the unused `25%` / `0.93f` / `1.04f` constants and reports actual per-kind durations (`280/240 ms`, `200/240 ms`, `200 ms`, `340 ms`, `0 ms`) into `NavEntranceInfo.durationMillis`.
- `AppScreenPolicies` covers 30 destinations across the 5 graphs, with `StreamifySharedTransitionLayout` gated by `NavigationCapability.heroesAllowed(reduceMotion, isTier4SoftwareRasterizer())`.
- Non-Android `PlatformPredictiveBackHandler` actuals continue to delegate commit-only back events to `LocalFallbackBackHandler`, while Android uses `PredictiveBackHandler` with `settlePredictiveRelease` (`spring(0.95f, 380f)`).

## Compliance

- Enforced by `MotionAndPolicyTest`, `EntranceTest`, `NavigationSeedStoreTest`, `StreamifyNavigatorTest`, `AppScreenPoliciesTest`, `ArtworkPaletteCacheTest`, and `NavigationRegressionTest`.
