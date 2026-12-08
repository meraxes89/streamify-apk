---
id: S01
title: Android shell
tier: shell
status: active
owner: platform-android
sources: [androidApp/, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/startup/]
tests: [composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/startup/ColdStartGateTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/ui/component/ExpressiveCornerBackdropTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/ui/theme/DynamicSongThemeTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/ui/screen/player/PlayerSheetContainerTest.kt]
---

# S01 — Android shell

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Application entry, manifest, foreground service declarations, widgets and release signing for the main phone app.
- Hosts the Compose UI and wires Koin; delegates playback to S06.

## Does not own

- Playback policy (S06), DSP math (S08), sync protocol (S11).

## Current truth

- Vivo variant is a separate shell (S02). `androidApp/build.gradle.kts` declares the packaging excludes; native packaging was removed with the retired engine.
- `DataStoreManagerImpl` (`core.patch`) defaults unset `THEME_MODE` to `THEME_MODE_DARK`, and `StreamifyDefaultsInitializer` applies one-time defaults (guarded by `streamify_defaults_v2_applied`, `streamify_album_art_theme_default_v1_applied`, and `streamify_liquid_glass_default_v1_applied`, with `streamify_defaults_v4_all_applied` fast path) setting `THEME_MODE_SYSTEM`, `THEME_COLOR_ALBUM_ART` (upgrading `DEFAULT`/`WALLPAPER` while preserving `CUSTOM`), `normalizeVolume = true`, and `enableLiquidGlass = true` (with matching `MainActivity` `StartupThemeSnapshot` cold-start fallback) without overwriting subsequent user choices.
- Shared KMP Compose UI hoists playback timeline collection to leaf composables (`PlayerTimelineLeaf.kt`, `SharedViewModel.currentLyricLineIndex`), provides `LocalAppWindowSizeClass` (`Compact`/`Medium`/`Expanded`) from `App.kt`, attaches `contentDescription` / `Role.Button` semantics on shared interactive controls, and keeps `Modifier.layerBackdrop(backdrop)` anchored to a single content `Box` across `isTablet` orientation transitions on phones.
- Navigation, spatial motion (`MotionResolver`), reactive shell chrome (`rememberChromePolicy`), and predictive back (`PlatformPredictiveBackHandler`) are driven by `:streamify-navigation` (S25, [ADR-016](../adr/ADR-016-streamify-navigation-module.md)) via `AppScreenPolicies` without imperative `hideNavBar`/`showNavBar` callbacks or feature flags.
- `StreamifySplashScreen` and `GoogleOnboardingAuthScreen` share `ExpressiveCornerBackdrop` (`ExpressiveCornerBackdropTokens`, `MaterialShapes.Cookie7Sided` ↔ `Cookie9Sided` corner morph + sweeping oval derived from `MaterialTheme.colorScheme` and `LocalIsDarkTheme`, gated on `Lifecycle.State.RESUMED` and `MotionDurationScale`, and kept active while `AuthState.Loading` or Google sign-in is in progress).
- Cold-start coordination (Phase 1) uses the monotonic `ColdStartGate` (`BootStage`: `PRE_COMPOSE` → `SPLASH_ACTIVE` → `SPLASH_PREMOUNT_SHELL` → `INTERACTIVE_READY`), pre-warms `StreamifyAuthManager.initAsync` (with in-memory `SecretKey` caching in `AndroidTokenCipher`) and the 4-key `StartupThemeSnapshot` on `Dispatchers.IO` during `MainActivity.onCreate()` (capped at 120 ms on `installSplashScreen()`), and decouples `LocalLiquidGlassEnabled` from `AppTheme` so DataStore emissions do not recompose the root color scheme mid-splash.
- Cold-start staging (Phase 2 & 3) holds `MainAppContent` (`SharedViewModel` + 14+ DataStore collectors) until `SPLASH_PREMOUNT_SHELL` (`onEntranceSettled` or `1350 ms` safety ceiling), splits `startKoin {}` from `loadAllModules(...)`/`loadKoinModules(...)` in `SimpMusicApplication.onCreate()` (Path A, zero `core/` diff) so `createdAtStart = true` singletons (`SimpleCache` ×3, `YouTube`, `Spotify`, `CastHandoffManager`) do not block the main thread before first frame and `SimpleCache`s warm on `coldStartIoDispatcher` at `INTERACTIVE_READY`, uses lazy `Configuration.Provider` for `WorkManager`, disables Sentry Gradle `tracingInstrumentation` (retaining `SentryAndroid.init`), gates `StreamifyMedia3Module.init`, `NotificationRuntimeRegistry`, `StreamifyDefaultsInitializer` (`streamify_defaults_v3_all_applied` sentinel), `startMusicService()`, `checkForUpdate()`, `checkIsRestoring()`, `runSmartDownloadsIfDue()`, `syncLibraryIfDue()`, `SharedViewModel` download-state resets, `HomeViewModel` chart fetches, `StreamifySyncEngine`/`SyncCoordinator` triggers, and `SimpMusicApplication` WAL/scheduler maintenance (on `Dispatchers.IO.limitedParallelism(2)`) until `INTERACTIVE_READY`—with `Intent.isImmediateMediaOrNotificationLaunch()` bypasses for media/widget/notification cold launches—and moves `ExpressiveCornerBackdrop` + `SireenBrandingBadge` into zero-allocation `drawWithCache` paths with `shouldRebuildMorphPath` dirty-checking.
- `AnalyticsScreen` uses `MaterialTheme.colorScheme.background` for its page ground and header scrim (`#434`), keeping top-track header artwork and `ShareReceiptSheet`'s artwork-derived `receiptSeed` intact. Playback recording and period computation run in `composeApp` (`PlaybackAnalyticsRecorder` 3-state `loadedTrack`/`activeSession` FSM, multi-entry keyed crash WAL + sequential commit channel, 30-min idle expiry, `AnalyticsEventLedger` semantic invalidation routing `PLAYBACK_RECORDED` → `syncDelta()`, `CATALOG_HYDRATED` → metadata-only refresh, `SYNC_APPLIED`/`HISTORY_DELETED`/`FULL_RESET` → `reset()`, `StreamifyAnalyticsEngine` with 3-tier artist fallback, and `AnalyticsViewModel` stale-while-revalidate `flatMapLatest` pipeline including `showRange()`) fed by `core.patch`'s minimal `PlaybackTelemetryBridge` seam (`DatabaseDao.kt` and `playback_event` schema remain untouched). Alongside qualified Room commits, `ListeningTelemetrySpine` captures lossless monthly NDJSON shards (`MonthlyTelemetryLedger`: `WrappedPlaybackEvent` with `SCRUB_PASS` `<1.5s` drop + `BOUNCE_SKIP`/`MID_SKIP` sidecar logging, `WrappedInteractionEvent`, `sessionId`/`sessionSeq`, `consecutiveLoopIndex`, directional seeks, lyrics dwell, `ListenTogether` jam state), Stage-0 birth-time `FrozenCatalogStore`, monotonic `FirstSeenIndex`, and `MonthlyRollupEngine` (sealing closed months into `telemetry-rollup-YYYY-MM` and computing `AnnualWrappedMetrics` with utility/podcast quarantine) over `BrainSegmentWriter`, while `CatalogHydrationCoordinator` and `scripts/enrich_catalog_queue.py` (`track_index` Phase 2 migration) upgrade snapshots monotonically. `TelemetrySyncCoordinator` syncs batched 50-event deltas (`playback_telemetry_v5`) and sealed rollups (`wrapped_snapshots`) over any active network (no Wi-Fi-only gate), and `.backup` export/restore (`isExportableHomeBrainEntry` + `TelemetryBackupArchive`) merges restored shards, catalog tiers, and first-seen timestamps non-destructively.

