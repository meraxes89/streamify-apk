---
id: S25
title: Navigation module
tier: client
status: active
owner: core-engineering
sources: [streamify-modules/navigation/]
tests: [streamify-modules/navigation/src/commonTest/kotlin/com/streamify/navigation/, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/ui/navigation/AppScreenPoliciesTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/ui/theme/ArtworkPaletteCacheTest.kt, composeApp/src/jvmTest/kotlin/com/maxrave/simpmusic/ui/navigation/NavigationRegressionTest.kt]
---

# S25 — Navigation module

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Pure KMP navigation mechanism (`:streamify-navigation`, package `com.streamify.navigation`):
  - `MotionKind`, `ChromePolicy`, `ScreenPolicy`, `PolicyResolver`, `policyResolverOf`
  - `MotionSpec` and pair-based `MotionResolver.resolve(initial, target, pop)`
  - `NavigationCapability.heroesAllowed(reduceMotion, tier4SoftwareRasterizer)`
  - `StreamifyNavHost`, `rememberChromePolicy`, `streamifyComposable`, `NavEntranceInfo`, `LocalNavEntranceInfo`, `LocalNavContainerColor`
  - `StreamifyNavigator`, `LocalStreamifyNavigator`, `rememberStreamifyNavigator`, `NavController.navigateGuarded`
  - `DestinationSeed`, `NavigationSeedStore`, `LocalNavigationSeedStore`
  - `ChromePolicy` (`showNavBar`, `showMiniPlayer`, `showRailOnExpanded`)
  - `StreamifySharedTransitionLayout`, `HeroKey` (with explicit `mount` discriminator), `Modifier.sharedHero`
  - `PlatformPredictiveBackHandler` (`expect`/`actual` for Android, JVM, iOS, WasmJS) and `settlePredictiveRelease`

## Does not own

- App `@Serializable` route destinations, navigation graphs, route → `ScreenPolicy` mappings, `ForceDarkContent` theme wrapping, or shell chrome layout (owned by `composeApp` / S01–S05).

## Current truth

