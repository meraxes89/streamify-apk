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
  - `BackLayer`, `BackPriorityCoordinator`, `LocalBackCoordinator`, `InstallPlatformBackBridge` (`AndroidBackBridge` on Android), `CoordinatorBackHandler`, `CoordinatorPredictiveBackHandler`, `PlatformPredictiveBackHandler`, and `settlePredictiveRelease`

## Does not own

- App `@Serializable` route destinations, navigation graphs, route → `ScreenPolicy` mappings, `ForceDarkContent` theme wrapping, or shell chrome layout (owned by `composeApp` / S01–S05).

## Current truth

- Scaffolded as a standalone KMP library (`android`, `jvm`, `wasmJs`, `iosArm64`, `iosSimulatorArm64`) with `compose.compiler` and `navigation-compose 2.9.2`.
- `StreamifyNavHost` keeps `NavGraphBuilder` identity stable across policy/config updates: `policies` is evaluated inside NavHost-level transition lambdas and `rememberChromePolicy`, never captured in `builder`. `NavEntranceRegistry` stages `MotionSpec`s in transition lambdas and commits them to a `SnapshotStateMap` via `SideEffect` (with `DisposableEffect` eviction on dispose) so interrupted mid-flight pop gestures observe `isPop = true` reactively without mutating snapshot state inside transitions; `MotionResolver.resolve` populates actual per-kind durations (`220/180 ms` `DepthPush` fallback, `200/160 ms` `HeroExpand`, `150 ms` `Fade` tween with 200 ms spec lift, `340/240 ms` `SlideVertical`, `0 ms` `None`); `StreamifyNavHost` wraps destinations in an opaque `containerColor` canvas (`MaterialTheme.colorScheme.background` in `AppNavigationGraph`), and `AppNavigationGraph` threads `hasActiveHero` (heroes enabled, non-landscape orientation via `currentOrientation()`, and a pending seed hero) into `StreamifyNavHost`, which falls back to `{ LocalNavigationSeedStore.current.hasPendingHero() }` when the caller does not supply it; the flag switches `MotionKind.SharedAxisZ` between `HeroExpand` (200 ms fade with zero parent scale when `sharedHero` is active) and opaque `DepthPush` fallback (when no hero anchor exists, on Tier4 software rasterizers, or in landscape where Success receivers are portrait-only). Pending-hero entry binding runs in a `LaunchedEffect` on the settled entry, never inside transition lambdas. Top-level tabs, secondary screens, and login flows use the `Fade` motion kind (150 ms); only detail screens use `SharedAxisZ`. `StreamifyNavHost` clears `pendingHero` once the back stack settles away from the hero entry rather than before `popBackStack()`, preserving return hero morphs.
- `MotionKind.SharedAxisX` uses an opaque parallax `DepthPush` (`100% -> 0%` incoming over `220 ms` enter / `180 ms` pop, `0% -> -12%` outgoing parallax) without `fadeIn`/`fadeOut` ghosting; no prod destination currently assigns `SharedAxisX` (tabs/secondary/logins use `Fade`), and the same `DepthPush` timing backs the `SharedAxisZ` no-hero fallback. `Modifier.sharedHero` passes an explicit `boundsTransform` spring (`dampingRatio = 0.95f`, `stiffness = 380f`) so hero bounds are coupled to the parent fade durations instead of Compose's default spring.
- `HomeItemContentPlaylist`, `SeededDetailLoadingSkeleton`, `AlbumScreen`, and `PlaylistScreen` wire surface-scoped `Modifier.sharedHero(heroKey)` and `placeholderMemoryCacheKey(seed.artworkCacheKey)` for Frame-0 artwork continuity (detaching `SeededDetailLoadingSkeleton`'s `sharedHero` as soon as `Success` loads so `Crossfade` never duplicates a `HeroKey`, and clipping `CircleShape` when `DestinationSeed.isCircularArtwork` is true), with `sovereignBarBlurStyle(..., allowBlur = ...)` remembering `HazeBlurStyle` and gating `hazeBlur` until post-transition scroll.
- `StreamifySharedTransitionLayout` in `AppNavigationGraph` is gated by `NavigationCapability.heroesAllowed(reduceMotion, isTier4SoftwareRasterizer())`.
- `StreamifyNavigator` (`LocalStreamifyNavigator`) gates navigation on `Lifecycle.State.RESUMED` and a `350 ms` identical-route double-tap window (`NavigationTapGate`), wired across `HomeScreen`, `HomeBrainShelves`, and `AdapterItems`, and populates `NavigationSeedStore` (`DestinationSeed`) on tap.
- `AppScreenPolicies` splits `ChromePolicy` by hierarchy depth (`detailScreen` collapses phone `showNavBar` while keeping `showMiniPlayer` and `showRailOnExpanded`; `secondaryScreen` collapses phone bottom bar & mini-player while keeping `showRailOnExpanded`), and `App.kt` docks `MiniPlayer` smoothly above `navigationBarsPadding()` on detail drill-downs.
- `AlbumScreen`, `PlaylistScreen`, and `MoodScreen` render `SeededDetailLoadingSkeleton` / `SeededListLoadingSkeleton` hydrated from `LocalNavigationSeedStore` on Frame 0 instead of bare `CenterLoadingBox` spinners; `ArtistScreen`, `PodcastsScreen`, `MoreAlbumsScreen`, and `BrowseScreen` render `SeededListLoadingSkeleton` in their Loading states for the same reason (inline paging/suggestion spinners in `LocalPlaylistScreen` stay).
- `HomeScreen` hydrates its top header glow synchronously on Frame 0 from `ArtworkPaletteCache.shared` (128-entry LRU, Coil3 `SingletonImageLoader` + `Palette.from` on `Dispatchers.Default`), removing the per-composable `HttpClient(CIO)` palette fetch.
- `BackPriorityCoordinator` is the single KMP Z-order arbiter for back handling across Android, Desktop JVM, iOS, and WasmJS: explicit `BackLayer` priorities (`SCREEN_MODE=100`, `PLAYER_SHEET=200`, `PLAYER_SUB_PANEL=300`, `MODAL_SHEET=400`, `OVERLAY_MENU=500`, with `NavHost` implicitly below at `0`) resolve cross-layer conflicts deterministically and break same-layer ties by monotonic activation sequence (LIFO). On Android, `InstallPlatformBackBridge` mounts one persistent predictive-capable `OnBackPressedCallback` backed by `BackBridgeDispatchSession` (pinning `inFlight` across mid-gesture `enabled = false` transitions and deferring `promoteToTop()` until `finishGesture()`), while `StreamifyNavHost` calls `ensureBridgeAboveNavHost()` immediately after `NavHost(...)` inside `Scaffold`'s `SubcomposeLayout` pass so cold starts/restores never invert priority. Both `PlatformBackHandler` and `PlatformPredictiveBackHandler` require an explicit `BackLayer` (no default parameter), and `NavigationRegressionTest.noDirectAndroidxBackHandlerImportsOutsideNavigationAndroidMain` blocks direct `androidx.activity.compose.BackHandler`/`PredictiveBackHandler` imports outside `streamify-modules/navigation/src/androidMain`. `BackPriorityCoordinatorTest` covers all 5 dispatch matrix cases. `settlePredictiveRelease` (`spring(0.95f, 380f)`, `committedScale = 0.92f`) and `predictiveSettleTarget` remain pinned in `PredictiveBackAndHeroTest`.
- `composeApp` adopts `:streamify-navigation` across `App.kt`, all 5 navigation graphs (`StreamifyNavHost`, `streamifyComposable`, `StreamifySharedTransitionLayout` gated by `NavigationCapability.heroesAllowed(reduceMotion, isTier4SoftwareRasterizer())`), `AppScreenPolicies` (30 destinations, `topLevelTab`/`secondaryScreen`/`loginScreen` using `MotionKind.Fade`, `detailScreen` using `MotionKind.SharedAxisZ`), symmetric `NavController.navigateTopLevelTab` across `App.kt`/`AppBottomNavigationBar`/`LiquidGlassAppBottomNavigationBar`/`DesktopSidebar`, `LocalNavEntranceInfo`-keyed `StaggeredEntranceHost` across `HomeScreen`/`SearchScreen`/`SettingScreen`/`LibraryScreen`/`AlbumScreen`/`PlaylistScreen`, `NowPlayingScreen`, `NowPlayingContentSoundCloud`, and `SearchScreen` (`PlatformPredictiveBackHandler`).
- Tab `ViewModel`s (`LibraryViewModel`, `HomeViewModel`, `AnalyticsViewModel`, like `SearchViewModel`) are Koin `single`s retrieved via `koinInject()`, so tab switches keep their state instead of recreating the VM per entry; `LibraryScreen`'s `YOUR_LIBRARY` branch guards its three getters on empty state like the YouTube/Chart branches. Backdrop capture is gated while a nav transition runs (`visibleEntries.size > 1` at the app root; `LocalNavAnimatedVisibilityScope.transition.isRunning` at detail/header/chip sites), with the settled frame captured when the transition ends. The liquid-glass folding bar is Android-only (`useFoldingBar` in `App.kt`); other platforms use the flat bar plus docked mini player. Glass capsule tabs, the glass Search FAB, and `DesktopSidebar` rows expose `Role.Tab` + `selected` semantics (flat-bar pattern); the glass blob fades out while Search is selected. Reduce-motion is observed reactively on Android (`ContentObserver` on `ANIMATOR_DURATION_SCALE`), iOS (notification), and Wasm (`matchMedia` listener) in both `composeApp` and `:streamify-motion`; the scale is still treated as binary (0 vs non-0), so 0.5×/2× animator scales do not stretch resolver durations. Orphan hero keys are dropped at seed sites whose tiles never render `sharedHero` (SpeedDial, SDUI navigate), and Album/Playlist → Artist taps go through `navigateGuarded(seed = null)` so no stale hero rebinds.

## Interfaces

- `composeApp` → `:streamify-navigation` (`PolicyResolver`, `StreamifyNavHost`, `rememberChromePolicy`, `StreamifySharedTransitionLayout`, `streamifyComposable`, `StreamifyNavigator`, `LocalStreamifyNavigator`, `NavController.navigateGuarded`, `Modifier.sharedHero`, `PlatformPredictiveBackHandler`, `LocalFallbackBackHandler`).

## Decisions and specs

- Idea log: [I-002](../IDEA_LOG.md) (#355)
- Spec: [RFC-006](../rfc/RFC-006-kmp-navigation-module.md)
- Decision: [ADR-016](../adr/ADR-016-streamify-navigation-module.md), [ADR-018](../adr/ADR-018-spatial-navigation-polish.md)

## Known limits / debt

- Predictive back off-Android is commit-only: JVM/iOS/Wasm actuals invoke `onCommit` and drop progress/cancel, so `settlePredictiveRelease` is unreachable there; the iOS `handleIosBack()` trigger has no in-repo Swift host caller yet. Reduce-motion platform detection treats the animator scale as binary (0 vs non-0): mid-session toggles are observed, but 0.5×/2× scales do not stretch resolver durations.
- `MiniPlayer` ↔ `NowPlayingScreen` hero morphing on phone/tablet-portrait is now handled by the persistent in-tree `PlayerBottomSheet` (`S01` / `:streamify-motion` `PlayerSheetState` + `PlayerSheetContainer`), replacing `ModalBottomSheet` while keeping `chromePolicy.showNavBar` decoupled from `isShowNowPlaylistScreen` so `LiquidGlassAppBottomNavigationBar` fades with sheet progress instead of sliding against the morph; `sharedHero` remains scoped to `StreamifySharedTransitionLayout` destinations inside `AppNavigationGraph`.

## Refinement backlog

- Evaluate Felicity-style item-level spring overscroll (`I-003`) as a separate follow-up.

<!-- doc-verified-against: 3a889d42ed9f3dad6ad1e4f44bc10dac99a6d7fb -->