## Interfaces

- UI → Koin graph → S06/S08/S11; system → service → notifications.

## Decisions and specs

- Spec: [11_playback_ui.md](../architecture/engines/11_playback_ui.md)

## Current truth additions (ADR-013, S24)

- `SimpMusicApplication` loads `streamifyGraphicsModule` alongside `viewModelModule`, which binds `SovereignGraphicsBetaController` (`sovereign_graphics_beta`, default on) and exposes `LocalSovereignGraphicsBeta` + diagnostics in Settings → Appearance (ADR-013, S24).
- `SovereignEnvironmentMonitor.android.kt` reports physical `pixelCount` + `refreshRateHz` (`SovereignGraphicsRuntime.reportDisplayMetrics`) and caches `GL_RENDERER` per `Build.FINGERPRINT` (`sovereign_gpu_probe` prefs); `HomeScreen.kt`, `HomeSectionStyles.kt`, and `AdapterItems.kt` pass explicit `.size(px, px)` and `remember`ed `ImageRequest`s on Home thumbnails/avatars to prevent oversized hardware bitmap allocations.
- Startup & `doFrame` decoupling (Phase 2): `SimpMusicApplication.onCreate()` defers `PlaybackTelemetryBridge.attach(...)` until `ColdStartGate.INTERACTIVE_READY` (backed by a 64-event pre-attach ring buffer in `core.patch`), `AnalyticsModule` resolves `SongRepository`/`AlbumRepository` lazily inside `ListeningTelemetrySpine`, `Crashlytics.kt` skips `SentryAndroid.init` when `dsn.isBlank()`, Koin `androidLogger` defaults to `Level.ERROR` (opt-in via `streamify.koin.debug=true`), and `App.kt` pre-warms `TierGovernor` + `HomeBrain` on `Dispatchers.Default` during `SPLASH_ACTIVE` while yielding 1 `withFrameNanos` frame before mounting `MainAppContent`.
- Shared OkHttp pool (Phase 4): `networkCoreModule` (`SharedOkHttpProvider`) provides a single `OkHttpClient` (`named("root_okhttp")`, shared `ConnectionPool` + `Dispatcher`) derived via `.newBuilder()` by Coil (`SimpMusicApplication.newImageLoader`) and `PlatformUpdater.android.kt`.
- Dynamic song-artwork theming (`THEME_COLOR_ALBUM_ART`, default on): `App.kt` observes the active track's artwork (`mediaItem.metadata.artworkUri` with `songEntity?.thumbnails` fallback, collected via `SharedViewModel` `distinctUntilChangedBy { videoId to thumbnails }`) via `rememberArtworkSeedColor` (128×128 `Precision.EXACT` Coil request with `.allowHardware(false)` converted via `toReadableBitmap` on `Dispatchers.Default`, retaining the previous song's seed across uncached track changes until extraction finishes so Song A transitions directly to Song B, scored via `themeColorOrNull()` with `ArtworkPaletteCache.shared` fallback and `ArtworkThemeSeedCache` LRU caching), falls back to `platformDynamicColorScheme(isDark)` when idle (`shouldUseWallpaperFallback`), adapts MaterialKolor `PaletteStyle` to seed HCT chroma (`resolveArtworkPaletteStyle`: `Neutral` / `TonalSpot` / `Vibrant`), uses `ColorSpec.SpecVersion.SPEC_2025` while keeping seed-tinted light surfaces (`shouldKeepDynamicLightSurfaces`), validates contrast via `ColorScheme.isLegible(isDark)` (`Theme.kt`), and smoothly interpolates `AppTheme` + `LocalForcedDarkColorScheme` tokens across track changes via `animateColorScheme` (respecting `LocalReduceMotion`).
- Morphing MiniPlayer ↔ NowPlaying sheet (`PlayerBottomSheet`): on phone and tablet portrait (`!isTabletLandscape`), `App.kt` replaces `ModalBottomSheet` with a persistent in-tree `PlayerBottomSheet` backed by `:streamify-motion` `PlayerSheetState` (`rememberPlayerSheetState` with `expandSpatialSpec = spring(0.86f, 260f)` and collapse `MotionScheme.expressive().defaultSpatialSpec()`), `preserveContentWhenCollapsed = isShowMiniPlayer` (keeping `NowPlayingScreenContent` pre-warmed while skipping placement/drawing/touch interception when collapsed and using `CompositingStrategy.ModulateAlpha` during transitions instead of full-screen `Offscreen` FBOs), `LocalPlayerSheetContainer` / `reportPlayerSheetBounds` (morphing from any docked `MiniPlayer` host's `Rect` and `16.dp` corner radius to full screen), `PlayerSheetMotion` staggered crossfades, `MiniPlayer` 1:1 upward drag-to-expand alongside downward drag-to-close, `NowPlayingScreenContent` `preUpPostDownNestedScrollConnection`, and `PlatformPredictiveBackHandler`; on tablet landscape and desktop (`isTabletLandscape`), `tabletMiniPlayer` remains visible on the left while the 35% right-hand side panel expands/shrinks via `MotionScheme.expressive()` `defaultSpatialSpec()` / `fastEffectsSpec()`.
## Known limits / debt

- Manifest hygiene has prior audit findings (audit doc `docs/nano/PHASE_1_AUDIO_DSP_AUDIT.md`, historical).

## Refinement backlog

- Re-verify manifest permissions against current targetSdk.

<!-- doc-verified-against: d76eb9a819a68675954c90d3873ffb9e749c5b00 -->