- Scaffolded as a standalone KMP library (`android`, `jvm`, `wasmJs`, `iosArm64`, `iosSimulatorArm64`) with `compose.compiler` and `navigation-compose 2.9.2`.
- `StreamifyNavHost` keeps `NavGraphBuilder` identity stable across policy/config updates: `policies` is evaluated inside NavHost-level transition lambdas and `rememberChromePolicy`, never captured in `builder`. `NavEntranceRegistry` stages `MotionSpec`s in transition lambdas and commits them to a `SnapshotStateMap` via `SideEffect` (with `DisposableEffect` eviction on dispose) so interrupted mid-flight pop gestures observe `isPop = true` reactively without mutating snapshot state inside transitions; `MotionResolver.resolve` populates actual per-kind durations (`280/240 ms` `DepthPush`, `200/240 ms` `HeroExpand`, `200 ms` `Fade`, `340 ms` `SlideVertical`, `0 ms` `None`); `StreamifyNavHost` wraps destinations in an opaque `containerColor` canvas (`MaterialTheme.colorScheme.background` in `AppNavigationGraph`), and `hasActiveHero` (defaulting to `LocalNavigationSeedStore.current.hasPendingHero()`) switches `MotionKind.SharedAxisZ` between `HeroExpand` (200 ms fade with zero parent scale when `sharedHero` is active) and opaque `DepthPush` fallback (when no hero anchor exists). `StreamifyNavHost` clears `pendingHero` once the back stack settles away from the hero entry rather than before `popBackStack()`, preserving return hero morphs.
- `MotionKind.SharedAxisX` uses an opaque parallax `DepthPush` (`100% -> 0%` incoming over `280 ms` enter / `240 ms` pop, `0% -> -12%` outgoing parallax) without `fadeIn`/`fadeOut` ghosting.
- `HomeItemContentPlaylist`, `SeededDetailLoadingSkeleton`, `AlbumScreen`, and `PlaylistScreen` wire surface-scoped `Modifier.sharedHero(heroKey)` and `placeholderMemoryCacheKey(seed.artworkCacheKey)` for Frame-0 artwork continuity (detaching `SeededDetailLoadingSkeleton`'s `sharedHero` as soon as `Success` loads so `Crossfade` never duplicates a `HeroKey`, and clipping `CircleShape` when `DestinationSeed.isCircularArtwork` is true), with `sovereignBarBlurStyle(..., allowBlur = ...)` remembering `HazeBlurStyle` and gating `hazeBlur` until post-transition scroll.
- `StreamifySharedTransitionLayout` in `AppNavigationGraph` is gated by `NavigationCapability.heroesAllowed(reduceMotion, isTier4SoftwareRasterizer())`.
- `StreamifyNavigator` (`LocalStreamifyNavigator`) gates navigation on `Lifecycle.State.RESUMED` and a `350 ms` identical-route double-tap window (`NavigationTapGate`), wired across `HomeScreen`, `HomeBrainShelves`, and `AdapterItems`, and populates `NavigationSeedStore` (`DestinationSeed`) on tap.
- `AppScreenPolicies` splits `ChromePolicy` by hierarchy depth (`detailScreen` collapses phone `showNavBar` while keeping `showMiniPlayer` and `showRailOnExpanded`; `secondaryScreen` collapses phone bottom bar & mini-player while keeping `showRailOnExpanded`), and `App.kt` docks `MiniPlayer` smoothly above `navigationBarsPadding()` on detail drill-downs.
- `AlbumScreen`, `PlaylistScreen`, and `MoodScreen` render `SeededDetailLoadingSkeleton` / `SeededListLoadingSkeleton` hydrated from `LocalNavigationSeedStore` on Frame 0 instead of bare `CenterLoadingBox` spinners.
- `HomeScreen` hydrates its top header glow synchronously on Frame 0 from `ArtworkPaletteCache.shared` (128-entry LRU, Coil3 `SingletonImageLoader` + `Palette.from` on `Dispatchers.Default`), removing the per-composable `HttpClient(CIO)` palette fetch.
- `PlatformPredictiveBackHandler` uses Android's `PredictiveBackHandler` (progress/cancel/commit) with `settlePredictiveRelease` (`spring(0.95f, 380f)`, `committedScale = 0.92f`), while JVM, iOS, and WasmJS delegate commit-only back handling to `LocalFallbackBackHandler`.
- `composeApp` adopts `:streamify-navigation` across `App.kt`, all 5 navigation graphs (`StreamifyNavHost`, `streamifyComposable`, `StreamifySharedTransitionLayout` gated by `NavigationCapability.heroesAllowed(reduceMotion, isTier4SoftwareRasterizer())`), `AppScreenPolicies` (30 destinations, `topLevelTab` using `MotionKind.SharedAxisX`), symmetric `NavController.navigateTopLevelTab` across `App.kt`/`AppBottomNavigationBar`/`LiquidGlassAppBottomNavigationBar`/`DesktopSidebar`, `LocalNavEntranceInfo`-keyed `StaggeredEntranceHost` across `HomeScreen`/`SearchScreen`/`SettingScreen`/`LibraryScreen`/`AlbumScreen`/`PlaylistScreen`, `NowPlayingScreen`, `NowPlayingContentSoundCloud`, and `SearchScreen` (`PlatformPredictiveBackHandler`).

## Interfaces

- `composeApp` → `:streamify-navigation` (`PolicyResolver`, `StreamifyNavHost`, `rememberChromePolicy`, `StreamifySharedTransitionLayout`, `streamifyComposable`, `StreamifyNavigator`, `LocalStreamifyNavigator`, `NavController.navigateGuarded`, `Modifier.sharedHero`, `PlatformPredictiveBackHandler`, `LocalFallbackBackHandler`).

## Decisions and specs

- Idea log: [I-002](../IDEA_LOG.md) (#355)
- Spec: [RFC-006](../rfc/RFC-006-kmp-navigation-module.md)
- Decision: [ADR-016](../adr/ADR-016-streamify-navigation-module.md), [ADR-018](../adr/ADR-018-spatial-navigation-polish.md)

## Known limits / debt

- `MiniPlayer` ↔ `NowPlayingScreen` hero morphing on phone/tablet-portrait is now handled by the persistent in-tree `PlayerBottomSheet` (`S01` / `:streamify-motion` `PlayerSheetState` + `PlayerSheetContainer`), replacing `ModalBottomSheet` while keeping `chromePolicy.showNavBar` decoupled from `isShowNowPlaylistScreen` so `LiquidGlassAppBottomNavigationBar` fades with sheet progress instead of sliding against the morph; `sharedHero` remains scoped to `StreamifySharedTransitionLayout` destinations inside `AppNavigationGraph`.

## Refinement backlog

- Evaluate Felicity-style item-level spring overscroll (`I-003`) as a separate follow-up.

<!-- doc-verified-against: 2efa7ff867617d00e43f410a05c2e12042927500 -->
