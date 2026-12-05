# Changelog

All notable changes to Streamify are documented in this file.
The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### Added
- **Speed Dial Mixed-Kind Shortcut Shelf (`S16`, `S01`)**: Added `HomeShelf.SpeedDialShelf` (`SpeedDialKind` ALBUM/PLAYLIST/ARTIST/TRACK, `SpeedDialItem` with stable slot keys and seed tracks) composed by `ShelfComposer.composeSpeedDial` from already-harvested history, playlists, followed artists and taste (zero new `LibraryPort` methods, zero `core/` edits): albums are promoted only for valid `MPRE…` browse ids with a `TRACK` fallback, kinds are capped by `SpeedDialSpec.maxKindShare` (45%), duplicate `(kind, id)`/artwork is dropped, and YTM's passthrough duplicate is suppressed by locale-safe title aliases or >=50% id overlap; `HomeSpeedDialShelf.kt` renders density-snapped 3-column `HorizontalPager` pages on compact and a snapping `LazyRow` on medium/expanded with exact Coil decode sizing and kind-specific artwork grammar, mounted on both native `HomeBrainShelfRow` and SDUI Home via `LocalSlot("home_speed_dial")`, and `ViewportLockMerger` now freezes container shelf prefixes through `HomeEvent.ViewportLockedSlots`.
- **HomeBrain Affect Layer — Liking/Wanting, Session Peak-End, Goal Posterior & Iso Trajectory (`S16`, ADR-020)**: Added `com.streamify.brain.affect` (`AffectEngine`, `LikingWantingStore`, `SessionAppraiser`, `GoalPosteriorEngine`, `OptimalArousalUtility`, `IsoTrajectoryController`, `AntiRuminationFilter`) with separate decayed liking/wanting expectations plus non-decayed `lifetimeLiking`, dormant-nostalgia boosts (`>= 60` days), session-level Peak-End appraisal (running peak + final-two end reward, skip-storm penalty, next-launch trust repair), hook bonuses only from observed `seekBackTargetFraction` in `[0.15, 0.85]`, a Dirichlet-smoothed goal posterior (`COMFORT`/`ENERGIZE`/`FOCUS`/`EXPLORE` + conditional `CATHARSIS` at `affectiveConfidence >= 0.6`, floor `0.05`), a bounded Iso match→probe controller with a hard `<= 65%` anti-rumination ceiling, and one unified Wundt utility consuming `FatigueEngine.satiation()` as the single owner of short-term satiation. Extended `Signal`/`AudioFeatures`/`HomeEvent` additively (schema v3, v2 records still decode), captured replay/save/lyrics/seek-target/route-stable volume in `PlaybackBrainObserver`, persisted the layer on-device in the `affect` segment (`.backup`-exportable), and surfaced it in Settings plus an admin **Brain** tab with kill switches. Shadow by default (`psychologyWeight = 0.0`, cap `0.45`); `isPrivateSession` performs zero reads, updates, or writes (covered by `AffectLayerTest`, `SignalV3MigrationTest`, and `PlaybackBrainObserverTest`).
- **SDUI Phase 3 — Parameterized Detail Templates & Low-Frequency Player Overlays (`S26`)**: Registered `ON_DEMAND_CACHED` specs for `"artist_detail"` (`supportsEntityParams = true`), `"playlist_detail"` (`supportsEntityParams = true`), and `"player_overlays"` in `SduiRuntimeConfig.SCREEN_SPECS`; wired `SduiHostedScreen` into `ArtistScreen` and `PlaylistScreen` (`entityKey` + `param.entityId`/`param.entityType` template reuse with zero extra network fetches) and `SduiPlayerOverlayHost` into `NowPlayingScreen` (low-frequency `SduiOverlayHost` sheets only, keeping the 60 Hz player surface native), backed by `SduiPhase3Test`.
- **SDUI Phases 1 & 2 — Media/Responsive Contracts, Multi-Screen `SduiHostedScreen` & Tiered Preloading (`S26`)**: Extended `:streamify-sdui-contract` / `:tools-sdui-studio` with media actions (`PlayMedia`, `PlayCollection`, `EnqueueMedia`, `OpenMediaMenu`, `ToggleLibrarySave`), `TrackRow`/`MediaCard` tap/secondary/now-playing hooks, `ResponsiveColumns` on `Grid`, `ChipRow`, `StickyActionBar`, `SduiRouteTemplate` allowlist patterns, `SduiStringKeys`, `SduiText.ResKey.fallback`, and `MAX_BOUND_PAGE_ITEMS`/`MAX_ACTIVE_RUNTIMES` limits; upgraded `:streamify-sdui-core` (`SduiValidator`, `SduiTextResolver`, `SduiPreloadTier`) and `:streamify-sdui-compose` (D-Pad/Enter/Menu/long-press focus & `focusGroup()`, `SduiChipRow`, `SduiStickyActionBar`, `SduiComposePorts.nowPlayingFlow`); wired `SduiMediaContextRegistry`, `SduiPlaybackStatePort`, `GraphicsCapabilityTier`, `ComposeStringResAdapter` (`SduiStringKeys` parity), 3-runtime LRU + per-screen kill switches in `SduiScreenCoordinator`, `SduiHostedScreen`, 3s `IDLE_PREFETCH` in `App.kt`, `"search_explore"` (zero-query `SearchScreen`) + `"library"` (`LibraryScreen`) hosting, and per-screen toggles in `AdminDashboardScreen`, backed by `SduiValidatorPhase1Test` and `SduiPhase1Phase2Test`.
- **Unfiltered 1-Call InnerTube Search & LRU-TTL Cache Phase 1 (`S13`)**: Added `UnfilteredYtMusicSearchSource` (single `Ytmusic.search(WEB_REMIX, params = null)` call with locale-independent structural parsing of `musicCardShelfRenderer` and heterogeneous `musicShelfRenderer` shelves), `SearchQueryCache` (100-entry query LRU with 10 min fresh / 60 min SWR TTL, 200-entry 15 min suggestion cache, and in-flight `Deferred` coalescing), and `ElasticSearchRepository` decorator wired into `ViewModelModule.kt` and `SearchViewModel.searchAll()` (reducing `ALL` search from up to 21 HTTP requests to 1 with automatic 2-call fallback and zero `core/` diff), backed by `UnfilteredSearchParserTest`.
- **On-Device Multiplatform Search Core Phase 2 (`S13`)**: Added pure-KMP `:streamify-search-core` (`streamify-modules/search-core/`) implementing lock-free `SearchIndexSnapshot` and `InMemoryLocalSearchEngine` (noise stripping, static Latin diacritic folding, acronyms, 1–4 char prefixes, 3-grams / CJK 2-grams, bounded Damerau-Levenshtein, `CorpusSource` trust tiers, `TasteCore` affinity/recency decay, and `25,000`-doc / `12,000`-harvested LRU caps); wired `SearchCorpusHarvester` (per-source `EnumMap` projection preventing delete-ghosts, lazy `Dispatchers.Default` hydration from Room Library/History/`HomeBrain`, and async remote harvesting), 0 ms-debounce local instant hits in `SearchViewModel` / `SearchScreen.kt`, and the `localSearchEnabled` kill switch without modifying `core/`, backed by `SearchCoreTest` and `SearchCorpusHarvesterTest`.
- **SDUI Platform Integration (`S26`, ADR-019)**: Wired `:streamify-sdui-contract`, `:streamify-sdui-core`, `:streamify-sdui-compose`, and `:tools-sdui-studio` into the root Gradle build, Koin DI (`sduiModule`), and `_ci-desktop.yml`; implemented KMP port adapters (`SduiCryptoAdapter` with pure-Kotlin SHA-256 and `PureKotlinEd25519`, `DataStoreSduiStorageAdapter`, `KtorSduiNetworkAdapter`, `StreamifySduiComposePorts`, `SduiScreenCoordinator`); wired startup `SduiPreloader` (`coldBoot` + `warmRefresh`) in `App.kt`, always-on `HomeScreen` SDUI hosting with native fallback, and `SduiDiagnosticsCard` in `AdminDashboardScreen`.
- **Full Artist Discography Engine & Shared Playlist Header UI (`S13`, `core.patch`)**: Preserved `albumSection?.moreEndpoint` and `singleSection?.moreEndpoint` in `core.patch` (`ArtistParser.kt`) and exposed `ArtistRepository.browseArtistItemsPage` (`YouTube.artistItems` / `artistItemsContinuation`); built `ArtistDiscographyEngine`, `ArtistDiscographyCache` (`BrainSegmentWriter`, 72h TTL, 64-artist LRU, head-release validation), and `DiscographyTrackMerger` (2-tier canonical studio deduplication preserving Live/Remix/Acoustic variants and popularity rank) with `Semaphore(4)` rate-limiting, `429/503` adaptive backoff, and 150-release checkpointed paging; extracted `CollectionHeroHeader` (`CollectionHeroScaffold.kt`) from `PlaylistScreen` and adopted it in `ArtistAllSongsScreen` for 1:1 mobile/desktop liquid-glass header parity, inline search, sort modes (`POPULAR`, `NEWEST`, `OLDEST`, `TITLE`), compilation filtering, and live indexing progress, backed by unit tests in `DiscographyTrackMergerTest`, `ArtistDiscographyCacheTest`, `ArtistDiscographyEngineTest`, and `ArtistAllSongsViewModelTest`.

### Fixed
- **Liquid Glass `MiniPlayer` Black Patch & Tier 2/3 Folded Tab Shift (`S24`, `S01`)**: Replaced the one-shot `remember` full-optics slot latch in `LiquidGlassContainer.kt` with `DisposableEffect` + `opticsSlotTick` retry (`LiquidGlass.kt`) so returning from Settings during `AnimatedVisibility`'s exit overlap re-acquires freed slots instead of staying stuck on `AcrylicScrimGlassEngine`; aligned `MiniPlayer`'s `liquidGlass` shape to `CircleShape` (`MiniPlayer.kt`); added `shouldCaptureDedicatedCrop` + `readFlushTick()` in `LiquidGlassContainer.kt` so Tier 2/3 fold morphs never skip size/position updates; and subtracted `padPx` in `acrylicBackdropTranslateOffset` (`AcrylicScrimGlassEngine.kt`) when `ownsBackdropLayer == true`, with unit tests in `SovereignBackdropPyramidTest` and `AcrylicScrimGlassEngineTest`.
- **Cold-Start Splash Lag Phase 2 — Staged UI/GPU/Sync Mounting & Draw-Phase Backdrop (`S01`, `S16`)**: Staged `Scaffold`/`HomeScreen` mounting behind `BootStage.SPLASH_PREMOUNT_SHELL` (`App.kt`), gated `hazeSource`/`layerBackdrop`, `ArtworkPaletteCache` extraction (`HomeScreen.kt`), `HomeViewModel` chart network fetches, `StreamifySyncEngine`/`SyncCoordinator` triggers, and `SimpMusicApplication`/`MainActivity` background maintenance (throttled on `Dispatchers.IO.limitedParallelism(2)`) behind `BootStage.INTERACTIVE_READY` (`LocalColdStartInteractiveReady`), and converted `ExpressiveCornerBackdrop` + `SireenBrandingBadge` + `StreamifySplashScreen` (`rememberCornerBackdropProgressState`) to zero-allocation `drawWithCache` paths with `shouldRebuildMorphPath` dirty-checking; covered by `ExpressiveCornerBackdropTest`.
- **Cold-Start Splash Lag Phase 1 — Offloaded Auth/Keystore & Pre-Loaded Theme Snapshot (`S01`, `S18`)**: Added monotonic `ColdStartGate` (`BootStage`) and `StartupThemeSnapshot` (`ColdStartGate.kt`), cached `AndroidTokenCipher` `SecretKey` in memory (`PlatformTokenStore.android.kt`) and added `StreamifyAuthManager.initAsync` on `Dispatchers.IO` across all KMP targets, pre-loaded the 4-key theme snapshot and auth session in `MainActivity.onCreate()` under a 120 ms `installSplashScreen()` ceiling, and decoupled `LocalLiquidGlassEnabled` from `AppTheme` (`App.kt`) to eliminate main-thread Keystore stalls and mid-splash root theme recompositions; covered by `ColdStartGateTest`.
- **300% Volume Boost Dynamic Loudness Engine (`S09`, `core.patch`)**: Replaced memoryless `tanh(3x)` waveshaping in `VolumeBoostAudioProcessor.kt` with a pure-Kotlin Float32 `DynamicLoudnessEngine` (25 ms warm-bypass gain smoother, 30 Hz Butterworth HPF, 220 Hz LR4 2-band split compressor, 5 ms lookahead true-peak limiter at `-1.0 dBFS` with Catmull-Rom ISP + `O(1)` monotonic deque + FIR smoother, and 1-LSB TPDF dither) and moved `VolumeBoostAudioProcessor` to the final ExoPlayer `AudioProcessor` slot downstream of `echo`/`reverb`/`eightD` (replacing the separate `LimiterAudioProcessor` in `CrossfadeExoPlayerAdapter`), with 6 JVM DSP verification tests in `VolumeBoostAudioProcessorTest.kt`.
- **Phone Sovereign Glass, Manual-Build Update Check, Artist All Songs & Spotify >100 Import (`S24`, `S20`, `S17`)**: Exempted `LocalParentGlassBackdrop` child overlays from `MAX_FULL_OPTICS_SURFACES` slot accounting (`LiquidGlassContainer.kt`) so Phone `MiniPlayer` retains full AGSL cropped optics, and delegated capped `ownsBackdropLayer == false` surfaces (such as `HomeScreen`'s `CreateActions` `+`/Search pill) to `AcrylicScrimGlassEngine` (`ShaderProvider.android.kt`) instead of rendering transparent; removed the equal-`versionCode` `gitSha` tie-breaker in `UpdateResolver.compareAndReturn` so manual/dev builds at the same `versionCode` as the latest release report `UpToDate` while keeping `recalledShas` recalls active; added Play, Shuffle, Follow/Like, and Download All actions plus post-continuation release aggregation past 100 songs to `ArtistAllSongsScreen` / `ArtistAllSongsViewModel`; and updated `ExternalPlaylistScraper.scrapeSpotify` to paginate Tier 2 Web API whenever Tier 1 hits the 100-track embed ceiling (with Tier 1 fallback).

### Changed
- **Default-On Sovereign GPU Beta & Liquid Glass (`S01`, `S02`, `S24`)**: Changed `SovereignGraphicsBetaController` default state to `true` (`SovereignGraphicsBetaController.kt`, `App.kt`, `SettingScreen.kt`) and added a one-time `LIQUID_GLASS_DEFAULT_V1_KEY` seed in `StreamifyDefaultsInitializer` with matching `StartupThemeSnapshot` / `MainActivity` / `SettingsViewModel` / `MiniPlayer` / `FakeDataStoreManager` defaults while preserving explicit user toggles; updated `SovereignGraphicsBetaControllerTest`, `ColdStartGateTest`, and `StreamifyDefaultsInitializerTest`.
- **Sovereign GPU Engine — S24 v2 Cropped-Optics Architecture (Phases 1–4, `S24`)**: Replaced full-screen `clearLayer`/`frostedLayer` pyramid FBOs (`~1.25M px`) with single-FBO padded per-widget crops (`LiquidGlassContainer.kt`, `LiquidGlass.kt`, `ShaderProvider.android.kt`) + `sceneVersion` dirty-region caching + `LocalParentGlassBackdrop` shared TabBar capsule-to-blob backdrop (`LiquidGlassTabBar.android.kt`); upgraded `LiquidGlassCore.sksl` / `LiquidGlassSource.kt` to analytical `sdgRoundedBox`, zero-`pow()` directional Fresnel, `uPadPx` halo zeroing, and inline 4-tap rotated Kawase micro-blur (`uInlineBlurPx`); added `STANDARD_60_ON_HRR` 60-frame GPU cadence calibration (`TierGovernor.kt`) and `RUNTIME_SHADER_KAWASE` (`Tier3_EcoGlass`) in `ShaderTierLadder.kt` so 60 FPS-class GPUs on 120 Hz panels retain full liquid glass optics; enforced viewport culling and `MAX_FULL_OPTICS_SURFACES = 3` cap, added `isScrolled` gate on `sovereignBarBlurStyle` (`UIExt.kt`), and raised the AGSL GPU hang latch to `> 35 ms` (`SovereignEnvironmentMonitor.android.kt`).
- **CI — On-Demand `Manual Test Builds` Workflow (`S23`)**: Replaced `.github/workflows/nightly.yml` with `.github/workflows/manual-builds.yml` (`workflow_dispatch`-only, `contents: read`, zero GitHub Releases/tags) to build selected targets (`build_vivo`, `build_android`, `build_desktop_linux`, `build_desktop_windows`, `build_desktop_macos`, `release_mode`) directly into the workflow run's Artifacts tab, backed by backwards-compatible per-target inputs on `_ci-android.yml` and `_ci-desktop.yml`.
- **Sovereign GPU Engine — P90 Work-Time Governor, EGL14 Probe & AGSL Fault Latch (Phase 4, `S24`)**: Updated `TierGovernor.kt` with a 25-frame warmup shield, rolling P90 `workMs` windows (`90`-frame promotion, `2 × 60`-frame demotion, idle/LTPO frame filtering, max 2 promotions/session), asymmetric LTPO mode-peak hysteresis (`display.mode.refreshRate`), and direct `Tier4_Safe` clamping on Battery Saver; mapped `Tier3_Legacy` on `RUNTIME_SHADER`/`RENDER_EFFECT` to shared-`L1` `BLUR_RENDER_EFFECT` in `ShaderTierLadder.kt`; added async 1×1 `EGL14` `GL_RENDERER` probe and AGSL session fault latch in `ShaderProvider.android.kt` + `SovereignGraphicsRuntime.kt`; upgraded `SovereignEnvironmentMonitor.android.kt` with `DRAW + SYNC + COMMAND_ISSUE/GPU` metrics, 3-spike `> 25 ms` fault trigger, and 5 s `SovereignGPU` heartbeat logs; updated `ShaderTierLadderTest` and added `TierGovernorPhase4Test`.
- **Sovereign GPU Engine — 128×128 Now Playing Art Pre-Blur & Haze Decoupling (Phase 3, `S24`)**: Added `SovereignArtBlurCache` (pure-KMP `128×128` StackBlur with `1.18×` saturation, `0.12..0.72` luminance clamp, 6-entry LRU cache, and `SovereignGPU` hit/miss timing logs) + `argbPixelsToImageBitmap` across Android/JVM/iOS/WasmJs (`Bitmap.*.kt`), wired `450 ms` `Crossfade` rendering in `NowPlayingContentAppleMusic.kt` when Beta GPU is enabled, and added `isSovereignFrostedBlurAllowed()` (`PlatformBlur.kt`) so Haze bars in `UIExt.kt` stay frosted through `Tier3_Legacy` and only disable on `Tier4_Safe`, with unit tests in `SovereignArtBlurCacheTest`.
- **Sovereign GPU Engine — Universal 4-Corner SDF Shader & Tab-Bar Subpixel Motion (Phase 2, `S24`)**: Replaced circular UV math in `LiquidGlassCore.sksl` / `LiquidGlassSource.kt` with a unified pixel-space 4-corner `sdRoundedBox` SDF kernel (inward refraction, interior chromatic early-out, single-pass specular rim and press inner shadow, compliant with `AgslDialect`), updated `ShaderProvider.android.kt` and `ShaderProvider.skiko.kt` to extract `Outline.Rounded` corner radii and bind `uSize`/`uCornerRadii`/`uPressProgress`/`uRefractPx`, removed `blurScale = 2.0f` and moved the tab blob to `graphicsLayer { translationX }` on `GlassBackdropLevel.CLEAR` in `LiquidGlassTabBar.android.kt`, and updated `AgslDialectEquivalenceTest` and `KyantParityGoldenTest`.
- **Sovereign GPU Engine — Shared Downsampled Backdrop Pyramid (Phase 1, `S24`)**: Eliminated duplicate full-screen backdrop recording when `LocalSovereignGraphicsBeta` is enabled (`LiquidGlass.kt` skips Kyant's `.nativeBackdrop` on the beta path), added mount-time refcounted shared `L0` (0.5×) / `L1` (0.25×) `BlurEffect` pyramid layers on Android API 31+ with 60 Hz pacing on `>= 90 Hz` displays and coalesced `Choreographer` trailing-edge vsync flush (`SovereignPyramidPacer`), removed per-widget `RenderEffect.createBlurEffect` from `AgslRuntimeShaderEngine` and `RenderEffectBlurEngine` when consuming pre-blurred pyramid layers (`ShaderProvider.android.kt`), and added read-only `SovereignGPU` logcat diagnostics (`SovereignGpuLog`) with unit coverage in `SovereignBackdropPyramidTest`.

## [1.0.7] — 2026-12-03: HomeBrain Discovery, Sovereign GPU Engine, Sync v5, Spatial Navigation & Notifications

Streamify `v1.0.7` follows `v1.0.6` with on-device `HomeBrain` personalization, 3-layer adaptive policy learning, and Taste Calibration (`S16`), the `Sovereign GPU Engine` (`S24`), `Sync v5` Planes A–F (`S11`), the standalone `:streamify-navigation` and `:streamify-motion` KMP modules, `:streamify-notifications` (`S20`), the KMP `streamify-amazon-catalog` module, `SLYR` staged IR word-timing synthesis (`S14`), and PR-driven GitHub Release notes generation.

### Added
- **Listening Telemetry Spine Phase 3 — Two-Tier Sync v5 Plane B & `.backup` Archive Merge (`S01`, `S11`)**: Added `supabase/migrations/20261203020000_p3_wrapped_telemetry_plane_b.sql` (`playback_telemetry_v5` with 18-month rolling retention, RLS, and idempotent `sync_push_telemetry_v5`/`sync_pull_telemetry_v5` RPCs) and `TelemetrySyncCoordinator` (batched 50-event uploads over any network without Wi-Fi-only gating + sealed `YYYY-MM` rollup sync via `wrapped_snapshots`); updated `isExportableHomeBrainEntry` (`SegmentedBrainStore.kt`) and added `TelemetryBackupArchive` in `SettingsViewModel.android.kt` / `SettingsViewModel.jvm.kt` to merge `.backup` restores by `eventId` union, `max(metaTier)`, and `min(utcMs)` (covered by `TelemetryBackupAndSyncTest`).
- **Listening Telemetry Spine Phase 2 — Monthly Rollup Sealer & 3-Stage Enrichment Waterfall (`S01`, `S11`)**: Added `MonthlyRollupEngine` (`telemetry-rollup-YYYY-MM` sealing for closed months, `invalidateMonth()` for backdated syncs, utility/podcast quarantine, and `AnnualWrappedMetrics` computing day streaks, Q1–Q4 seasons, sing-along time, loop streaks, rewind favorites, Jam partner attribution, and new-artist discovery counts); added `supabase/migrations/20261203010000_p2_track_index_wrapped_enrichment.sql` (`release_year`, `genres`, `moods`, `language_tag`, `bpm`, `loudness_db`, `popularity_log_tier`, `content_type`, `meta_tier`), updated `scripts/enrich_catalog_queue.py` with `℗ YYYY` Topic-description release-year extraction, script language inference, utility/podcast classification, and popularity tiering, and wired `CatalogHydrationCoordinator` to upgrade `FrozenCatalogStore` monotonically (covered by `MonthlyRollupEngineTest` and `scripts/test_enrich_catalog_queue.py`).
- **Listening Telemetry Spine Phase 1 — Lossless Local Wrapped Capture (`S01`)**: Added `com.streamify.telemetry` (`TelemetryRecord` polymorphic NDJSON schema for `WrappedPlaybackEvent` and `WrappedInteractionEvent`, `MonthlyTelemetryLedger` over `BrainSegmentWriter` with two-tier `< 1.5s` scrub-pass filtering and bounce/mid-skip sidecar capture, `FrozenCatalogStore` for Stage-0 birth-time metadata freezing with monotonic `metaTier` upgrades, `FirstSeenIndex` seeded once from Room history, `PlaybackContextTracker` for `sourceSurface`/`isAutoplay`/directional-seeks/`ListenTogether` jam attribution, and `ListeningTelemetrySpine` wired into `PlaybackAnalyticsRecorder`, `SharedViewModel`, and app startup) without touching `core/` (covered by `TelemetrySpinePhase1Test`).
- **1:1 Rust Port of the Relay Server & Node `server/` Retirement (`S21`, ADR-017)**: Added `server-rs/` at the repo root — a tokio + axum + reqwest (rustls, no openssl-sys) relay server covering the full endpoint surface (PIN auth with constant-time compare and 10/60 s per-IP rate limiting, health/capabilities/tunnel with Cloudflare Tunnel support, InnerTube catalog with identical mappers, YTM ATV + LRCLIB lyrics, SSRF-guarded thumb proxy, the 4-layer stream data plane with 256 KiB sparse block cache, single-flight coalescer, priority admission, token-bucket pacing and throttle watchdog, DASH MPD, two-stage prefetch, jam room WebSocket sync, and content-addressed wasmJs bundle delivery with Merkle/Ed25519 verification and background GitHub-Releases updater). Uses `innertube-rs` 0.12.0 for the elite-audio resilient plane (Opus itag 251 via YTMUSIC `get_music_streaming_data`, AAC 140 fallback) with feature-gated `rustypipe-botguard` PO-token minting for x86_64 Linux; verified by running `server-rs/tests/contract/api-contract.test.js` against the Rust binary in `ci-server-rs.yml` (both `x86_64-unknown-linux-gnu` and `aarch64-linux-android`/Termux builds). Removed the legacy Node `server/` directory (`core/` is untouched).
- **HomeBrain Adaptive Policy Phase 3 — Bounded L1 Activation, SplitMix64 Exploration & Regret Watchdog (`S16`)**: Activated bounded L1 meta-learning (`PolicyAdaptationConfig.adaptationStrength = 0.50` after `coldStartMinSessions = 15`, `0.0` kill switch), wired resolved `EffectivePolicy` (`rankingWeights`, `fatiguePolicy`, `quickPicksShelf`, `memoryHorizonMix`) into `DefaultHomeBrain` / `ScoringKernel` / `ShelfComposer`, added deterministic `SplitMix64` exploration jitter (`[-0.15, +0.15]`) in `DefaultPolicyResolver`, and added the 7d-vs-30d self-healing regret watchdog (`50%` prior-damping shock) in `DefaultPolicyReducer`, with unit tests in `Phase3AdaptivePolicyAndWatchdogTest`.
- **HomeBrain Adaptive Policy Phase 2 — Continuous 4-Mode Session Modulation (`S16`)**: Added `SessionModeDistribution` (`focus`, `discovery`, `leanBack`, `surfing`, `0.65/0.35` EMA smoothing, confidence scaling) and activity-aware dynamic `effectiveHorizonMinutes` (`12–150m`) in `SessionContextAnalyzer`; wired compose-time `quickPicksShelf` modulation (`mmrLambda`, `maxPerArtist`, simplex-projected slot ratios) in `DefaultPolicyResolver` + `ShelfComposer` and L1 `>= 0.25` mode-shift inflection rescoring in `DefaultHomeBrain`, with unit tests in `Phase2SessionModulationTest`.
- **HomeBrain Adaptive Policy Phase 1 — Attribution, Dual-Basis Affinity & Shadow `LearnedUserPolicy` (`S16`)**: Added `AttributionToken` + `AttributionLedger` (`5m` impression-to-play join window), `4d`/`45d` dual-basis `trackPlayFastWeights`/`trackPlaySlowWeights` in `TasteReducer` (seeded from legacy weights on upgrade), `PolicyAdaptationConfig` (`adaptationStrength = 0.0` shadow default, `coldStartMinSessions = 15`), `LearnedUserPolicy` + `DefaultPolicyReducer` + `DefaultPolicyResolver` inside `PersistedTasteState`/`TasteSnapshot`, profile-scoped segment exportability (`taste__*`, `signals__*`) in `SegmentedBrainStore.isExportableHomeBrainEntry`, and unit tests in `Phase1PolicyAndAttributionTest` and `SegmentedBrainStoreTest`.
- **Supabase Trust-Boundary & v4/Plane A SQL Regression Coverage (`S22`, `S23`, #457)**: Added `supabase/sql/tests/04_trust_boundaries.sql` (revoked-device rejection in `sync_push_v5`/`stop_presence`, non-owner announcement isolation, authority-100 track protection, `k >= 3` shelf anonymity, `md5:` checksum prefix, and `user_daily_activity` ledger), backfilled v4 (`own_cursor`, per-op telemetry, `CURSOR_EXPIRED`) and Plane A (`mutation_id` idempotency) assertions in `03_sync_v5_rpc_tests.sql`, updated `supabase/sql/tests/README.md`, and wired full migration replay + `02`/`03`/`04` execution into `.github/workflows/ci.yml` (`supabase-rls`) and `.github/workflows/sync-governance-s23.yml`.
- **HomeBrain Hardening Phase C — Trust, Offline & Clock-Skew Guardrails (`S16`)**: Gated `ReasonTrace` psychological labels (`BecauseYouLooped`, `RestedFavorite`, `CurrentVibeMatch`, `LateNightCluster`) on `>= 35%` net-positive score dominance and live time-validity (`LateNightCluster` blocked outside `22..04`); added `HomeEvent.ConnectivityChanged(isOffline)` to demote unplayable cached remote tracks below local audio when offline; clamped `FatigueEngine` elapsed deltas against negative clock skew; and added `PlaybackBrainObserver.setPrivateSession(enabled)` to pause taste learning on demand.
- **HomeBrain Hardening Phase B — Fast Inflection Re-Score, Skip-Streak Split & Acoustic Math (`S16`)**: Added in-memory `DefaultHomeBrain.maybeRescoreOnInflection` over `lastHarvestedPool` (zero network/Room scans, respecting `K6` viewport locks), split `SessionContext` into `familiarSkipTemperature` (→ novelty/rested revival) vs. `discoverySkipTemperature` (→ comfort), normalized `CircadianProfile` `K = 3` acoustic clustering to `[0, 1]`, added a `0.5×` acoustic prior for unanalyzed remote discovery candidates in `ScoringKernel`, and trimmed redundant signed-in `K2` fan-out in `CandidateHarvester`.
- **HomeBrain Hardening Phase A — Signal Hygiene & Schema Lock (`S16`)**: Collapsed `engagedLyrics` (`>= 8s` dwell/scrub gated) and `exitReason: ExitReason` (`FINISHED`, `USER_SKIP`, `REPLACED_FROM_PAUSE`, `PLAYBACK_ERROR`) onto `Signal.Played`/`Signal.Skipped` with `SignalEnvelope.schemaVersion = 2`; removed noisy standalone `VolumeBoosted`/`PauseAbandoned`/`LyricsEngaged` signals; gated `PlaybackBrainObserver` against playback errors; moved `ShelfSkipped` out of `SignalLog` into `ExposureStorePort` (`ExposureKind.SHELF_SKIPPED` with 10-day decay); blocked `AUTOPLAY` `coPlayEdges` pollution; and added `BrainSegments.scoped` for `profileScopeKey` storage namespacing.
- **HomeBrain Phase 3 Framing, Dynamic Shelf Ranking & Shelf Telemetry (`S16`)**: Added `Reason.BecauseYouLooped`, `Reason.RestedFavorite`, `Reason.CurrentVibeMatch`, and `Reason.LateNightCluster` with localized `brain_reason_*` strings and `QuickPicksShelf.subtitleReason` framing in `HomeBrainShelves`; added `HomeEvent.ShelfSkipped` / `Signal.ShelfSkipped` (`HomeViewModel.onShelfSkipped`) and context-adaptive secondary shelf ordering in `ShelfComposer` over `(DayType, OutputRoute, SessionContext, shelfAffinityScores)` with unit tests in `Phase3ShelfRankingAndFramingTest`.
- **HomeBrain Phase 2 Dual-Horizon State, Multi-Modal Acoustics & Tri-Mode Fatigue (`S16`)**: Added `SessionContextAnalyzer` (`activeAnchorTracks`, `activeAcousticCentroid`, `skipStreakTemperature`, `obsessionProtectedTracks`, `utilityQuarantinedArtists`), `DayType` + `K=3` multi-modal `circadianAcousticClusters` in `CircadianProfile` / `ScoringKernel`, obsession-protected `FatigueEngine` + `restedRevivalBonus` (`30–180d`), and session-seeded `CandidateHarvester` (`fetchTrackRadio` + quarantined `fetchNewReleases`), with unit tests in `Phase2StateAndFatigueTest`.
- **HomeBrain Phase 1 Live Signals & Agency Enrichment (`S16`)**: Enriched `Signal.Played`/`Signal.Skipped` and `HomeEvent.PlayFinished`/`TrackSkipped` with `InitiationSource`, `OutputRoute`, `dayOfWeek` (via `PlatformBrainClock.localDayOfWeek()`), and `seekBackCount`; added `QueuePromoted`, `QueueEvicted`, `VolumeBoosted`, `LyricsEngaged`, and `PauseAbandoned` events/signals; updated `WeightEvaluator` with a configurable skip-latency curve (`0–4s` hard skip, `5–18s` intro skip, `60–74%` satisfied outro skip) and `InitiationSource` multipliers; wired capture hooks across `PlaybackBrainObserver`, `HomeViewModel`, `SharedViewModel`, and `NowPlayingBottomSheetViewModel` with unit tests in `Phase1LiveSignalsTest` and `PlaybackBrainObserverTest`.
- **Opt-In Volume Boost (100%–300%, OFF by default) (`S09`, #443)**: Added `volumeBoostEnabled` (`false`) and `volumeBoostPercent` (`100`) to `DataStoreManager` / `SettingsViewModel` / `SettingScreen` (under Audio), implemented `VolumeBoostAudioProcessor` (`tanh` soft-clipping limiter, bypassed at 100%) in `CrossfadeExoPlayerAdapter` on Android and `@volume_boost:lavfi=[volume=...,alimiter=limit=0.98]` in `MpvPlayer` on Desktop, and wired Android `PlayerEvent.UpdateVolume` + initial `player.volume` restoration in `MediaServiceHandlerImpl` (via `core.patch`).
- **Artist "All songs" Paginated Discography (`S05`, #445)**: Captured `ArtistSection.continuation` in `ArtistPage` / `ArtistParser` and added `YouTube.artistSongsContinuation` + `ArtistRepository.getArtistSongsContinuation` (via `core.patch`), added `ArtistAllSongsDestination`, `ArtistAllSongsViewModel` (with album/singles fallback when no continuation exists), `ArtistAllSongsScreen` (`LazyColumn` with `videoId` keys), and the **All songs** button in `ArtistScreen`.
- **Expressive Corner Flower Backdrop on Splash & Onboarding Auth (`S01`, #435)**: Restored/ported the shared theme-adaptive `ExpressiveCornerBackdrop` (`ExpressiveCornerBackdropTokens`, morphing `MaterialShapes.Cookie7Sided` ↔ `Cookie9Sided` in the top-right corner with a counter-rotating sweeping `outlineVariant` oval and opaque `background` mask) to `StreamifySplashScreen` (staying alive while `AuthState.Loading` blocks entrance) and `GoogleOnboardingAuthScreen` (edge-to-edge behind system bars, oscillating during active Google sign-in), derived from `MaterialTheme.colorScheme` + `LocalIsDarkTheme` and gated on `Lifecycle.State.RESUMED` and `MotionDurationScale`.
- **HomeBrain Signal Capture & Scoring Features (`S16`, #440)**: Added dwell/visibility fields on `HomeEvent.TrackImpression`, `Signal.Impressed`, and `ExposureRecord` (`impressionDwellMinMs = 2_000L`, `impressionDwellWeight = 0.15`), optional `shelfId`/`slotIndex` attribution on `HomeEvent.PlayFinished` and `Signal.Played`, symmetric `HomeEvent.PlaylistRemoved`/`Signal.PlaylistRemoved` (`playlistRemovedPenalty = -2.2`), `HomeEvent.GenreVetoed` (`-2.0` genre penalty), `albumWeights`/`albumScores` tracking, and `albumAffinity` (`0.35`) + `studioVersionFit` (`0.12`, penalizing `isLive`) scoring features in `ScoringKernel` with unit tests in `HomeBrainRefinementsTest`.
- **Signed Notifications & Governance (`:streamify-notifications`, S20, RFC-007, ADR-015, #426, #429)**: Added the standalone `streamify-modules/notifications/` KMP module with Ed25519 TUF-Lite manifest/notification verification, GitOps signing workflow (`notifications-gitops.yml`), `DataStoreNotificationStore`, Koin DI, Android/Desktop/iOS schedulers, explicit `PendingIntent` tap routing, diagnostics dialog, and owner publishing guides (`docs/announcement/README.md`, `docs/announcements/README.md`).
- **`streamify-amazon-catalog` KMP Module & Sidecar Integrations**: Ported `amazon-catalog-engine` to pure KMP (`streamify-modules/amazon-catalog/`), wired `ytm-atv` timed lyrics through the SLYR pipeline (`Settings` top provider option), added the lazy Amazon Track Credits sheet in `NowPlayingBottomSheet`, added Amazon Music playlist/album link import in `ExternalPlaylistScraper`, added zero-drift selective 1:1 Amazon album art upgrade in `SharedViewModel`, added `AmazonVideoIdSolver`, and removed the legacy JS `amazon-catalog-engine`.
- **`:streamify-motion` & Navigation Layer A (#427)**: Added the `streamify-modules/motion/` KMP module (`FelicityIndication`, `AnimatedIconSwap`, `SpringOverscroll`, `PlatformMotion`) and wired it across `App.kt`, `HomeScreen`, `LibraryScreen`, `AlbumScreen`, `PlaylistScreen`, `GridLibraryPlaylist`, and `RippleIconButton`.
- **Announcements Social Links & Pubkey Rotation**: Added Instagram and X social action buttons to announcement popups and rotated the Ed25519 announcement signing public key (`PinnedManifestSignatureVerifier`).
- **Architecture Diagrams**: Added architecture PNG diagrams under `docs/png-diagrams/`.
- **Search Intent Signals & Zero-Query Discovery (S16)**: Added `Signal.SearchIntent` and `HomeEvent.SearchResultSelected` (`searchIntentWeight = 0.65` in `SignalWeights`) to `:streamify-home-brain`, wired `HomeBrain` into `SearchViewModel` / `SearchScreen` to record track, artist, and mood/genre selections, reordered zero-query `MoodSection` browse tiles by `TasteCore.scoreGenre` (`rankMoodSectionsByTaste`), surfaced veto-filtered `suggestedArtists` from `HomeBrain.feed` on the empty Search screen, and added `TasteCoreGraphTest.searchIntentBoostsArtistAndGenreAffinityWithoutOverpoweringLikes` and `SearchTasteRankingTest`.
- **Governor Telemetry, Environment Signals & Hardening (S24, ADR-013)**: Wired beta-only `SovereignGraphicsRuntime` frame/thermal/LPM/refresh hooks (`recordFrame`, `reportThermalStatus`, `reportLowPowerMode`, `reportDisplayRefreshRate`, reactive `tierFlow`) and extended `SovereignGraphicsDiagnostics` (`thermalStatus`, dynamic budgets, `p50`/`p90`/`p99` frame times); attached zero-idle `Modifier.sovereignFrameTiming` (`drawWithContent` draw-duration probe in `App.kt`) and `BindSovereignGraphicsEnvironment` (Android API 29+ thermal listener, LPM broadcast receiver, `DisplayManager` refresh listener outside `streamify-graphics` to preserve Job 2 API-27 checks, plus Desktop refresh sync without `DesktopFrameGovernor` conflict); surfaced live thermal + P99 in Settings diagnostics; hardened per-surface Skiko/Android shader & `FftDataTexture` caches, on-demand `withInfiniteAnimationFrameNanos` backdrop capture, center-invariant crop offsets, and Apple Music Tier 3/4 gradient fallback.
- **GPU Data-Texture Visualizer Lane (S24, ADR-013)**: Added `Modifier.streamifyGpuVisualizer(...)` (`VisualizerStyle`, zero-allocation `FftDataTexture` staging/resampling, `VisualizerEffect`, `EffectUniformSlot.DataTexture`, and `Modifier.streamifyEffect`) and `Modifier.sovereignAudioVisualizer(...)` for Tier 1/2 opt-in spectrum visualizers (keeping `Modifier.streamifyVisualizer` explicitly CPU-only, `SireenBrandingBadge`'s 3-bar transparent `Canvas` icon, `rememberGlassLuminance`, and S08 DSP on CPU).
- **Effects Beta Gating & `AmbientGlowEffect` (S24, ADR-013)**: Added `AmbientGlowEffect` (`AmbientGlow.sksl` / `AmbientGlowSource.kt`) to `GraphicsEffectRegistry` and wired it via `Modifier.streamifyEffect` in `NowPlayingContentAppleMusic` when `LocalSovereignGraphicsBeta` is `true` (with `fallbackColor`); added `SovereignGraphicsRuntime.currentTier()`, `allowsBlurEffects()`, and `isTier4Safe()`; added `Modifier.sovereignBlur`, `Modifier.sovereignShadow`, `isSovereignBlurAllowed()`, and `sovereignBarBlurStyle` / `ultraThinBarStyle` fallback parity across lyrics, player blur, SoundCloud `BlurEffect`, `drawBackdropCustomShape`, and the `LiquidGlassTabBar` frosted blob (off path unchanged).
- **Glass Primitive Beta Routing & Backdrop Bridge (S24, ADR-013)**: Routed `Modifier.liquidGlass` and `Modifier.drawInteractiveGlass` through `Modifier.streamifyGlass(request, interaction)` strictly when `LocalSovereignGraphicsBeta` is `true` (keeping Kyant `drawBackdrop` byte-identical when off); added the beta-gated `PlatformBackdrop` (`LayerBackdrop`) → `GraphicsLayer` / `rememberGlassBackdrop` bridge (`SovereignBackdropRegistry`, skipping CPU readback on Android), additive `GlassRenderRequest` fields (`minScrim`, `maxScrim`, `blurScale`, `sourceOffset`), and sub-region UV/offset cropping in `SkikoOffscreenGlassPass` and fixed-function/Android draw composites.
- **Graphics Beta Toggle & Diagnostics (S24, S01, S02, ADR-013)**: Added `SovereignGraphicsBetaController` (`sovereign_graphics_beta` persisted via `DataStoreManager.getString`/`putString`, default off, plus `RemoteGreetingManager.sovereign_graphics_beta_killed` remote kill-switch), `LocalSovereignGraphicsBeta` in `AppTheme`, `SovereignGraphicsRuntime` (`diagnostics()`, `resetEngineCache()`), `GraphicsTelemetry` DI binding in `streamifyGraphicsModule`, and the Settings → Appearance beta toggle with live `RenderTier`/fallback diagnostics readout (shared across Android, Vivo, Desktop, iOS, and Web).
- **Graphics (S24)**: Pluggable `SovereignGraphicsEngine.applyEffect` + `Modifier.streamifyEffect(...)` draw-phase facade with lazy per-tier `RuntimeShader` (Android API 33+) and `RuntimeEffect` (Skiko) program caching, `minTier` gating, and Tier-4 `fallbackColor` degradation for any registered `GraphicsEffect`.
- **Agent Skills**: Added project-native `.claude/skills/sovereign-graphics/SKILL.md` and `.claude/skills/kmp-spatial-navigation/SKILL.md`.
- **Graphics (S24)**: Kyant optical parity for the Sovereign GPU Engine — `LiquidGlassCore.sksl` now implements the five pillars of the `io.github.kyant0:backdrop` catalog look: directional 45° specular rim (`L = normalize(float2(-1, -1))`, cosine falloff, subtle ambient rim opposite), luminance-preserving 1.5× vibrancy before the tint mix, edge-only curvature (flat core keeps typography crisp), the adaptive "đục đen" luminance scrim (`lerp(0.12, 0.50, clamp((luminance - 0.3) / 0.5))`), and the fluid press interaction.
- **Graphics (S24)**: three new shader uniforms (`vibrancy`, `darkenAmount`, `specularIntensity`) bound from the frozen token layer by both platform adapters; `GlassRenderRequest` carries a draw-phase `luminance` lambda and `scrimColor`.
- **Graphics (S24)**: `Modifier.streamifyInteractiveGlass` — spring-animated press swell (1.12×, damping 0.5 / stiffness 300) plus a pointer-tracking radial white glow (`BlendMode.Plus`, alpha 0.18), driven by the ported observe-only `GlassInteraction` recogniser.
- **Graphics (S24)**: Tier 3 (Vivo 1712 / API 26-30) preserves the premium look with dual-stop hardware linear-gradient rim (lit top-left / ambient bottom-right) and the identical adaptive scrim floor — zero shader classes.
- **Graphics (S24)**: `KyantParityGoldenTest` — headless Skia side-by-side golden renders (light / dark / saturated backdrops) with an independent Kyant reference model and an MSE parity gate (< 5e-4); CI dumps the comparison triptychs as artifacts (`STREAMIFY_GOLDEN_DUMP=1`) and committed twins live in `docs/gpu/parity/`.
- **HomeBrain Backup Export & Auto-Alignment on Restore (S16)**: Added `RoomBrainBootstrapMiner` (paginated `PlaybackEventEntity` history across local + synced plays, legacy `SongEntity.totalPlayTime` backfill, 400-ID chunked Room batch lookups, and balanced 500-like / 300-round-robin-playlist / 1,200-play allocation within the 2,000-signal log ceiling) shared by `DataStoreSignalLogAdapter` and `SegmentedSignalLogAdapter`; wired Android and Desktop `.backup` export/restore (`SettingsViewModel.android.kt`, `SettingsViewModel.jvm.kt`) to flush `ExposureStorePort`, safely archive/restore exportable `home-brain/` segments (`signals`, `exposures`, `taste`) with Zip-Slip path guards, and invoke `prepareHomeBrainAfterBackupRestore` before process restart so legacy/DB-only backups wipe stale local segments and trigger fresh Room re-alignment (`BrainSegments.RESTORE_PENDING`) bypassing stale DataStore blobs; added `RoomBrainBootstrapMinerTest` and backup-restore alignment tests in `SegmentedBrainStoreTest`.
- **S16 HomeBrain Hardening Pass — Fast Local Persistence, Canonical Artist Identity & Logged-Out Funnel (S16)**: Replaced monolithic DataStore JSON rewrites with a segmented append-log + compacted-snapshot store (`SegmentedBrainStore.kt` over `BrainSegmentWriter`: directory files on Android/JVM, Foundation files on iOS, `localStorage` on wasmJs; snapshot recompaction at most once per 200 appends) with one-time legacy DataStore migration, batched `ExposureStorePort` impression writes behind a 2s debounce / 64-record threshold / lifecycle-stop `flush()`, and made `RoomLibraryAdapter.audioFeatures` serve from a 512-entry in-memory LRU with 16-way parallel Room fetches (killing the up-to-120 sequential `getNewFormat` waits in Phase 0/1); added canonical artist normalization (`- Topic`/featured/casing stripping) bridging `ArtistId` + normalized names across `ResolveAndVetoKernel` hard vetoes, `ScoringKernel` affinity/anchor fallback (`ArtistIdentityIndex`), `FatigueEngine` artist cooldown, and `ShelfComposer` `maxPerArtist`/carousel dedup, with `nm:` pseudo-ids recorded on artist-veto exposures; widened the logged-out candidate funnel with `CatalogPort.fetchNewReleases` (personalized `getNewRelease()` filtered to known/related/anchor artists by id or normalized name) and `fetchMixTracks` (mood/genre browse tracks via `getGenreData`/`getMoodData`) feeding a new `NewReleasesShelf` ("New releases for you") and FRESHNESS/DISCOVERY pools; and rebalanced FAMILIAR stacking with sub-linear saturation (`familiarStackCap = 1.6`) plus a `freshArtistDiscovery` boost for unplayed tracks from high-affinity artists, verified by a 14-day multi-refresh replay simulation test.
- **On-Device HomeBrain Personalization & Taste Calibration (S16)**: Added the pure-KMP `:streamify-home-brain` module (`streamify-modules/home-brain/`) implementing `TasteCore` (append-only immutable `SignalLog`, volume-shrunk calibration anchors, integer-interned degree-normalized tripartite + co-play graph, circadian buckets, and acoustic profiles) and `HomeOrchestrator` (`K1..K6` pipeline with Phase 0 `LOCAL_READY` + 12h `CandidateCachePort`, Phase 1 `HYDRATED`, 3-part `FatigueEngine`, largest-remainder `SlotRule` + MMR shelf composition, `ViewportLockMerger`, and logged-in YTM respect); wired read-only `core/` & DataStore adapters, `PlaybackBrainObserver` (preserving track `genres` + `sourceOrigin` and playlist-add signals), and `homeBrainModule` across Android/Desktop/iOS/WasmJS; added the one-time Spotify-style `TasteCalibrationScreen` (`TasteCalibrationDestination`, 5+ artists with related-artist chaining & live search, 5+ genres), unified Home shelves with debounced `Modifier.trackImpression` and staged refresh promotion, neutral-centered `acousticFit` scoring, `NotInterestedTrack` / `NotInterestedArtist` veto actions in `NowPlayingBottomSheet`, and `UnvetoTrack` / `UnvetoArtist` restore management in Settings (`ADR-014`).
- **`:streamify-navigation` KMP Module & App Adoption (S01–S05, S24, RFC-006, ADR-012, #355)**: Added the standalone `streamify-modules/navigation/` (`:streamify-navigation`, `com.streamify.navigation`) KMP library with `MotionKind`, `ChromePolicy`, `ScreenPolicy`, `PolicyResolver`/`policyResolverOf`, pair-based `MotionResolver` (Felicity 500 ms `DecelerateInterpolator(3f)` curve, 25% `SharedAxisX` drift, mirrored pop axis), `NavigationCapability`, `StreamifyNavHost` (stable `NavGraphBuilder` identity), `rememberChromePolicy`, `StreamifySharedTransitionLayout`, `streamifyComposable`, `HeroKey`/`Modifier.sharedHero`, and `PlatformPredictiveBackHandler`/`settlePredictiveRelease`; migrated `App.kt`, all 5 navigation graphs, `AppScreenPolicies` (28 destinations), `NowPlayingScreen`, `NowPlayingContentSoundCloud`, and `SearchScreen` onto `:streamify-navigation` without feature flags or imperative bar-visibility callbacks, and added `MotionAndPolicyTest` and `AppScreenPoliciesTest`.
- **SLYR Staged IR Word-Timing Synthesis & Richsync UI Wiring (S14)**: Implemented `TimingProvenance`, `SynthesisConfig`, `GraphemeTokenizer` (lossless UAX #29 subset + CJK/Kana/Hangul), `LrcParser` (with provenance-gated ELRC export), `TrackCadenceEstimator`, `SlyrWordTimingSynthesizer`, and `SlyrBytecodeCompiler` (`SYNTHESIS_ALGO_VERSION`) in `streamify-modules/lyrics-slyr`, plus `LyricsUiMapper` and provenance-aware sweep feathering in `LyricsView` for `LINE_SYNCED` sheets without modifying `RICH_SYNCED` sheets.
- **Authenticated 1:1 Targeted Announcements (S20, S22)**: Deployed `supabase/migrations/20261202000000_s20_user_announcements.sql` (`public.user_announcements` with `FORCE ROW LEVEL SECURITY` and `public.get_targeted_announcements()` RPC) and added `SupabaseAnnouncementSource` wired into `AnnouncementEngine`, preserving `RemoteAnnouncementSource`'s Ed25519 `popupModalEnabled`, `revokedIds` kill-switch, and `DeepLinkAllowlist` enforcement.
- **Client-Side Profile-Targeted Announcements (S20)**: Extended `Targeting` (`AnnouncementModels.kt`), `TargetingEvaluator`, `AnnouncementEngine`, and `HomeScreen` with `UserProfileContext` (hydrated from `SupabaseClient.currentUser`) supporting engagement thresholds (`minPlays`, `maxPlays`, `minListeningHours`), `favoriteGenres`, account age/dormancy, `channels`, `requireAuthenticated`/`requireAdmin`, privacy-preserving `targetUserHashes` (`SHA-256("<announcementId>:<userId>")` via pure-Kotlin `Sha256`), deterministic `rolloutPercent`, and local copy interpolation (`{{display_name}}`, `{{favorite_genre}}`, `{{total_plays}}`, `{{listening_hours}}`, `{{top_track}}`).
- **Sync v5 Plane F — Companion Read-Models, Admin Analytics & Peer-Sync Bridge (S11, S22)**: Deployed `20261201000500_v5_plane_f_companions_and_shelves.sql` (`user_handoff_queue_snapshot`, `update_active_session_v5`, `fetch_active_session_v5`, `is_admin()`-gated `get_admin_*`, $k$-anonymous `mv_shelf_community_hits` / `mv_shelf_hourly_community_tracks`, `get_hybrid_home_shelves`, and `pg_cron` refresh jobs); added `PlaneFCompanionClient` and `DefaultPeerSyncBridge`.
- **Sync v5 Plane E — Client Engine Decomposition & Governance (S11, S23)**: Added `SyncCoordinator` / `StreamifySyncCoordinator` (plane-isolated concurrency), `SettingsSyncObserver` (value-keyed echo suppression), `CoreSyncBridge`, `syncV5Module` (Koin DI), and automated Plane A–D KMP RPC parity gate in `.github/workflows/sync-governance-s23.yml`.
- **Sync v5 Plane D — Authoritative Catalog & Metadata Hydration (S11, S21, S22)**: Deployed `20261201000400_v5_plane_d_catalog_and_hydration.sql` (`artist_index`, `album_index`, trust-tiered `track_index`, `catalog_enrichment_queue`, `get_tracks_batch`, `ingest_track_hints`, S21 worker RPCs, hint-only `tg_tracks_view_upsert` shim, `sync_pull_v5` catalog sidecar, `tg_plane_d_seed_track`, and `fetch_listening_history` catalog join); added `PlaneDCatalogClient` and `CatalogHydrationCoordinator`.
- **Sync v5 Plane C — Real-Time Presence, Device Fleet & Active Users (S11, S22)**: Deployed `20261201000300_v5_plane_c_presence_and_fleet.sql` (TTL-leased `user_presence`, `v_live_presence`, `user_playback_handoff`, `user_devices` platform backfill + revocation guard, `user_daily_activity`, `service_role`-locked `admin_fleet_overview` / `admin_active_users_overview`, 2-minute throttled `_plane_c_touch_activity`, all 6 Plane C RPCs, legacy `heartbeat_presence` bridge, and `pg_cron` maintenance); added `PlaneCPresenceClient`, `DeviceSessionRegistrar`, `PresenceLeaseClient`, and `SessionSecurityGuard`.
- **Sync v5 Plane B — Append-Only Event Ingestion, Search & Wrapped (S11, S19, S22)**: Deployed `20261201000200_v5_plane_b_events_and_wrapped.sql` (monthly partitioned `user_listening_history`, `playback_session_checkpoints`, `user_listening_daily`, `user_search_state` + `(user_id, query_norm)` `user_search_history`, `user_wrapped_snapshots`, `v_user_listening_daily`/`v_user_graph_summary` compatibility views, daily `pg_cron` `maintain_plane_b_partitions`, all 9 client RPCs, and v4 `sync_push` shim routing with zero changelog pollution); added `PlaneBEventClient`, wired `SupabaseWrappedSync`, and added `PlaybackEventPipeline`, `SearchHistoryCoordinator`, and `WrappedSyncCoordinator`.
- **Sync v5 Plane A — Authoritative Library & Playlist State (S11, S22, S23)**: Deployed `20261201000000_v5_plane_a_expand_and_backfill.sql` and `20261201000100_v5_plane_a_rpcs_and_shim.sql` (`sync_push_v5`, `sync_pull_v5`, `sync_bootstrap_v5`, `sync_gc_v5`, Base-62 `sort_key` on `playlist_tracks`, HLC backfill, trigger removal, single-policy `FORCE ROW LEVEL SECURITY`, and v4 shims); added `docs/contracts/sync-contract-v5.json`, `ADR-011`, S23 CI gates, and KMP v5 transport/client modules (`SupabaseRpcExecutor`, `PlaneAStateSyncClient`, `LongAsStringSerializer`, `FractionalIndex`, reflection-free `SyncWriteGuard`, `SyncV5Store`, `DefaultSyncSessionLifecycle`, `PlaneAStateSyncCoordinator`, `SyncOutboxProcessor`, `DeltaReplicator`, `BootstrapCoordinator`).

### Changed
- **Default-On Sovereign GPU Beta & Liquid Glass (`S01`, `S02`, `S24`)**: Changed `SovereignGraphicsBetaController` default state to `true` (`SovereignGraphicsBetaController.kt`, `App.kt`, `SettingScreen.kt`) and added a one-time `LIQUID_GLASS_DEFAULT_V1_KEY` seed in `StreamifyDefaultsInitializer` with matching `StartupThemeSnapshot` / `MainActivity` / `SettingsViewModel` / `MiniPlayer` / `FakeDataStoreManager` defaults while preserving explicit user toggles; updated `SovereignGraphicsBetaControllerTest`, `ColdStartGateTest`, and `StreamifyDefaultsInitializerTest`.
- **Archive & Remove `legacy/` Tree (`S23`)**: Archived `legacy/` (`app`, `desktop`, `front-end-web`, `shared`) as `legacy-archive.zip` on release `v1.0.2-beta` and removed `legacy/`, its commented-out `settings.gradle.kts` block, and its `README.md` table entry.
- **Remove Unused `:streamify-jam` Module (`S15`)**: Removed `streamify-modules/jam/` (`StreamifyJamCoordinator`, `BlendGenerator`, `JamModule`) and its Gradle/Koin wiring from `settings.gradle.kts`, `composeApp/build.gradle.kts`, `MainViewController.kt`, and `AdminDashboardScreen.kt` (`AdminJamRoomsTab` no-op `Join` button); updated `SimpMusicApplication.kt` and `DesktopApp.kt` to load `mediaHalModule`, `slyrModule`, and `supabaseModule` directly. Listen Together (`core/service/listenTogether/`) is unaffected.
- **Splash Entrance Duration & Adaptive Brand Lockup (`S01`)**: Increased `ExpressiveCornerBackdropTokens.ENTRANCE_DURATION_MS` to `2000 ms`, scaled `StreamifySplashScreen` wordmark (`34.sp` on phones, `42.sp` on wide screens) and logo (`92.dp` / `104.dp`) responsively via `BoxWithConstraints`, and styled `"Sireen"` in `SireenBrandingBadge` with `FontFamily.Cursive` + `FontStyle.Italic` at `12.5.sp` (`11.sp` in compact mode) with single-line overflow protection.
- **PR-Driven Release Notes Generator (S23)**: Updated `scripts/generate_release_notes.py` and `.github/workflows/release.yml` to generate clean `## New`, `## Improved`, and `## Fixed` single-line summaries with direct PR links from merged PRs between tags, followed by `## What's Changed`, `**Full Changelog**`, and platform downloads.
- **Home Quick Picks Continuation Pages**: Updated `HomeViewModel` / `HomeScreen` to eagerly fetch continuation pages for Quick picks and pin shelves by exact title.
- **Docs / Graphics (S24)**: Renumbered the Sovereign GPU Engine ADR from duplicate `ADR-010` to `ADR-012` (`docs/adr/ADR-012-sovereign-gpu-engine.md`) to resolve the collision with `ADR-010-kmp-spatial-navigation-architecture.md`, and updated S24/ADR index links and verification pins.
- **Taste Calibration Floating Stage & Swimlanes (S16)**: Upgraded `TasteCalibrationScreen` and `CalibrationComponents` to a full-bleed "content bleeds, controls float" layout with a scrollable hero header, translucent Liquid Glass search pill and detached `ArtistStack` floating mix dock (with expandable artist review tray), alternating-column staggered honeycomb artist circles with neutral hairline rims and spotlighted related-artist additions, horizontally scrolling staggered genre swimlanes (`buildGenreSwimlanes`) with category filter pills (`GenreCategoryFilterBar`), smooth `AmbientThemeGlow` tint transitions, and unit/ViewModel tests (`TasteCalibrationSelectionTest`, `TasteCalibrationViewModelTest`).
- **Taste Calibration Material 3 Elevation (S16, #403)**: Wrapped first-run calibration in `ForceDarkContent` in `App.kt` alongside `HomeScreenGraph`, stripped hardcoded hex/font-size overrides from `CalibrationTokens.kt` to use `MaterialTheme.colorScheme` and `typo()`, replaced the 5.2s infinite backdrop animation with `AmbientThemeGlow` driven by selected artist artwork palettes and sibling `liquidGlass` chrome, switched artist grids to `GridCells.Adaptive(88.dp)` (`320dp`-safe) with `animateItem()` chaining + `0.96f` press scale, grouped Step 2 genres by category, added a live `ArtistStack` header strip and `LocalHapticFeedback`, moved copy to `values/strings.xml` + `<plurals>` (other locales fall back to English), enforced `>= 48.dp` accessibility targets / semantic roles / assertive error banner / `imePadding()`, and added `TasteCalibrationPreviews.kt`.

### Fixed
- **Liquid Glass `MiniPlayer` Black Patch & Tier 2/3 Folded Tab Shift (`S24`, `S01`)**: Replaced the one-shot `remember` full-optics slot latch in `LiquidGlassContainer.kt` with `DisposableEffect` + `opticsSlotTick` retry (`LiquidGlass.kt`) so returning from Settings during `AnimatedVisibility`'s exit overlap re-acquires freed slots instead of staying stuck on `AcrylicScrimGlassEngine`; aligned `MiniPlayer`'s `liquidGlass` shape to `CircleShape` (`MiniPlayer.kt`); added `shouldCaptureDedicatedCrop` + `readFlushTick()` in `LiquidGlassContainer.kt` so Tier 2/3 fold morphs never skip size/position updates; and subtracted `padPx` in `acrylicBackdropTranslateOffset` (`AcrylicScrimGlassEngine.kt`) when `ownsBackdropLayer == true`, with unit tests in `SovereignBackdropPyramidTest` and `AcrylicScrimGlassEngineTest`.
- **Android Resumable Updater, Cold-Start Permission Prompts & 2-APK Release Staging (`S20`, `S23`)**: Switched `PlatformUpdater.android.kt` from Ktor `CIO` to `OkHttp` (`ktor-client-okhttp`) with `HttpTimeout.INFINITE_TIMEOUT_MS` `requestTimeoutMillis`, immediate `UpdateDownloadState.Downloading` emission on retry, and `isDownloadComplete` stream-length checks so truncated streams preserve `.part` files; updated `StreamifyUpdateDialog` to display `state.message` and offer an `"Open in browser"` fallback on errors; removed `"Do not show again"` from `App.kt`'s startup notification and unknown-sources install-permission dialogs so they re-prompt on every cold start until granted; and updated `_ci-android.yml` and `generate_release_notes.py` to publish only `Streamify-v<tag>.apk` and `Streamify-vivo-v<tag>.apk`.
- **Analytics Recording, Reactivity, Math & Visual Accuracy (`S01`)**: Replaced fragile `onMediaItemTransition`-only tracking with a minimal `PlaybackTelemetryBridge` seam (`core.patch`) driving `PlaybackAnalyticsRecorder` (3-state `loadedTrack`/`activeSession` FSM so ended-track replays record cleanly, seek-immune monotonic active time, `STATE_ENDED` & `duration <= 0` support, keyed multi-entry crash WAL with sequential commit channel + bounded retries, and 30-min idle expiry rather than 15s pause-commits) and `AnalyticsInvalidationBus` (`PLAYBACK_RECORDED` → `syncDelta()`, `CATALOG_HYDRATED` → metadata-only refresh, `SYNC_APPLIED`/`HISTORY_DELETED`/`FULL_RESET` → `reset()`); added watermark-indexed `AnalyticsEventLedger` (zero `DatabaseDao.kt` diff, half-open `[start, end)` slicing) + `StreamifyAnalyticsEngine` (reconciled 7d/30d/90d/year + custom `showRange()` buckets, dense-vector consistency accounting for silent days, 1-decimal avg/day, zero-drop top lists with 3-tier artist fallback + Plane D hydration); refactored `AnalyticsViewModel` onto a single stale-while-revalidate `flatMapLatest` pipeline; fixed `DateRangeSection` measured-width label contrast (`rememberTextMeasurer()`), `MusicRatioChart` `log1p` scaling + density ratios, `ListeningClockChart` 24h cardinal labels/ticks, and `ListeningReceipt` reconciled listening totals (covered by `PlaybackAnalyticsRecorderTest`, `StreamifyAnalyticsEngineTest`, and `AnalyticsViewModelSilentRefreshTest`).
- **Navigation Audit Review Follow-Up (`S25`, #468)**: Provided `LocalStreamifyNavigator` above `App.kt`'s `Scaffold` (reused by `AppNavigationGraph`) and passed `navigator` + `seedStore` to `App.kt`'s `navigateTopLevelTab(HomeDestination)` calls; enforced `Lifecycle.State.RESUMED` and `fallbackTapGate` in `navigateGuarded` fallback (reset by `navigateTopLevelTab`); backed `NavigationSeedStore.pendingHeroKey`/`pendingHeroEntryId` with Compose `mutableStateOf`; serialized `ArtworkPaletteCache.getOrExtract` `touch`/`put` under `extractMutex`; wired `NavigationSeedStore.touch(...)` in `AlbumScreen`, `PlaylistScreen`, and `MoodScreen` `LaunchedEffect`s and `DestinationSeed.entityId` in `SeededDetailLoadingSkeleton`; and added behavioral LRU/fallback-gate unit tests and regression assertions (`NavigationSeedStoreTest`, `ArtworkPaletteCacheTest`, `StreamifyNavigatorTest`, `NavigationRegressionTest`).
- **Navigation Audit Fix Phase 4 — ADR-018 & Documentation Alignment (`S25`, #468)**: Added `docs/adr/ADR-018-spatial-navigation-polish.md` amending `ADR-016` for `DepthPush`, `HeroExpand`, `StreamifyNavigator`, `NavigationSeedStore`, `ChromePolicy.showRailOnExpanded`, and `ArtworkPaletteCache`; synced `streamify-modules/navigation/README.md`, `AppScreenPolicies.kt` KDoc (`30` destinations), and `docs/systems/S25-navigation-module.md` (including accurate non-Android `LocalFallbackBackHandler` and `spring(0.95f, 380f)` `settlePredictiveRelease` contracts).
- **Navigation Audit Fix Phase 3 — Capability Gating, Hero Key Deduplication, Circular Seeds, Blur Caching & Scrub Safety (`S25`, #468)**: Wired `NavigationCapability.heroesAllowed(reduceMotion, isTier4SoftwareRasterizer())` into `AppNavigationGraph`'s `StreamifySharedTransitionLayout` (`B11`); prevented duplicate `sharedHero` keys during `Crossfade` in `AlbumScreen` and `PlaylistScreen` by detaching `SeededDetailLoadingSkeleton`'s `sharedHero` on `Success` (`B12`); honored `DestinationSeed.isCircularArtwork` with `CircleShape` in `SeededDetailLoadingSkeleton` (`B13`); remembered `HazeBlurStyle` in `sovereignBarBlurStyle` (`B14`); and guarded `NowPlayingScreen` predictive-back `snapTo` emissions against `settlePredictiveRelease` cancellation (`B17`, covered by `NavigationRegressionTest`).
- **Navigation Audit Fix Phase 2 — Cache Purity, Motion Contract, NavHost Hygiene & Draw-Phase Stagger (`S25`, #468)**: Made `NavigationSeedStore.peek` (`B6`) and `ArtworkPaletteCache.peek` (`B15`) pure reads with explicit `touch()` recency refresh and `Mutex`-guarded `getOrExtract`; removed dead `SHARED_AXIS_*` constants and `scaleOut` import in `MotionResolver`, updated `MotionKind` KDoc, and resolved actual per-kind durations into `NavEntranceInfo.durationMillis` with `MotionKind.None` gating in `shouldAnimateEntrance` (`B7`, `B8`); wired `NavEntranceRegistry.evict` on dispose (`B9`), unconditional `remember` + `stage()`/`commitStaged()` via `SideEffect` (`B10`); and moved `staggeredEnter` `progress.value` reads into `graphicsLayer {}` (covered by `MotionAndPolicyTest`, `EntranceTest`, `NavigationSeedStoreTest`, `ArtworkPaletteCacheTest`, and `NavigationRegressionTest`).
- **Navigation Audit Fix Phase 1 — Routing, Tab Switching & Hero Lifecycle (`S25`, #468)**: Updated `NavController.navigateGuarded` to return `Boolean` and set `pendingHero` on fallback (`B1`); updated `NavController.navigateTopLevelTab` to clear `pendingHero` and reset `NavigationTapGate` via `StreamifyNavigator.prepareForTopLevelTabSwitch()` (`B2`); replaced raw `navController.navigate(screen.destination)` in same-tab fallbacks across `AppBottomNavigationBar`, `LiquidGlassAppBottomNavigationBar`, and `DesktopSidebar` with `navigateTopLevelTab(...)` (`B3`); preserved `pendingHero` across `StreamifyNavigator.popBack()` / `navigateUp()` and wired `StreamifyNavHost` to bind `pendingHeroEntryId` and clear it only once `visibleEntries` settles away from the hero entry, using `LocalNavigationSeedStore.current` (`B4`, `B5`); and routed back buttons in `MoodScreen`, `AlbumScreen`, and `PlaylistScreen` through `LocalStreamifyNavigator.current?.popBack()` (covered by `StreamifyNavigatorTest`, `NavigationSeedStoreTest`, and `NavigationRegressionTest`).
- **Spatial Navigation Phase 3 — `HeroExpand` Shared Elements & `hazeBlur` Transition Gate (`S25`)**: Added `pendingHeroKey` tracking to `NavigationSeedStore` / `StreamifyNavigator` and `hasActiveHero` to `MotionSpec` / `MotionResolver.resolve` / `StreamifyNavHost` so `MotionKind.SharedAxisZ` runs `HeroExpand` (`200 ms` enter / `240 ms` exit fade with zero parent scale) when a hero anchor is active and downgrades to opaque `DepthPush` on deep-link/no-hero entries; wired surface-scoped `Modifier.sharedHero(...)` and `placeholderMemoryCacheKey(...)` across `HomeItemContentPlaylist`, `HomeBrainShelves`, `HomeScreen`, `SeededDetailLoadingSkeleton`, `AlbumScreen`, and `PlaylistScreen`; and gated `sovereignBarBlurStyle(..., allowBlur = ...)` in `UIExt.kt`, `AlbumScreen`, and `PlaylistScreen` until post-transition scroll (covered by `MotionAndPolicyTest`, `NavigationSeedStoreTest`, and `NavigationRegressionTest`).
- **Spatial Navigation Phase 2 — Frame-0 Seeded Shells & Unified Chrome (`S25`)**: Added `DestinationSeed` and 16-entry LRU `NavigationSeedStore` (`LocalNavigationSeedStore`) populated via `StreamifyNavigator` / `navigateGuarded` from `HomeScreen`, `HomeBrainShelves`, and `AdapterItems`; added `ChromePolicy.showRailOnExpanded` so `AppScreenPolicies` collapses the phone bottom bar on `detailScreen` drill-downs while keeping `MiniPlayer` docked smoothly above `navigationBarsPadding()` and preserving the tablet/desktop rail in `App.kt`; and replaced bare `CenterLoadingBox` spinners in `AlbumScreen`, `PlaylistScreen`, and `MoodScreen` with `SeededDetailLoadingSkeleton` / `SeededListLoadingSkeleton` (`150 ms` body crossfade, covered by `NavigationSeedStoreTest`, `AppScreenPoliciesTest`, and `NavigationRegressionTest`).
- **Spatial Navigation Phase 1 — Reactive Pop-Back, Opaque DepthPush, Tap Guards & Palette Cache (`S25`)**: Backed `NavEntranceRegistry` with `mutableStateMapOf` so `streamifyComposable` observes `isPop = true` reactively on interrupted pops; added an opaque `containerColor` base canvas to `StreamifyNavHost` (`MaterialTheme.colorScheme.background` in `AppNavigationGraph`); upgraded `MotionKind.SharedAxisX` to an opaque parallax `DepthPush` (`100% -> 0%` / `0% -> -12%`, `280 ms` enter / `240 ms` pop) without crossfade ghosting; added `StreamifyNavigator` (`LocalStreamifyNavigator` + `navigateGuarded`) with `Lifecycle.State.RESUMED` and `350 ms` double-tap guards across `HomeScreen`, `HomeBrainShelves`, and `AdapterItems`; and replaced `HomeScreen`'s local `HttpClient(CIO)` palette fetch with `ArtworkPaletteCache.shared` for synchronous Frame-0 header tinting on return (covered by `StreamifyNavigatorTest`, `EntranceTest`, `ArtworkPaletteCacheTest`, and `NavigationRegressionTest`).
- **Square Mini-Thumbnail Aspect & Letterbox Fix (`S11`, Phase 4)**: Switched square artwork containers from `ContentScale.FillWidth` to `ContentScale.Crop` in `FullWidthItems.kt`, `PodcastEpisodeItem.kt`, and `MiniPlayer.kt`, and normalized fallback YouTube thumbnails from `4:3` letterboxed `hqdefault.jpg` to pure `16:9` `mqdefault.jpg` via `normalizeArtworkUrl` in `PlaylistThumbnail.kt` and `FullWidthItems.kt` (covered by `PlaylistArtworkLayoutTest`).
- **Client Sync v5 Plane A/D Catalog Hydration & Write-Path Piggybacking (`S11`, Phase 3)**: Replaced `InMemorySongCatalogStore` binding in `SyncV5Module` with `RoomBackedSongCatalogStore` (non-destructive Room `SongEntity` updates via `insertSong` / `updateThumbnailsSongEntity` / `updateDurationSeconds`), wired `BootstrapCoordinator` and `DeltaReplicator` `onSidecarCatalog` into `CatalogHydrationCoordinator.applySidecarCatalogJson`, fixed `UserLibraryTrackApplier` to read `payload["metadata"]`, added `track_meta` piggybacking in `SyncOutboxCoreSource`, added `PlaneDCatalogClient.contributeCatalog`, and triggered `CatalogHydrationCoordinator.repairPendingAndSweep` post-sync in `StreamifySyncCoordinator` (covered by `CatalogSidecarHydrationTest`).
- **Sync v5 Bootstrap Catalog Sidecar, Write-Path Piggybacking & Residential Backfill (`S11`, Phase 2)**: Updated `sync_bootstrap_v5` (and `_plane_d_build_catalog_sidecar`) to return populated `catalog.tracks` in the bootstrap response, added `_v5_piggyback_track_meta` in `sync_push_v5` for tier-1 birth-time hydration on `user_like`/`user_library_track`/`playlist_track` mutations, added `sync_contribute_catalog_v5`, and added `scripts/enrich_catalog_queue.py` (`server-rs` `/api/yt/next` → YTM `/next` → `oEmbed` fallback) with unit tests in `scripts/test_enrich_catalog_queue.py` and `supabase/sql/tests/06_sync_v5_catalog_and_contribute.sql`.
- **Track Index Sentinel Cleanup & Monotonic Guard (`S11`, Phase 1)**: Added `supabase/migrations/20261202150000_p1_track_index_cleanup_and_guards.sql` (`clean_meta_text`, `track_index.meta_tier`, `upsert_track_index_v5`, `trg_track_index_clean_and_monotonic`, and `ingest_track_hints` cleanup) to scrub `"Unknown Track"`/`"Unknown Artist"` sentinels to `NULL`, salvage `user_likes.snapshot` metadata into `track_index`, and prevent future sentinel or lower-tier overwrites (covered by `supabase/sql/tests/05_catalog_metadata_guards.sql`).
- **`server-rs` PR #450 CI compile/clippy blockers (`S21`)**: Restored `UmpFrameParser::MAX_UMP_PART_SIZE` + `is_failed()` with an oversized-part regression test, restructured `YtStore::open` to avoid `unnecessary_unwrap`, reused the parsed media URL, removed unused imports, and satisfied `cargo clippy --workspace --all-targets -- -D warnings`.
- **`server-rs` trust boundaries and bundle integrity (`S21`, ADR-017)**: PIN rate limiting now ignores `x-forwarded-for` unless a proxy is trusted and bounds its per-IP table; the bundle updater publishes under the Merkle root (so the boot gate accepts updated bundles), requires an Ed25519 signature from the selected release before publishing, bounds deflate output, and checks the symlink flip before recording success; GitHub PATs are attached only to exact GitHub hosts; SABR redirects and resolver range probes reject non-googlevideo hosts. Bug fixes to the implementation chosen in ADR-017 — no decision change.
- **`.backup` Restore SQLite Malformed-DB Crash (`S10`, #463)**: Added staged SQLite header/size validation (`SqliteBackupValidation.kt`) and stale `-wal`/`-shm`/`-journal` sidecar deletion (`SqliteRestoreHelper`) when replacing `DB_NAME` (and `EXOPLAYER_DB_NAME` on Android) in `restoreNative` (`SettingsViewModel.android.kt`, `SettingsViewModel.jvm.kt`), and removed the pre-exit `getData()` call after `closeDatabase()` on Android so restored databases no longer fail with `SQLite Error 11: database disk image is malformed` on restart (covered by `SqliteBackupValidationTest` and `SqliteRestoreHelperTest`).
- **Quick Picks Missing-Thumbnail Tap Crash (`S16`)**: Added `https://i.ytimg.com/vi/<videoId>/hqdefault.jpg` fallback in `HomeBrainUiMappers.kt` (`CandidateItem.toDomainContent`, `YtmPassthroughItem.toDomainContent`) and normalized empty `Track.thumbnails` lists to `null` in `RankedTrackItem.toDomainTrack()` so tapping a Quick Picks track without a loaded thumbnail no longer triggers `NoSuchElementException: List is empty` in `Track.toSongEntity()`, with unit tests in `HomeBrainUiMappersTest`.
- **Notification Tap Routing & `https://` Domain Whitelist Removal (`S20`, #461)**: Updated `NotificationEvaluator.isAllowedUrl` in `:streamify-notifications` to allow `simpmusic://...` in-app deep links alongside `streamify://...` and any structurally valid `https://...` URL from the Ed25519-signed `notification.json` manifest (removing the hardcoded host whitelist while retaining `https://`, userinfo, backslash, whitespace, IPv6, and port validation), removed `.setPackage(context.packageName)` from `AndroidNotificationDispatcher.buildTapIntent` so Android resolves app routes first and falls back to the browser for `https://` links while still pinning an explicit `FLAG_IMMUTABLE` `PendingIntent`, and updated `NotificationEvaluatorTest`, `docs/announcement/README.md`, `docs/rfc/RFC-007-sovereign-notifications.md`, and `docs/systems/S20-update-and-announcements.md`.
- **Doc ID Collisions, Pin & Gate Hardening (`S23`, `S25`, `ADR-011`, `ADR-016`, #457)**: Renumbered the navigation module doc & ADR from `S24`/`ADR-012` to `S25-navigation-module.md`/`ADR-016-streamify-navigation-module.md` to eliminate ID collisions with Sovereign GPU Engine, updated `verify_docs.py` to count system page files and fail on duplicate `Sxx`/`ADR-xxx` IDs, flipped `ADR-011` to `Accepted`, corrected `S23` workflow count to 15, and bumped verified pins for `S01`–`S05`, `S16`, `S23`, `S25`, `SYSTEMS.md`, `adr/README.md`, and `rfc/README.md`.
- **Fullscreen Lyrics Backdrop Contrast Floor (`S14`, #454)**: Added `Color.ensureLyricsBackdropContrast()` / `wcagContrastRatio()` in `UIExt.kt` and applied it in `AnimatedLyricsGradientBackground` (portrait and landscape Classic/M3E fullscreen lyrics) and `appleMusicGradientColorAt` (Apple Music lyrics backdrop) so bright-blue or light artwork palettes are adaptively darkened to maintain at least `5.5:1` WCAG contrast against white lyric text while preserving the artwork hue, with unit tests in `LyricsBackdropContrastTest`.
- **Hindi & Indic Rich-Sync Word Shaping (`S14`, #451)**: Added `String.needsWholeWordShaping()` in `LyricsView.kt` and routed words with Indic/Devanagari scripts, combining marks (`Mn`/`Mc`/`Me`), format joiners (`Cf`), or surrogate pairs through `ShapedLyricsWord` instead of splitting into UTF-16 `toCharArray()` `Text` nodes, eliminating `U+25CC` dotted-circle artifacts and matra gaps while keeping Latin char-by-char karaoke and RTL rendering intact, with unit tests in `LyricsWordShapingTest`.
- **Glass Bottom Bar Symmetric Tab Transitions (`S01`, `S24`, #449)**: Replaced the raw `popUpTo(startDestinationId)` navigation block in `LiquidGlassAppBottomNavigationBar.android.kt` with `navController.navigateTopLevelTab(screen.destination)` so returning to already-stacked tabs (such as Home) pops and runs `SharedAxisX` `popEnter`/`popExit` transitions across all four tab-navigation surfaces, with structural regression coverage in `NavigationRegressionTest`.
- **Sovereign GPU Beta Liquid Glass Performance (`S24`, #432)**: Added a single-tap fast path in `LiquidGlassCore.sksl` / `LiquidGlassSource.kt` when `chromaticSpread == 0.0` (Tier 2), gated `dedicatedSurfaceLayer` offscreen captures in `LiquidGlassContainer` on `SovereignGraphicsRuntime.allowsBlurFor(currentTier)` so Tier 3/4 demotions pay zero per-frame backdrop copy overhead, and disabled redundant 1px `drawOutline` rim strokes in `ShaderProvider.android.kt` when `AgslRuntimeShaderEngine` already renders the per-pixel specular rim.
- **Felicity Immersive Navigation Completion (`S01-S05`, `S24`, #439)**: Added `NavController.navigateTopLevelTab` in `:streamify-navigation` for symmetric tab push/pop transitions across `App.kt`, `AppBottomNavigationBar`, and `DesktopSidebar`, switched `AppScreenPolicies.topLevelTab` to `MotionKind.SharedAxisX`, mounted `StreamifySharedTransitionLayout(enabled = !reduceMotion)` and `reduceMotion = LocalReduceMotion.current` in `AppNavigationGraph`, and wired `LocalNavEntranceInfo`-keyed `StaggeredEntranceHost` in `HomeScreen`, `SearchScreen`, and `SettingScreen`.
- **Analytics Tab Theme Background (`S01`, #434)**: Decoupled `AnalyticsScreen` `pageBackground` (`MaterialTheme.colorScheme.background`) from `receiptSeed` (`rememberPaletteColor`) so the Analytics page and header scrim follow the saved app theme color in both light and dark modes while preserving top-track header artwork and the artwork-derived `ShareReceiptSheet` accent.
- **Quick Picks Reason & Score Gate (`S16`, #436)**: Gated the Quick Picks reason label alongside the score badge inside `if (showDebugScores)` in `HomeBrainShelves.QuickPicksBrainShelf` (matching the regional-chart and new-releases shelves), fixing both the unintended default display and vertical cell clipping, and updated the cell-height comment in `AdapterItems.kt`.
- **Default Lyrics Provider (`S14`, #437)**: Set `ytm_atv` (YouTube Music SLYR) as the one-time fresh-install default lyrics provider in `StreamifyDefaultsInitializer` (preserving explicit user choices) and aligned `NowPlayingBottomSheetViewModel` and `SharedViewModel.updateLyrics` fallback defaults.
- **Classic Lyrics Playhead Smoothing (`S14`, #438)**: Extracted `rememberSweepPlayhead` / `advanceSweepPlayhead` into `SweepPlayhead.kt` and replaced `rememberSmoothPlayhead` in `LyricsView.RichSyncLyricsLineItem` so Classic word-synced lyrics advance monotonically at frame rate without stalling or skipping words between 50 ms ticks.
- **Amazon Catalog Search & Track Credits (`streamify-amazon-catalog`, #433)**: Added tolerant JSON accessors (`asTextOrNull`, `asDoubleOrNull`, `asIntOrNull` in `AmazonJsonExt.kt`) across `AmazonCatalogClient`, `AmazonSessionManager`, `AmazonFireflyClient`, and `AmazonScraper` so object-shaped `artOriginal`, `releaseDate`, or structured `label` fields no longer throw `is not a JsonPrimitive` during Track Credits lookup; added HTTP status checks in `AmazonCatalogClient.search()`, stripped `amzn:album:` prefixes before `getAlbum()`, and prevented raw serialization/transport exception messages from leaking into `TrackCreditsBottomSheet`.
- **Sovereign Graphics Frame-Pacing Governance (#405, S24, ADR-013)**: Separated synchronous CPU Compose draw-traversal metrics (`recordCpuDrawDuration`, `cpuDrawP99Ms`) from actual frame presentation pacing (`recordFramePacing`, `FrameTimingSample`, `FrameTimingSource`, `gpuP99Ms`) across `TierGovernor`, `GraphicsTelemetry`, `SovereignGraphicsRuntime`, and `SovereignGraphicsFrameMonitor`; wired Android `Window.OnFrameMetricsAvailableListener` (API 24+, plus `FrameMetrics.GPU_DURATION` on API 31+) in `SovereignEnvironmentMonitor.android.kt` so GPU-bound workloads cannot falsely promote on fast CPU draw times and `CPU_BOUND` traversal spikes with GPU headroom are attributed without false shader demotion; added explicit `TimingFallbackMode.CONSERVATIVE_HOLD` behavior on platforms without presentation timing.
- **S16 HomeBrain Full-Stack Audit Remediation (#410)**: Offloaded `DefaultHomeBrain.refresh()` off Main onto an injected `computeDispatcher`, propagated `CancellationException` and added cooperative `ensureActive()` checks across `DefaultHomeBrain`, `TasteReducer`, `DefaultTasteCore`, `ScoringKernel`, and `TasteCalibrationViewModel`, bounded `pendingEventJobs` with `HomeBrain.close()` wired in `homeBrainModule`, fixed `CandidateHarvester.runSafeLocal` so empty cold-start cache (`null`) is not marked as timed out, moved iOS segment I/O to `Dispatchers.IO`, and encapsulated `HomeViewModel` flows/refreshes/exposure flushes onto shared Koin scopes; added canonical `moodKey` scoring independent of localized mood labels, exposed `moodFit`/affinity/acoustic/similarity/co-play tuning constants in `HomeBrainConfig`, wired schema-checked `DataStoreBrainConfigSource` persistence, and localized shelf titles, reason labels, staged-refresh/debug UI, veto actions, and calibration save errors via `values/strings.xml`; added cross-platform `rememberIsReducedMotionEnabled` → `LocalReduceMotion` gating (including `App.kt` hero transitions and `HeartCheckBox` bursts), RTL-mirrored calibration transitions, `heading()` / `liveRegion` / `Role.Checkbox` / `48.dp` touch targets across `HomeBrainShelves`, `CalibrationComponents`, and `ModalBottomSheet`, and semantic `AppColors.brainAccentPalette` theme tokens; backed by new concurrency, mood/config, `HomeViewModel`, `JvmBrainSegmentWriter`, and motion/token tests (`HomeBrainConcurrencyTest`, `HomeBrainConfigAndMoodTest`, `HomeViewModelTest`, `HomeBrainMotionAndTokensTest`).
- **Separate CI Windows MSI Product Line (S03, S23, #413)**: Added `streamify.windows.upgradeUuid` and `streamify.windows.packageVersion` Gradle properties in `desktopApp/build.gradle.kts` (defaulting to the existing release `upgradeUuid` and base `version-name`), configured `.github/workflows/_ci-desktop.yml` to pass a distinct CI `upgradeUuid` and 3-part `MAJOR.MINOR.BUILD` version (`<major>.<minor>.<10000 + versionCode % 55000>`) when `release_mode != true` so unsigned CI `.msi` installers install side-by-side with signed releases without Windows Installer error `1638`, and added `WindowsMsiIdentityTest`.
- **Supabase Audit Hardening — All 20 Findings Remediated (S11, S18, #411)**: Translated legacy `SupabaseLibrarySync.syncPush` / `syncPull` directly to Sync v5 Plane A/B RPCs with fail-closed `pushCompatOps`; unified `playlist_track` UUID row keys + Base-62 `sort_key`; removed fabricated friend activity and admin telemetry fallbacks; failed closed when signed out without `DEFAULT_USER`; wired RPC `server_time_ms` and HTTP `Date` headers into `AuthRefreshMutex.recordServerTime`; fixed `OAuthFlowCoordinatorTest` / `commonTest` compilation and added `kotlinx-coroutines-test` + `ktor-client-mock`; wired `OAuthFlowCoordinator` authenticating state on JVM/iOS and PKCE 10-minute expiry on JVM deep-link callbacks; hardened `PlatformTokenStore` across Android (scrubbed legacy keys, preserved onboarding pref), JVM (AES-256-GCM + atomic `0600`), iOS (Data Protection file), and Wasm (`sessionStorage`); fixed `CancellationException` handling, `NonCancellable` mutex cleanup, `authScope` single-flight refresh, and `platformIoDispatcher` injection; added `fetchAllPages` pagination, PostgREST `in.(...)` track ID validation, structured `buildJsonObject` profile upsert, `meta`+`metadata` favorite writes, exact `/callback` + HTML-escaped `LoopbackAuthServer` responses, `reportPlayback` HTTP status + session-derived `userId`, `HttpTimeout` (`20s`/`10s`/`20s`) on `SupabaseClient`, and rejection-sampled `PkceCrypto.generateCodeVerifier` with `Issue411RegressionTest` and `Issue411JvmRegressionTest`.
- **Default Theme, Wallpaper Color & Volume Normalization (S01)**: Updated `StreamifyDefaultsInitializer` (with a one-time `streamify_defaults_v2_applied` guard so user overrides are preserved) and initial UI state defaults in `App.kt`, `SettingScreen.kt`, `Theme.kt`, `DesktopApp.kt`, `LibrarySync.jvm.kt`, and `FakeDataStoreManager.kt` to default to `THEME_MODE_SYSTEM`, `THEME_COLOR_WALLPAPER` (when supported), and `normalizeVolume = true`.
- **Android Phone Rotation Crash (`horizontal -> vertical`, S01)**: Anchored `Modifier.layerBackdrop(backdrop)` to the single inner content `Box` in `App.kt` for all non-desktop builds instead of migrating it between the outer and inner `Box`es when `isTablet` flips across phone portrait/landscape rotations.
- **Desktop Installer `libmpv` Bundling & Release Shrinking (S03, S23)**: Wired `:composeApp:mpvSetupAll` into all `AbstractJPackageTask` tasks in `desktopApp/build.gradle.kts` so `.deb`/`.rpm`/`.msi`/`.dmg` installers always bundle `libmpv` natively, and switched `.github/workflows/_ci-desktop.yml` from `packageDistributionForCurrentOS` to `packageReleaseDistributionForCurrentOS` so CI/release installers run ProGuard shrinking.
- **S11 P2 HLC Persistence, Settings Echo & Batch Routing (S11)**: Added `HybridLogicalClock.restore` (`streamify_last_hlc_v1` persistence) and bidirectional `±MAX_SKEW_MS` clock-skew clamping; replaced the racy boolean settings echo guard with `markRemoteSettingWrite` / `shouldSuppressRemoteSettingEcho`; routed `SupabaseLibrarySync.uploadLikedTracksBatch` through `sync_push` with `catalog` + `meta`; and refreshed `_syncMetrics.pendingOutboxCount` from `getPendingCount()` while widening `syncDeltaInternal`'s pending-key window to 5,000.
- **S11 P1 Sync Resilience & Server Hardening (S11, S22)**: Added cycle-window echo suppression (`partitionEchoedChanges`) for iOS/Wasm, wired `WasmFakeSyncOutboxRepository` to `LocalPlaylistRepository` and `AnalyticsRepository`, added paginated `resolveBootstrapHeadCursor` fallback, switched >20-page `syncDeltaInternal` backlogs to continuation scheduling instead of error backoff, added `streamify_cloud_wins_reconcile_v1` on `CURSOR_EXPIRED` to prevent resurrecting >90-day GC'd tombstones, and added `supabase/migrations/2026_12_p12_s11_p1_server_hardening.sql` (`head_cursor` in `sync_pull`, `streamify.skip_changelog` on `playlist_track` cleanup, and `history` LWW/`'D'`/`safe_sync_uuid`).
- **S11 P0 Sync Hardening (S11, S22)**: Fixed `syncOutboxPushInternal` and `buildHistoryOutboxOp` to normalize `SyncChangeEntity.changedAt` to packed HLCs while keeping all outbox `changedAt` stamps in monotonic epoch-ms (`nextOutboxMillis`) so `SyncDao.pruneSent` and `Instant.fromEpochMilliseconds` share one clock domain; added `getWithAuthRetry` and `Result`-returning bootstrap fetchers in `SupabaseLibrarySync` so expired-token 401s and transport errors refresh/abort instead of advancing `streamify_bootstrap_checkpoint_v3` with empty cloud data; preserved `(playlist_id, track_id)` on `playlist_track` deletes in `tg_bump_changelog` (`2026_12_p11_s11_p0_changelog_playlist_track_delete.sql`) with composite-key fallback in `resolvePlaylistTrackIds`; and wired `playlist_track` position push/apply via `LocalPlaylistRepository.changePositionOfSongInPlaylist`.
- **Synced Track Metadata & Thumbnail Hydration (S11, S22)**: Added `SupabaseLibrarySync.fetchTracksByIds` and shared hydration helpers in `StreamifySyncEngine` (`buildHydratedSongEntity`, `normalizeTrackThumbUrl`, `upgradeExistingPlaceholderIfNeeded`) so `syncLibraryTracksInternal`, `syncLikesInternal`, and `syncDeltaInternal` (`like`, `library_track`, `playlist_track`) resolve real titles/artists/albums/thumbnails from `tracks` (`track_index`), upgrade `http://` covers to `https://` with `hqdefault.jpg` fallback, repair missing thumbnails on existing local rows, and skip uploading `"Synced Track"` placeholders to `tracks`.
- **Notification & Origin Island Artwork v2 (S02, S06)**: Added proactive `delegate` listener prefetching, opaque `<=512px` JPEG normalization, `getMediaItemAt()` enrichment, and platform `MediaMetadata` key logging in `ArtworkEnrichingPlayer` (`SimpleMediaService`), plus opaque `ARGB_8888` bitmap normalization in `CoilBitmapLoader` (`core.patch`).
- **Notification & Origin Island Artwork (S02, S06)**: Dispatched `Player.Listener.onEvents(EVENT_MEDIA_METADATA_CHANGED)` and enriched `getCurrentMediaItem()` in `ArtworkEnrichingPlayer` (`SimpleMediaService`), added `onEvents` in `DelegatingForwardingPlayer.notifyMediaItemChanged`, logged `CoilBitmapLoader` / `ArtworkEnrichingPlayer` failures, guarded against `"null"` `artworkUri` strings in `Media3Ext` / `CoilBitmapLoader`, upgraded `http://i.ytimg.com/` URIs to `https://`, and added `hqdefault.jpg` fallback when `maxresdefault.jpg` fails.
- **Dark Mode Persistence (S01)**: Removed the startup `THEME_MODE_DARK` → `THEME_MODE_LIGHT` override in `StreamifyDefaultsInitializer` and moved the `THEME_MODE_LIGHT` fallback to unset `THEME_MODE` reads in `DataStoreManagerImpl` (`core.patch`) so user-selected Dark Mode persists across restarts.

### Removed
- **Spatial Navigation Beta (S01–S05, RFC-003, #355)**: Removed the opt-in `enableSpatialNavigation` beta toggle (`core.patch`, `FakeDataStoreManager`, `SettingsViewModel`, `SharedViewModel`, `SettingScreen`, 22 `strings.xml` locales), the in-app `ScreenPolicy`/`DestinationClassIndex`/`SharedHero`/`SpatialNavigation`/`PredictiveSettle`/`PlatformPredictiveBackHandler` files, `sharedHero` modifiers, and reactive chrome wiring; restored imperative `hideNavBar`/`showNavBar` callbacks, legacy `NavHost` transitions, and `PlatformBackHandler` on `SearchScreen` and `SoundCloudLyricsPage`, and marked `ADR-010` and `RFC-003` as `Superseded`.

## [1.0.6] — 2026-11-27: Sync Engine Reliability, Update Loop Fix, OAuth & UI Polish

Streamify `v1.0.6` follows `v1.0.4` with end-to-end Supabase sync fixes, wall-clock listening history tracking, typed reactive settings sync, safe `.backup` restore reconciliation, update resolver & install-UX fixes, and Material 3 onboarding/splash alignment.

### Added
- **Nightly Builds & Auto-Install Updates (S20, S23)**: Added `.github/workflows/nightly.yml` (per-push to `main` and daily `02:00 UTC` schedule) publishing Ed25519-signed `version.json` to a rolling `nightly` prerelease using draft-while-uploading swaps, atomic draft-before-publish hardening in `.github/workflows/release.yml`, opt-in `Nightly builds` and `Auto-install updates` toggles in `SettingScreen`, hourly background checks in `App`, playback-aware auto-install orchestration in `SharedViewModel`, silent `PackageInstaller` (`USER_ACTION_NOT_REQUIRED`) on Android 12+, and per-OS Desktop self-updaters (Linux AppImage atomic swap, Windows silent helper, macOS DMG bundle swap).
- **Wall-Clock Listening History Tracker (S11)**: Added `PlaybackSessionTracker` wired into `SharedViewModel` and `StreamifySyncEngine` with `>= 30s` (or `>= 50%` for tracks under 60s) active playback eligibility, immune to seeking and `durationSeconds == 0`, using a single `client_event_id` per listening session.
- **Typed Reactive Settings Sync (S11)**: Added `SettingsSyncRegistry` (`SettingsSyncSpec.kt`) and reactive `DataStore` observer (`StreamifySyncEngine.startSettingsObserver`) with echo suppression and per-key HLC conflict resolution.
- **Startup & Update Permissions UX (S02, S20)**: Added `StartupPermission` post-splash rationale dialog and a dedicated Android `REQUEST_INSTALL_PACKAGES` permission dialog for auto-updates.

### Fixed
- **Liquid Glass `MiniPlayer` Black Patch & Tier 2/3 Folded Tab Shift (`S24`, `S01`)**: Replaced the one-shot `remember` full-optics slot latch in `LiquidGlassContainer.kt` with `DisposableEffect` + `opticsSlotTick` retry (`LiquidGlass.kt`) so returning from Settings during `AnimatedVisibility`'s exit overlap re-acquires freed slots instead of staying stuck on `AcrylicScrimGlassEngine`; aligned `MiniPlayer`'s `liquidGlass` shape to `CircleShape` (`MiniPlayer.kt`); added `shouldCaptureDedicatedCrop` + `readFlushTick()` in `LiquidGlassContainer.kt` so Tier 2/3 fold morphs never skip size/position updates; and subtracted `padPx` in `acrylicBackdropTranslateOffset` (`AcrylicScrimGlassEngine.kt`) when `ownsBackdropLayer == true`, with unit tests in `SovereignBackdropPyramidTest` and `AcrylicScrimGlassEngineTest`.
- **Sync Engine & Restore Safety (S11)**: Stopped premature `1s` `rest_compat` history rows on track start in `SupabaseFriendSync.reportPlayback`, enriched `"like"` (`cover_url` + `"Synced Track"` stubs) and `"favorite"` (inserting missing `ArtistEntity`/`AlbumEntity`) on delta pull, ordered `LOCAL_PLAYLIST` before `LOCAL_PLAYLIST_TRACK`/`LOCAL_PLAYLIST_ORDER` in outbox push, and preserved `device_id` while reconciling sync cursors/outbox after `.backup` restore.
- **Updater & Release Resolution (S20)**: Matched 8-char `BuildKonfig.gitSha` against 40-char `manifest.gitSha` by prefix (`shaMatches`) to eliminate same-`versionCode` self-update loops, fixed update progress bar flicker, and highlighted the ready `Install Now` action.
- **Auth & Deep Links (S18)**: Decoupled OAuth callback exchange from Compose `LaunchedEffect` via `OAuthFlowCoordinator` and URL-encoded `redirect_to` in Android Custom Tabs fallback.
- **UI, Splash & Player (S01, S02, S06)**: Aligned `StreamifySplashScreen` and `GoogleOnboardingAuthScreen` with `MaterialTheme.colorScheme` tokens, fixed `"Authenticating..."` vertical clipping, kept cold-start splash icons circular on phones/tablets, replaced remaining `SimpMusic Chart` branding with `Streamify Chart`, and committed playbar seeks synchronously on Android.

## [1.0.4] — 2026-11-26: Sovereign Sync v2/v4, Signed Releases, Spatial Navigation & KMP Hardening

Streamify `v1.0.4` is the next public release following `v1.0.2-beta` (superseding the unpublished `1.0.3-beta` preparation). Across 176 first-parent commits on `main`, this release delivers the full Hybrid Sync v2/v4 data plane with Hybrid Logical Clocks and Supabase RLS lockdown, authentic Ed25519-signed release manifests with 48-hour update escalation, sovereign multiplatform OAuth PKCE with encrypted token persistence, opt-in spatial navigation with shared-element hero transitions, universal iOS Compose Multiplatform scaffolding, and comprehensive concurrency, performance, and trust-boundary hardening across Android, Desktop, iOS, Web/Wasm, and Server.

### Key Highlights
- **Hybrid Sync v2/v4 & Multi-Device Consistency (S11, S22)**: Full cutover to Sync Contract v3/v4 with 64-bit Hybrid Logical Clocks (`HlcKey` tie-breaking), universal `SyncDao` outbox, resumable bootstrap checkpointing, podcast episode state sync, presence heartbeat, `SyncDeadLetterStore` quarantine for terminal 4xx ops, and account-switch isolation (`resetForAccountSwitch`).
- **Signed Releases & Update Policy Engine (S20)**: Redesigned update UX (`StreamifyUpdateDialog`, `UpdateDockedPill`), authentic Ed25519 signature verification for `version.json` and announcement manifests (`scripts/sign_version_json.js`), pure `evaluateUpdatePolicy` engine with 48-hour urgency escalation (`SOFT` → `ENFORCED`), resumable HTTP `Range` + SHA-256 downloads, and monotonic `versionCode` release preflight gates.
- **Sovereign Auth & Trust-Boundary Hardening (S18, S21, S22)**: Multiplatform Google OAuth PKCE + loopback flow (`CustomTabsIntent` on Android), cross-platform `PlatformTokenStore` (`AndroidKeyStore` AES-GCM, `0600` JVM file, iOS `NSUserDefaults`, Wasm `localStorage`), CSPRNG PKCE state verification, fail-closed manifest/bundle verification, constant-time rate-limited server PIN auth, and tightened Supabase `user_item_favorites` RLS.
- **Spatial Navigation & Compose Performance (S01–S05, RFC-003)**: Opt-in `enableSpatialNavigation` beta toggle with per-destination `ScreenPolicy`, reactive chrome derivation, `Modifier.sharedHero` morphing, and `PlatformPredictiveBackHandler`; 50 ms timeline isolation into leaf composables, dynamic Spotify-grade playlist artwork collages, synchronized cold-start splash, adaptive `WindowSizeClass` grids, and TalkBack accessibility labels/48dp targets.
- **Multiplatform Targets & Concurrency Hardening (S04, S05)**: Universal iOS Compose Multiplatform support with `NSRecursiveLock` synchronization, persistent Wasm `localStorage` outbox and RFC 4122 v4 UUIDs, Desktop/iOS back-handler registries, `Mutex`-serialized arbiters/stores, and lifecycle-aware `collectAsStateWithLifecycle` collection.

### Added
- **KMP UI (S01–S05, RFC-003, #355)**: Spatial navigation architecture behind the `enableSpatialNavigation` beta toggle (Settings → Appearance, default off) — per-destination `ScreenPolicy` registry (`Fade`/`SharedAxisX`/`SharedAxisZ`/`SlideVertical` + `ChromePolicy`), reactive chrome derivation from the back stack, `SharedKeys` + `Modifier.sharedHero` shared-element morphing, and `PlatformPredictiveBackHandler` (Android `PredictiveBackHandler`, iOS edge-swipe registry, Desktop/Web Esc/popstate).
- **Sync Data Plane (S11, S22)**: Hybrid Sync v2/v4 architecture with `HybridLogicalClock`, Sync Contract v3/v4 RPCs, universal `SyncDao` outbox, resumable bootstrap checkpointing, podcast episode state sync, presence heartbeat, artist ID mapping in listening history, and Supabase Phase P0–P4 RLS lockdown and change-log triggers.
- **Auth & Identity (S18)**: Sovereign multiplatform Google OAuth PKCE and loopback flow, plus multiplatform device fleet registration and version telemetry.
- **Updater & Announcements (S20)**: Redesigned `StreamifyUpdateDialog` and `UpdateDockedPill`, 3-tier unmetered manifest update ladder, dynamic governance manifest with remote cooldown controls, and master popup toggle + markdown rendering.
- **UI / UX**: Dynamic playlist artwork collage and ambient cover, `LocalAppWindowSizeClass` + `GridCells.Adaptive` layouts across `App`, `HomeScreen`, `SearchScreen`, and `SettingScreen` (#336), and TalkBack labels/roles/48dp touch targets (#346).

### Changed
- **Default-On Sovereign GPU Beta & Liquid Glass (`S01`, `S02`, `S24`)**: Changed `SovereignGraphicsBetaController` default state to `true` (`SovereignGraphicsBetaController.kt`, `App.kt`, `SettingScreen.kt`) and added a one-time `LIQUID_GLASS_DEFAULT_V1_KEY` seed in `StreamifyDefaultsInitializer` with matching `StartupThemeSnapshot` / `MainActivity` / `SettingsViewModel` / `MiniPlayer` / `FakeDataStoreManager` defaults while preserving explicit user toggles; updated `SovereignGraphicsBetaControllerTest`, `ColdStartGateTest`, and `StreamifyDefaultsInitializerTest`.
- **Updater & Release Policy (S20 / #372)**: Added Ed25519 manifest signing for `version.json` (`scripts/sign_version_json.js` + `UpdateResolver.verifyAndCompare` reusing `PinnedManifestSignatureVerifier`), pure `evaluateUpdatePolicy` decision engine + `StateFlow`-backed `UpdateStateHolder`, rejection of blank SHA-256 hashes in `PlatformUpdater`, `force = true` on manual update checks in `SettingScreen`, and an online-streaming capability gate in `SharedViewModel` when a verified policy reaches `ENFORCED` (keeping offline downloaded tracks playable).
- **Compose Perf (#369)**: Isolated 50 ms `timeline` collection into leaf composables in `FullscreenLyricsContent`, `NowPlayingContentSoundCloud`, and the Desktop `MiniPlayer` capsule; gated `crossfadeSweep` infinite-transition reads behind active crossfade visibility across player styles; kept `isScrollingUp()` as `State<Boolean>` in `HomeScreen`, `GridLibraryPlaylist`, and `LibraryScreen` so `snapshotFlow` reads do not recompose screen roots; replaced `hashCode()` lazy-list keys with stable domain IDs in `HomeScreen`, `LibraryDynamicPlaylistScreen`, and `ModalBottomSheet`; and removed per-frame drag/recomposition `Logger` calls in `RememberDragDropState`, `ModalBottomSheet`, `MiniPlayer`, `GridLibraryPlaylist`, and `NowPlayingScreen`.
- **KMP UI**: Hoisted playback timeline collection and lyric-line indexing out of `NowPlayingScreen` into leaf composables (`PlayerTimelineLeaf.kt`, `SharedViewModel.currentLyricLineIndex`), added `contentDescription` / `Role.Button` semantics across shared controls, and introduced `LocalAppWindowSizeClass` + `GridCells.Adaptive` across `App`, `HomeScreen`, `SearchScreen`, and `SettingScreen` (#336).
- **Updater**: Added 48-hour `UpdateUrgency` escalation (`SOFT` / `ACTIVE_5S` / `URGENT_10S` / `ENFORCED`) and resumable `PlatformUpdater` downloads with HTTP `Range` and SHA-256 verification.
- **Docs & CI**: Extended `scripts/verify_docs.py` with `git cat-file -e` and edited-doc pin checks, marked `ADR-001` and `ADR-002` as `Superseded` with `HISTORICAL` banners, normalized `RFC-001` status to `Draft`, and re-verified doc pins against `origin/main` (#338).

### Fixed
- **Liquid Glass `MiniPlayer` Black Patch & Tier 2/3 Folded Tab Shift (`S24`, `S01`)**: Replaced the one-shot `remember` full-optics slot latch in `LiquidGlassContainer.kt` with `DisposableEffect` + `opticsSlotTick` retry (`LiquidGlass.kt`) so returning from Settings during `AnimatedVisibility`'s exit overlap re-acquires freed slots instead of staying stuck on `AcrylicScrimGlassEngine`; aligned `MiniPlayer`'s `liquidGlass` shape to `CircleShape` (`MiniPlayer.kt`); added `shouldCaptureDedicatedCrop` + `readFlushTick()` in `LiquidGlassContainer.kt` so Tier 2/3 fold morphs never skip size/position updates; and subtracted `padPx` in `acrylicBackdropTranslateOffset` (`AcrylicScrimGlassEngine.kt`) when `ownsBackdropLayer == true`, with unit tests in `SovereignBackdropPyramidTest` and `AcrylicScrimGlassEngineTest`.
- **Graphics (S24 / #360)**: Closed the pluggable SPI execution gap (`EffectUniformSlot.Int1` & `DataTexture` with zero-alloc `Bitmap`/`Skia` texture upload caching, aligned `VisualizerEffect` uniforms and `resolutionUniform = "resolution"`), cached per-effect `RuntimeShaderBuilder` + `Paint` / `ShaderBrush` across draw passes, consolidated `SkikoRuntimeShaderEngine` onto `SkikoOffscreenGlassPass`, wired `streamifyGraphicsModule` into `composeApp` + deduplicated `GlassInteraction`, and re-pinned the S24 doc cluster.
- **Graphics**: `OffscreenRenderGoldenTest` referenced the retired Phase 1-A token names (`LENS_RADIUS_CORNER_FRACTION`, `REFRACTION_INDEX`, `TINT_LIGHT`, `CHROMATIC_SPREAD_TIER1`) and never compiled against the Phase 1-B token layer — realigned to the current tokens and the nine-uniform binding contract.
- **Sync LWW, Server Auth & RLS Hardening (S11, S21, S22, #371 Tier 3)**: Updated `StreamifySyncEngine.syncDeltaInternal` to use `HlcKey(hlc, deviceId)` tie-breaking and `normalizeToHlc` for epoch-ms vs packed-HLC `changedAt` values; added constant-time `timingSafeEqual` PIN verification, per-IP rate limiting, and PIN log redaction to `server/src/slices/auth/routes.js`; added `supabase/migrations/2026_12_p9_rls_and_hlc_hardening.sql` to close the world-readable `user_item_favorites` policy; clarified `SupabaseWrappedSync` stub status in `S11`.
- **Multiplatform Target Hardening (S04, S05, S21, #371 Tier 2)**: Replaced all-zero `UUID.randomUUID()` in `room-wasm-stub` with RFC 4122 v4 generation; switched `DolbySpatialManager.ios.kt` and `UnmeteredNetwork` (iOS/Wasm) from fabricated `true` to fail-safe `false`; persisted `WasmFakeSyncOutboxRepository` to `localStorage`; hardened `bundle-gate.mjs` (`verifyMerkle`) to fail closed without `.bundle.json`/`rootHash` and pin `manifest.rootHash` to the bundle directory name; documented iOS/Web target limits in `S04`/`S05`.
- **Trust Boundaries & Sync Isolation (S11, S18, #371)**: Failed closed on unimplemented iOS/Wasm `Ed25519ManifestSignatureVerifier`; set `SupabaseConfig.DEFAULT_USER.isAdmin = false`; switched `PkceCrypto` to platform CSPRNG (`SecureRandom` / `arc4random_buf` / `crypto.getRandomValues`); required pending CSRF `state` and disabled implicit fragment `access_token` in `handleAuthCallback`; added `SyncDeadLetterStore` quarantine for rejected/terminal-4xx outbox ops; added `SupabaseClient.signOutRemote` + `StreamifySyncEngine.resetForAccountSwitch` / `onAuthenticatedUser` user isolation and cleared stale `refreshToken` on `setSession`.
- **KMP Concurrency (#367)**: Implemented real `NSRecursiveLock` synchronization for `synchronizedLock` on iOS and moved `HybridLogicalClock.updateServerTime` inside the lock; made wasm `runBlocking` fail fast on suspension; serialized `PresentationArbiter`, `AnnouncementStore`, `AnnouncementInboxRepository`, and `StreamifySyncEngine.getOrCreateDeviceId` with `Mutex` and preserved `CancellationException`; added `SyncApplying` ProGuard keep rule in `androidApp/proguard-rules.pro`; replaced `GlobalScope` in wasm startup; swapped remaining `collectAsState` calls to `collectAsStateWithLifecycle`; added `@Volatile` to `LatencyModel`/`SlyrClock` fields.
- **Identity & Trust (S18, #364)**: Added cross-platform `PlatformTokenStore` (`AndroidKeyStore` AES-GCM, `0600` JVM session file, iOS `NSUserDefaults`, Wasm `localStorage`) wired into `SupabaseClient` so rotated RTR refresh tokens and expiry timestamps persist across restarts, enabled proactive expiry checks via `ensureValidAccessToken()`, wired Wasm OAuth callback parsing + URL cleanup and iOS `openURL` + `handleIosAuthCallback`, and removed the Android synthetic `isAdmin` fallback on failed Google ID-token exchange.
- **Sync Engine**: Resolved 4 S11 P0 defects: added `SyncKind.LIBRARY_TRACK` outbox recording in `core.patch` (`LocalDataSource.updateSongInLibrary`) (#350), preserved OAuth `refreshToken` in `SupabaseClient.signInWithAccessToken` across Android/JVM/iOS/Wasm (#351), persisted generated playlist UUID `syncId` to Room before cloud push (#352), and fixed `CloudUserLike` decoding and error propagation in `fetchCloudLikesWithTimeResult` / `fetchCloudLikedTracksResult` (#353).
- **Sync Engine**: Fixed 5 P0 bugs in `StreamifySyncEngine`: honored `DONE` bootstrap checkpoint when server cursor is `0`, clarified `SyncApplyingKey` echo suppression, bounded `syncLibraryTracksInternal` song scan (`2,000` rows + chunked uploads) to prevent OOM, flushed outbox before bootstrap cursor probe, and added fallback history op construction when `PlaybackEventEntity` is missing (#332).
- **Sync Engine**: Fixed 5 follow-up P0 data-plane bugs: held pull cursor on `applyDeltaOp` failures, propagated `CancellationException` in `syncAll` and all `SupabaseLibrarySync` RPC wrappers, fed `HybridLogicalClock.updateServerTime` from `syncPull`/`syncPush` HTTP `Date` headers, and surfaced `SyncStatus.Error` when delta pull or outbox push fails (#333).

## [1.0.3-beta] — 2026-11-23: Cloudflare Quick Tunnels, Elite Audio & Zero-Token Delivery

The third public beta release of Streamify introduces native zero-config Cloudflare Quick Tunnel hosting with Termux auto-installation, strict elite audio quality enforcement, lookahead chunk window capping to prevent upstream YouTube 403 throttles, clean client abort lifecycle teardown, zero-token static CDN bundle resolution with SemVer ordering, continuous GitHub Pages deployment for Compose Multiplatform Web WASM with offline demo fixtures, and liquid glass branding refinement.

### Key Highlights
- **Native Cloudflare Tunneling**: Zero-config public relay hosting via `--tunnel` CLI flag or environment configuration, automatically mapping Termux and Android system architectures (`arm64`, `arm`, `x64`) to download or resolve `cloudflared` binaries and publish instantaneous `trycloudflare.com` URLs with API URL rejection hardening.
- **Strict Elite Audio Quality**: Enforced high-fidelity Opus 251 (~160 kbps) and AAC 140 (~128 kbps) stream selection across all playback requests, discarding legacy 96 kbps video downgrades (itag 18).
- **Range Fetch Window Optimization**: Capped `ActiveFetch` lookahead chunks to 512 KiB (2 blocks), eliminating YouTube upstream 403 Forbidden errors triggered by large range bursts on Opus 251 streams.
- **Client Abort & Reader Lifecycle Teardown**: Graceful teardown of active stream readers across `BlockRangeStream`, `PacedStreamTransform`, and `StreamGateway`, eliminating unhandled `DOMException [AbortError]` events on seek and track skip.
- **Production Zero-Token Bundle Updater**: Overhauled bundle updater to resolve releases via GitHub's unmetered static CDN (`releases/latest/download/SHA256SUMS`), bypassing GitHub 60 req/hr API rate limits and release drafts without requiring `GITHUB_TOKEN` or `gh` CLI in production, combined with SemVer version ordering.
- **Web WASM GitHub Pages Deployment**: Automated CI workflow publishing the Compose Multiplatform Web WASM client to GitHub Pages with harvested demo catalog and analytics simulation.
- **Liquid Glass UI Polish**: Unified Sireen branding badge with liquid glass styling and Poppins typography, responsive compact rendering on mobile viewports, and smooth progressive scroll tracking for the home top bar scrim.

### Added
- **Auth**: In-app OAuth redirect deep link handling for `streamify://callback` and `SupabaseClient.signInWithAccessToken` token verification (#285).
- **Auth**: Multiplatform `handleAuthCallback` contract across Android, iOS, JVM, and WasmJs in `StreamifyAuthManager` (#285).
- **Auth**: Shared `AuthCallbackParser` with comprehensive unit tests for fragment (`#access_token=...`) and query parameter token parsing (#285).
- **Update Engine**: Self-healing pinned `version.json` manifest probe directly against discovered release tags in `UpdateResolver.kt` (#286).
- **Tunnel**: Native `CloudflareTunnel` daemon in `server/src/platform/cloudflare-tunnel.mjs` supporting quick tunnels and named tunnels (#268, #269, #270).
- **Distribution**: Automated GitHub Pages deployment workflow `.github/workflows/deploy-pages.yml` (#266).
- **Web Demo**: `DemoCatalogLoader.kt` and `FakeRepositories.kt` for live WASM demo experience on GitHub Pages with harvested demo catalog fixtures (#266).
- **Updater**: Semantic version parsing (`parseSemVer`) and comparison (`compareSemVer`) in `update-bundle.mjs` (#274).

### Changed
- **Default-On Sovereign GPU Beta & Liquid Glass (`S01`, `S02`, `S24`)**: Changed `SovereignGraphicsBetaController` default state to `true` (`SovereignGraphicsBetaController.kt`, `App.kt`, `SettingScreen.kt`) and added a one-time `LIQUID_GLASS_DEFAULT_V1_KEY` seed in `StreamifyDefaultsInitializer` with matching `StartupThemeSnapshot` / `MainActivity` / `SettingsViewModel` / `MiniPlayer` / `FakeDataStoreManager` defaults while preserving explicit user toggles; updated `SovereignGraphicsBetaControllerTest`, `ColdStartGateTest`, and `StreamifyDefaultsInitializerTest`.
- **Server**: Bundle updater resolves assets via zero-auth static CDN endpoint (`releases/latest/download`) bypassing GitHub REST API limits (#274).
- **Audio Engine**: Strict stream selection enforcing high-fidelity Opus 251 and AAC 140 formats while rejecting itag 18 video audio (#272).
- **Audio Engine**: Capped stream lookahead fetch window to 512 KiB (2 blocks) to prevent YouTube 403 throttles (#272).

### Fixed
- **Liquid Glass `MiniPlayer` Black Patch & Tier 2/3 Folded Tab Shift (`S24`, `S01`)**: Replaced the one-shot `remember` full-optics slot latch in `LiquidGlassContainer.kt` with `DisposableEffect` + `opticsSlotTick` retry (`LiquidGlass.kt`) so returning from Settings during `AnimatedVisibility`'s exit overlap re-acquires freed slots instead of staying stuck on `AcrylicScrimGlassEngine`; aligned `MiniPlayer`'s `liquidGlass` shape to `CircleShape` (`MiniPlayer.kt`); added `shouldCaptureDedicatedCrop` + `readFlushTick()` in `LiquidGlassContainer.kt` so Tier 2/3 fold morphs never skip size/position updates; and subtracted `padPx` in `acrylicBackdropTranslateOffset` (`AcrylicScrimGlassEngine.kt`) when `ownsBackdropLayer == true`, with unit tests in `SovereignBackdropPyramidTest` and `AcrylicScrimGlassEngineTest`.
- **Auth**: Resolved Vivo build (`vivoAndroidApp`) infinite external browser redirect loop caused by Google Credential Manager rejecting spoofed package `com.spotify.music` signature (#285).
- **Auth**: Expanded Android Credential Manager exception handling to catch all `GetCredentialException` variants and cleanly trigger web OAuth fallback (#285).
- **Auth**: Fixed cold-start auth state race condition in `App.kt` by holding splash/neutral state during `AuthState.Loading`, preventing premature Scaffold rendering and layout thrash for unauthenticated users.
- **Auth**: Silenced false-positive error state in `GoogleOnboardingAuthScreen.kt` when browser OAuth fallback is triggered.
- **Update Engine**: Repaired Vivo APK filtering blindspot in `UpdateResolver.kt` and unified architecture matching in `PlatformBinaryResolver.android.kt` across all Vivo manifest keys (#286).
- **Update Engine**: Enforced ABI-aware binary matching for Vivo builds in `PlatformBinaryResolver.android.kt`, ensuring 32-bit `armeabi-v7a` Vivo devices resolve compatible packages instead of unexecutable `arm64-v8a` splits.
- **Update Engine**: Wired `UpdateStateHolder.latestManifest?.artifacts` into `resolveDeviceBinary` in `App.kt`, restoring direct CDN binary resolution for the in-app update dialog.
- **Update Engine**: Defused GitHub pre-release CDN 404 update discovery trap by pointing REST API fallback to `/releases?per_page=1` with array payload support in `UpdateResolver.kt` (#286).
- **Audio Engine**: Resolved unhandled `DOMException [AbortError]` events on seek and client disconnect in `BlockRangeStream` and `PacedStreamTransform` (#271).
- **Tunnel**: Excluded internal Cloudflare API hostnames in quick tunnel URL extraction regex (#270).
- **Tunnel**: Corrected Termux and Android architecture resolution for `cloudflared` binary execution (#269).
- **UI / UX**: Fixed mobile responsiveness and typography for Sireen branding badge (#263, #264).
- **UI / UX**: Fixed top bar scrim background color tracking and smooth progressive scroll alpha transition (#265).
- **Desktop**: Hardened Windows installer reliability across Windows 10 and 11 by enabling `perUserInstall = true`, directory selection (`dirChooser = true`), Start Menu and Desktop shortcuts, and stable `upgradeUuid` in WiX/jpackage distribution configuration, preventing Windows Installer error 1619 when launching from restricted or Mark of the Web (MOTW) download directories.
- **Desktop**: Hardened Linux `.deb` and `.rpm` packaging with explicit `shortcut = true`, `appCategory = "AudioVideo"`, `menuGroup`, and maintainer metadata so desktop launchers appear reliably in GNOME and KDE application menus.
- **Desktop**: Registered `streamify://` URI protocol handler alongside `simpmusic://` and `wordbyword://` on Windows and macOS, and improved executable path resolution for packaged `Streamify.exe` binaries.
- **Release Orchestration**: Upgraded `scripts/generate_release_notes.py` to index standalone Linux `.AppImage` binaries and properly categorize Apple iOS archives (`.ipa` and `*ios*.zip`) into a dedicated platform section rather than misclassifying them under Web WASM.

## [1.0.2-beta] — 2026-11-22: Sovereign Presentation, In-App Messaging & Resilient Delivery

The second public beta release of Streamify brings sovereign in-app messaging, microsecond-accurate lyric synchronization with hardware latency modeling, decoupled playback queue stability, cold-start Fastify WASM distribution, native external playlist import, single-row glassmorphic navigation, and Tier-1 documentation verification gates.

### Key Highlights
- **Sovereign In-App Message Engine**: Full per-announcement lifecycle state machine (`MODAL`, `SHEET`, `BANNER`, `SNACKBAR`, `INBOX`, `SILENT`) governed by a 24-hour annoyance budget and context-aware presentation arbiter (suppresses interrupts during active playback, onboarding, or dialogs). Includes Ed25519 cryptographic signature verification, ETag conditional cache delivery, remote kill switches via `revokedIds`, and an on-demand What's New inbox in Settings.
- **SLYR Presentation Clock & Audio Latency Model**: High-precision monotonic `SlyrClock` with a 250ms slewed `LatencyModel` compensating for Bluetooth LE Audio and A2DP transmission delays, paired with an optimized bytecode compiler for microsecond timeline lyric lookups.
- **Queue Stability & Decoupled State**: Decoupled the active playback queue from lazy list UI paging snapshots, enforcing an explicit three-state source of truth (`Playing`, `Paused`, `Buffering`) that prevents queue truncation and state clobbering during infinite scroll.
- **Cold-Start Fastify WASM Relay**: Zero-downtime graceful fallback UI when WebAssembly client bundles are initializing, GitHub draft release asset fetching with token resolution, local build auto-seeding, and SHA-256 Merkle root integrity validation.
- **External Playlist Scraper**: Native import pipeline resolving Spotify and Apple Music playlist links directly into the local Room database with YouTube Innertube track matching.
- **Glassmorphic UI & Visual Refinement**: Restored 56dp single-row glassmorphic header with `ExpandableChip`, polished splash screen timing, mini-player physics, top bar scrim, contrast improvements, and liked album navigation.
- **Architectural Integrity & CI Verification**: Formalized ADR-001 through ADR-004, full repository system mapping, and `scripts/verify_docs.py` automated documentation gating wired into Tier 1 fast-fail CI.
- **Multiplatform Packaging**: Dedicated Vivo App Store variant (`vivoAndroidApp`) with `arm64-v8a` and `armeabi-v7a` ABI split APKs, Android `FullBackupContent` lint fixes, and sanitized numeric desktop package versions for WiX MSI installers.

### Added
- **Announcements**: `RemoteAnnouncementSource` with Ed25519 signature verification, ETag conditional HTTP caching, and `revokedIds` kill switch handling (#255).
- **Announcements**: `AnnouncementInboxRepository` and dedicated `AnnouncementInboxScreen` accessible from Settings -> About -> What's New (#255).
- **Announcements**: Targeting evaluator supporting semver ranges, client platform filtering (`android`, `desktop`, `wasm`), and locale matching (#255).
- **Lyrics Engine**: `SlyrClock` presentation clock, slewed `LatencyModel`, and normalized lyric sync bytecode compiler (#253).
- **Lyrics Engine**: Hardware latency offset tracking for Bluetooth LE Audio and A2DP connections (#253).
- **Playlists**: Native external playlist scraping for Spotify and Apple Music links into the local Room library (#246).
- **Distribution**: Vivo App Store variant (`vivoAndroidApp`) with `arm64-v8a` and `armeabi-v7a` ABI split APKs in release pipeline (#248).
- **Documentation**: Architectural Decision Records ADR-001 (Monolithic UI), ADR-002 (Lock-Free SPSC Ringbuffer), ADR-003 (Hybrid Sync), and ADR-004 (IoC Modules) (#254).
- **Documentation**: Automated documentation verification gate (`scripts/verify_docs.py`) validating commit pins and markdown links (#254, #256).

### Changed
- **Default-On Sovereign GPU Beta & Liquid Glass (`S01`, `S02`, `S24`)**: Changed `SovereignGraphicsBetaController` default state to `true` (`SovereignGraphicsBetaController.kt`, `App.kt`, `SettingScreen.kt`) and added a one-time `LIQUID_GLASS_DEFAULT_V1_KEY` seed in `StreamifyDefaultsInitializer` with matching `StartupThemeSnapshot` / `MainActivity` / `SettingsViewModel` / `MiniPlayer` / `FakeDataStoreManager` defaults while preserving explicit user toggles; updated `SovereignGraphicsBetaControllerTest`, `ColdStartGateTest`, and `StreamifyDefaultsInitializerTest`.
- **Server**: Cold-start bundle gate boots Fastify server and `/api/*` routes in degraded mode with an auto-polling fallback UI instead of halting the process (#256).
- **Server**: Asset updater supports authenticated GitHub API calls to download bundles from draft releases (#256).
- **Server**: Content-addressed WASM distribution validates SHA-256 Merkle roots and `\0asm` magic headers with atomic directory symlinking (#250, #256).
- **Navigation**: Restored 56dp single-row glassmorphic header with `ExpandableChip` (#251).
- **UI / UX**: Polished splash screen animation timing, mini-player physics, top bar scrim gradient, and chip contrast ratios (#249).
- **CI**: Wired `verify_docs.py` into Tier 1 preflight gate in `ci.yml` for instant fail-fast validation (#256).

### Fixed
- **Liquid Glass `MiniPlayer` Black Patch & Tier 2/3 Folded Tab Shift (`S24`, `S01`)**: Replaced the one-shot `remember` full-optics slot latch in `LiquidGlassContainer.kt` with `DisposableEffect` + `opticsSlotTick` retry (`LiquidGlass.kt`) so returning from Settings during `AnimatedVisibility`'s exit overlap re-acquires freed slots instead of staying stuck on `AcrylicScrimGlassEngine`; aligned `MiniPlayer`'s `liquidGlass` shape to `CircleShape` (`MiniPlayer.kt`); added `shouldCaptureDedicatedCrop` + `readFlushTick()` in `LiquidGlassContainer.kt` so Tier 2/3 fold morphs never skip size/position updates; and subtracted `padPx` in `acrylicBackdropTranslateOffset` (`AcrylicScrimGlassEngine.kt`) when `ownsBackdropLayer == true`, with unit tests in `SovereignBackdropPyramidTest` and `AcrylicScrimGlassEngineTest`.
- **Queue**: Eliminated queue truncation caused by UI paging snapshot bindings during lazy list scrolling (#252).
- **Playback**: Enforced explicit three-state source of truth avoiding race conditions between playback transitions and remote sync (#252).
- **Announcements**: Removed legacy periodic `FootgunsStarDialog` and `BlogPromoDialog` interrupt loops and version-bump reset naggers (#255).
- **Android**: Resolved `FullBackupContent` manifest lint errors and configured `checkReleaseBuilds = false` for lintVital tasks (#245).
- **Desktop**: Sanitized packaging versions to numeric `MAJOR.MINOR.BUILD` format for WiX MSI and Linux packaging (#244).
- **Navigation**: Fixed routing issues when navigating into liked album collections (#249).

## [1.0.1-beta] — 2026-11-21: The Sovereign Music Engine Inaugural Beta

The initial public beta release of Streamify — high-fidelity multiplatform music streaming powered by a Sovereign Rust core, real-time C++20 DSP audio engine, Room ↔ Supabase hybrid synchronization, and a modern Compose Multiplatform UI across Android, Desktop, and Web.

### Key Highlights
- **Sovereign Engine Core**: Rust-powered stream resolver (YouTube Innertube, adaptive bitrates), lock-free zero-allocation C++20 ringbuffer, and soft-knee LUFS loudness normalization.
- **Compose Multiplatform UI Elevation**: Redesigned Home, Search, Library, and Player screens with responsive grid layouts, milled-glass surfaces, dynamic theme palettes, and stable Compose keys across all lazy lists.
- **High-Performance Search & Queue**: Memoized Room flow collection, coalesced keystroke debouncing, index-anchored queue stability, and full-width item row interactions.
- **Hybrid Data Synchronization**: 3-phase hybrid sync between local SQLite Room database and cloud Supabase store with echo suppression and conflict resolution.
- **Multiplatform Packaging**: Universal 2-ABI Android APK (arm64-v8a + x86_64), Desktop installers (.AppImage, .deb, .msi), and Web Wasm distributions.

## [Unreleased] — P2-A: the playback spine (app stream) — the dual react-player engine wired

The fork half of the spine. Zero resolution logic: the fork imports `getStreamUrl` from a
vendored mirror of the resolver stack (byte-identity CI-enforced — the two-stream rule made
mechanical). What ships is engine wiring: the controller seam, the error-claim hook with the
cached-ladder walk, and the seek strategy per the posted contract.

### Added
- **`api/streamify/playback/` (fork, new directory)**: `stream-source.ts` — the consumption
  layer (controller seam back end, error claim, seek claim); `resolver/` — the vendored
  mirror (10 files, synced by `scripts/sync_feishin_resolver.py`; the one fork-authored file
  is `resolver/lib/relayBase.ts`, the relay knob); `__tests__/` — the fork's first test
  lane, 8/8.
- **`StreamifyController.getStreamUrl`** — the single seam, real: song id → snapshot row →
  `streamUrl` (the videoId) → `getStreamUrl` → the dual slots via `useSongUrl`/react-query.
  Preload and crossfade ride upstream's own machinery (idle-slot resolution ≥ the crossfade
  window; `crossfadeHandler`/`gaplessHandler` once both slots have URLs).
- **Two thin upstream seams** (PATCHES.md 16-17): error claim + non-range seek claim;
  unclaimed paths byte-identical to upstream. Honest states: SABR-only resolves throw
  (react-player cannot parse SABR); no-video tracks throw (ingestion hasn't mapped one).
- **Fork deps/config**: `youtubei.js@18.3.0` + `googlevideo@^4.0.4` + `bgutils-js@^4.0.3`
  (the mirror's npm twins), `vitest`, `test` script, `STREAMIFY_RELAY_BASE` knob
  (settings.js.template + Dockerfile ENV + globals typing), eslint ignore for the mirror.
- **Monorepo CI**: `feishin-ci.yml` (the F1-deferred monorepo-side gate: lint + typecheck +
  tests + full web build on `front-end/feishin/**`) and the `resolver-mirror-sync` job in
  `web-build.yml` — any drift between the mirror and `front-end/web` goes red.

### Verified
- Fork: `pnpm run lint` green; `pnpm run test` 8/8; `vite build` — 4,205 modules transformed
  (final chunk render is CI's: ubuntu-latest, per F1's constrained-box note). Mirror
  `--check` green. Record: `front-end/decisions/p2/P2A-feishin-dual-engine.md`.

## [Unreleased] — P2-A: the playback spine (resolver stream) — getStreamUrl + the link-solver lock

The long pole opened per the P2 kickoff: one entry point (`getStreamUrl`) wrapping the live
resolve pipeline, contract-first seek/offset semantics, and a fixture lock so the link solver
— live and serving today — cannot drift. The same-day flag the kickoff demanded: the pipeline
carried NEITHER expiry NOR range metadata on its results; both are surfaced now (wire expiry
via the new digest; range via a 1-byte probe). The SABR gate stays a measurement problem, not
a build order: daily corpus instrumentation, one week of hit-rate data, then the checkpoint
call. Contract: `front-end/decisions/p2/P2A-contract-getstream-url.md`.

### Added
- **`audio/get-stream-url.ts` — the single playback entry point**: wraps
  `resolveAudioStream`; per-track cache + in-flight dedup (seeks/retries never hit the
  pipeline); ranked element ladder (W1.2-derived: audio-only opus/webm → m4a → muxed video
  itag, last resort); expiry from the wire (`expiresInSeconds`, ~6 h documented default);
  durationMs; range probe (`ChunkFetcher.probe`, 1-byte, direct); resolve instrumentation
  (protocol + format per resolve; SABR hits are the custom-engine decision data).
- **`resolve.ts` — one additive seam**: `ResolveContext.onLadderDigest`. The winning rung
  hands its raw materials to the caller's sink (response formats, wire expiry, protocol
  family). Inert when absent — no existing export's signature or behavior changed.
- **The first test lane for `front-end/web`** (vitest, network-free): the fixture lock in
  `src/audio/__tests__/` — 22 tests covering every rung family's mapping, the G4.3 retry
  discipline, ledger escalation, terminal bot-gate diagnosis, and the wrapper's
  cache/expiry/probe/ranking/instrumentation behavior. Fixtures are append-only.
- **CI**: the lock runs on every `front-end/**` PR (`web-build.yml`); the daily SABR corpus
  job (`resolver-canary.yml → sabr-corpus`) reports the hit rate (report artifact + step
  summary). A SABR-heavy day is data; only zero-resolves gates red.

### Changed
- **Default-On Sovereign GPU Beta & Liquid Glass (`S01`, `S02`, `S24`)**: Changed `SovereignGraphicsBetaController` default state to `true` (`SovereignGraphicsBetaController.kt`, `App.kt`, `SettingScreen.kt`) and added a one-time `LIQUID_GLASS_DEFAULT_V1_KEY` seed in `StreamifyDefaultsInitializer` with matching `StartupThemeSnapshot` / `MainActivity` / `SettingsViewModel` / `MiniPlayer` / `FakeDataStoreManager` defaults while preserving explicit user toggles; updated `SovereignGraphicsBetaControllerTest`, `ColdStartGateTest`, and `StreamifyDefaultsInitializerTest`.
- `streamify-web` minor version bump `0.0.0 → 0.1.0` (getStreamUrl shipped from the
  resolver repo).

### Verified
- `tsc --noEmit` green; `vitest run` 22/22 green (network-free); the corpus lane is
  CI-only by design (live network).

## [Unreleased] — WS-W G5: the unburnable lane — the GSF egress (Google ASN via Apps Script), the official-embed lane retired (iterate-on-PR #167)

The phone's post-G4.3 trace proved the ceiling of request discipline: 1–2 licensed plays, then every rung `LOGIN_REQUIRED` on the ONE shared Cloudflare egress — hygiene changes the slope, never the IP class. The product verdict that came with it: **any song, unlimited plays, and NO embed fallback** (the official player ran whole videos with ads). A fresh CORS probe of `youtubei.googleapis.com` then changed the architecture: its origin allowlist is youtube.com / music.youtube.com / **script.google.com** / docs.google.com / sites.google.com (foreign origins and the HtmlService sandbox get the "Sorry…" 403) — and an Apps Script web app deployed "Anyone" serves cross-origin JSON to any browser while its `UrlFetchApp` calls egress from **Google's own ASN 15169**, on the deployer's own 20k-calls/day free quota. Combined with W2.0's measurement (googlevideo authorizes cross-IP media fetches — the `<audio>` element streams from the user's own IP), that is the unburnable lane: control plane from Google, media from the phone, zero credentials, zero shared pools. Full theory + the probe table: `front-end/decisions/G5-gsf-unburnable-lane.md`.

### Added
- **`tools/gsf/` — the deployable Apps Script** (`Code.gs`, a 2-minute deploy guide, and `probe-gsf.sh`): a deliberately dumb, allowlisted pipe (youtubei/jnn-pa googleapis, `*.googlevideo.com`, `www.youtube.com/youtubei/*`; GET+POST only; `Authorization`/`Cookie` refused; 8 MB cap) with `?ping=1` health + egress-IP echo and the `?q=` GET envelope (text/base64 bodies — binary-safe for the SABR UMP protobufs). Deploy once; play anything, unlimited.
- **`lib/gsfLane.ts` — the client lane**: config via `?gsf=` → `VITE_GSF_URL` (repository variable `GSF_URL`) → `localStorage`; memoized health with the two-failure session kill (the direct-lane negative-cache pattern); `gsfFetch` (a GET envelope with zero custom headers → no preflight anywhere) returning real `Response`s; `gsfProbePosture()` — ping + a tokenless IOS licensed-track player POST through the script, the whole G5 bet in one button.
- **`components/GsfLanePanel.tsx` — the Engine Egress panel**: set/clear the script URL, ping status with the egress IP, and the live licensed-probe Test — the unconfigured state is the call to action, the deployed state is the win condition.
- **`resolver-canary.yml` — the G5 GSF canary** (runs when the `GSF_URL` repository variable is set): nightly ping + licensed verdict through the script, so the core bet is measured, not guessed.

### Changed
- **Default-On Sovereign GPU Beta & Liquid Glass (`S01`, `S02`, `S24`)**: Changed `SovereignGraphicsBetaController` default state to `true` (`SovereignGraphicsBetaController.kt`, `App.kt`, `SettingScreen.kt`) and added a one-time `LIQUID_GLASS_DEFAULT_V1_KEY` seed in `StreamifyDefaultsInitializer` with matching `StartupThemeSnapshot` / `MainActivity` / `SettingsViewModel` / `MiniPlayer` / `FakeDataStoreManager` defaults while preserving explicit user toggles; updated `SovereignGraphicsBetaControllerTest`, `ColdStartGateTest`, and `StreamifyDefaultsInitializerTest`.
- **The lane order everywhere (`lib/ytSession.ts`)**: every direct-class control-plane call now runs **NATIVE bridge → GSF → plain fetch → relay** — the visitor births (GSF-born visitors persist 30 d, direct-class trust), the youtubei.js funnel, and the raw player POSTs (`directPlayerPost` reports the new `'gsf'` lane). The shared relay is demoted from the operative lane to the last resort.
- **`audio/resolve.ts` — GSF-egress rungs are uncapped**: `laneUsed === 'gsf'` never consumes the worker-egress budget (the user's own quota, not the shared IP), verdicts annotate `@gsf-egress`, and the terminal diagnosis carries the fix surface (`gsf=off — deploy the unburnable lane (tools/gsf/README.md)`). LOGIN_REQUIRED discipline unchanged — deterministic verdicts are never retried on any lane.
- **`audio/sabr/sabrStreamPlayer.ts` — SABR POSTs ride GSF first**: the UMP protobufs travel base64 in the GET envelope (whole responses — the honest cost, in the header); the relay keeps the lane when GSF is off/dead.

### Removed
- **The official-embed lane is RETIRED** (`audio/iframeLane.ts` + `components/IframeLanePanel.tsx` deleted, the HomeScreen handoff gone): no ads, no whole-video players, no per-track delegates. The bot-gate now surfaces the honest diagnosis plus the GSF fix instead of an embed.

## [Unreleased] — WS-W G4.3: egress discipline (the senior verdict) — no-retry, the 2-rung Worker cap, family visitors, the edge negative cache, and the official-player lane (iterate-on-PR #167)

The phone's live trace after G4.2 — one licensed track played in full, then EVERY subsequent track refused on EVERY rung (`LOGIN_REQUIRED × @relay-egress`, `visitor=relay`, a hard relay 403) — was framed to the senior engineer as an architecture consult. His verdict: the 6-rung × 3-attempt ladder was an **~18×/track request amplifier on the one shared Cloudflare Worker IP**; LOGIN_REQUIRED is a deterministic policy verdict (retrying it reinforces the bot signal); one visitorData morphing VISIONOS→WEB→IOS→WEB_SAFARI within seconds is an anomaly signature; and licensed playback on the pure web belongs to the **official YouTube IFrame Player** (youtube.com's own origin, the user's residential egress) — the custom engine keeps standard content, and the native shell (its own IP, no CORS) is the custom-engine future for licensed bytes. Full verdict + evidence: `front-end/decisions/G4.3-egress-discipline.md`.

### Changed
- **Default-On Sovereign GPU Beta & Liquid Glass (`S01`, `S02`, `S24`)**: Changed `SovereignGraphicsBetaController` default state to `true` (`SovereignGraphicsBetaController.kt`, `App.kt`, `SettingScreen.kt`) and added a one-time `LIQUID_GLASS_DEFAULT_V1_KEY` seed in `StreamifyDefaultsInitializer` with matching `StartupThemeSnapshot` / `MainActivity` / `SettingsViewModel` / `MiniPlayer` / `FakeDataStoreManager` defaults while preserving explicit user toggles; updated `SovereignGraphicsBetaControllerTest`, `ColdStartGateTest`, and `StreamifyDefaultsInitializerTest`.
- **`audio/resolve.ts` — the egress-discipline ladder.** LOGIN_REQUIRED never retries (the flap-retry policy is dead); a relay-egress attempt is single-shot; at most **2 relay-egress rungs** run per resolve (the rest skip with an honest `worker-egress rung cap (2) reached` verdict — in the plain browser the ladder is exactly VISIONOS* → WEB+POT → gate diagnosis: 2 player POSTs per gated track vs 18+); direct-lane rungs (native bridge) keep the G4.1 policy uncapped. The terminal error carries `bot-gate=1` when the licensed wall killed the ladder (`isBotGateError()` is the UI's handoff trigger) and reports both families' visitor provenance.
- **`lib/ytSession.ts` — per-CLIENT-FAMILY visitors.** Two identities, never shared: `web` (the session + mint root; the G4.1 storage keys/TTLs) and `app` (the raw VISIONOS/IOS rungs; born via an IOS-context `/config`, persisted 14 d). Rotation on a persistent LOGIN_REQUIRED — once per page load per family (`rotateVisitorFamily`; the web rotation drops the session singleton, and resolve drops the visitor-bound POT cache with it).
- **`relay/src/index.ts` — the edge negative cache.** A player POST answered `LOGIN_REQUIRED` is cached at the edge (Cache API, per-colo, 30 min, keyed client × poToken-present × videoId) — a retried gated track fails closed in <1 ms and the shared IP never sees the repeat. Negative-only by design (positive verdicts carry per-visitor session state); media streaming is untouched (only player-POST JSON buffers, ≤2 MB); `X-Relay-NegCache: off` bypasses (dropped upstream); `/` capability echo gains `neg-cache`. **Requires a manual relay redeploy** (`wrangler deploy` — CI proves the bundle, deployment is manual by design).

### Added
- **`audio/iframeLane.ts` + `components/IframeLanePanel.tsx` — the official-player fallback lane.** When the bot-gate fires, HomeScreen hands the track to the official YouTube IFrame Player (autoplay inside the play gesture, playsinline, honest error surfaces incl. embedding-disabled 101/150 → "Open on YouTube") — licensed tracks play in full through youtube.com's own origin + attestation on the user's IP; the engine parks; the row badge says where the track went. Scope (honest): per-track delegate, not a queue participant.
- **`lib/ytSession.ts` — the native-shell HTTP bridge contract** (`window.streamifyNative.fetch(url, {method, headers, body}) → {status, headers, body}`, text-only v1): every direct-class googleapis call (the funnel, the raw player POSTs, the visitor births) rides it when a shell provides it — the phone's own IP, no CORS preflight — and keeps the exact G4.1 browser behavior when it does not. Unblocks the APK/iOS shells implementing the senior's Q1 lane.

### Verified
- `tsc --noEmit` green (web + relay); `vite build` green; `wrangler deploy --dry-run` bundles the relay (17.5 KiB). The phone is the acceptance bar: licensed tracks now take the official-embed lane on the first gate (no 18-request hammering between plays), standard content keeps resolving `visionos-direct`, and the relay's burn rate per gated track drops from ~18 POSTs to ≤2 (then 0 for 30 min via the edge cache once redeployed).

## [Unreleased] — WS-W G4.1: the deploy fix + the direct-born visitor (iterate-on-PR #167)

The phone kept reporting `no rung resolved … LOGIN_REQUIRED` on every rung for a full day after the G4 push — **because the G4 code never reached the phone**: `web-deploy.yml`'s branch list did not include `ws-w/g4-residential-direct`, so every push shipped CI-green but never deployed to Pages (the live bundle was still G3b — its rung labels `[VISIONOS]/[WEB+POT]/[WEB_SAFARI]`, with no `*` direct markers, are the forensic proof).

### Fixed
- **Liquid Glass `MiniPlayer` Black Patch & Tier 2/3 Folded Tab Shift (`S24`, `S01`)**: Replaced the one-shot `remember` full-optics slot latch in `LiquidGlassContainer.kt` with `DisposableEffect` + `opticsSlotTick` retry (`LiquidGlass.kt`) so returning from Settings during `AnimatedVisibility`'s exit overlap re-acquires freed slots instead of staying stuck on `AcrylicScrimGlassEngine`; aligned `MiniPlayer`'s `liquidGlass` shape to `CircleShape` (`MiniPlayer.kt`); added `shouldCaptureDedicatedCrop` + `readFlushTick()` in `LiquidGlassContainer.kt` so Tier 2/3 fold morphs never skip size/position updates; and subtracted `padPx` in `acrylicBackdropTranslateOffset` (`AcrylicScrimGlassEngine.kt`) when `ownsBackdropLayer == true`, with unit tests in `SovereignBackdropPyramidTest` and `AcrylicScrimGlassEngineTest`.
- **`web-deploy.yml` branch list** — `[main, 'ws-w/g4-residential-direct']` (the historical merged `ws-w/*` branches were pruned so a stray push can never redeploy stale code). Every push to the PR branch now deploys to Pages; merging deploys from `main`.
- **Direct-lane rung latency** — direct rungs now run 2 attempts (down from 3): the OK/LR flap was measured on the RELAY's shared-IP wall, not on direct verdicts; a licensed refusal from the phone's own IP is stable, and the wasted third attempt was pure pre-unlock silence.

### Added
- **The direct-born visitorData (`lib/ytSession.ts`)** — the G4 doc's deferred lever, pulled: the session's visitorData used to be born on the relay egress (youtubei.js mints it from `sw.js_data`, a www leg), making every "phone-egress" player call carry a datacenter-born visitor identity. `directBornVisitorData()` POSTs `/youtubei/v1/config` on the googleapis surface with NO visitor id — the `responseContext.visitorData` is a visitor BORN on the calling egress (live-verified: the endpoint mints one even from the relay's burned Cloudflare IP). It is persisted (30 d direct / 7 d relay births) and fed into `Innertube.create({ visitor_data })` — youtubei.js honors the seed in both its fresh and cached session paths, so visitor, mint and player calls finally share ONE stable identity.
- **The direct-lane negative cache (`lib/ytSession.ts`)** — measured (canary runs 43564752070/43566827760 + the lab): `youtubei.googleapis.com` hard-walls every datacenter IP we control (the "Sorry… automated queries" 403), and its foreign-origin CORS posture is measurable only from the phone. Whatever kills the direct lane from the user's network, the first network-layer failure marks the host dead for the page session — later requests skip the doomed preflight and go straight to the relay (whose Cloudflare egress the surface DOES serve — IOS answered OK for licensed content from it, the G4 matrix). jnn-pa (the mint) is CORS-open to foreign origins — live-verified — so the mint never lands in the cache and PO tokens still bind to the phone's IP.
- **Honest lane attribution** — a `*-direct` rung whose fetch network-failed and relay-fallbacked now labels its verdict `@relay-egress`, and the terminal `no rung resolved` error carries `visitor=direct|relay|session`. A phone-side LOGIN_REQUIRED is now correctly attributable to either the direct lane being refused or the relay fallback answering.
- **The definitive-verdict stickiness** — a rung that got a real upstream refusal followed by a trailing network error is still ledgered (a trailing network failure can no longer launder a verdict into an un-ledgered rotation loop).
- **The G4 direct-lane canary (`resolver-canary.yml`)** — nightly, from a clean runner IP: the CORS preflight posture of `youtubei.googleapis.com` for foreign origins (the load-bearing unknown — the lab IP is blocked at that host), plus IOS/VISIONOS playability for `dQw4w9WgXcQ` and `DOGP2dYUGE0` (the phone-reported failure) on the googleapis surface, with the ACAO response header recorded per call. Non-gating (environmental, not registry rot) — detection and evidence.
- **`DOGP2dYUGE0` joins the g3b-test matrix** (the licensed Arpit Bala track the phone failed on) and the session row reports the visitor's birth provenance.

## [Unreleased] — WS-W G4: the residential-direct pivot (licensed playback from the phone's own IP)

### Added
- **`audio/sabr/sabrStreamPlayer.ts`** — the SABR playback lane: googlevideo's `SabrStream` (audio-only, AAC-preferred) piped into a MediaSource SourceBuffer; URL-less SABR descriptors (the modern IOS-client reality) now play on the element path with an MSE object URL. Egress: the RELAY — probe-measured, googlevideo's CORS is youtube.com-only, so foreign pages cannot POST to the SABR endpoint directly (kira routes googlevideo through its own bridge for the same reason); the IP-pin is tolerated on SABR POSTs (curl-verified from a mismatched IP).
- **The direct rungs** (`visionos-direct`, `ios-direct`, `ios-pot-direct`) — raw player POSTs to `youtubei.googleapis.com` (the CORS-open innertube surface youtubei.js itself defaults to), DIRECT from the phone's residential IP. Probe-verified: IOS returns playability OK for the licensed track that failed every G3b rung (`tixIb21MO5U`), even from the burned Cloudflare relay egress.
- **The flap-retry policy** — the relay egress's licensed-content verdicts are PROBABILISTIC (six byte-identical IOS POSTs: OK/LR/OK/LR/OK/OK), so every raw rung runs up to 3 attempts before ledgering; on the last local matrix this caught both licensed videos on `ios-direct` where the G3b ladder refused them everywhere.
- **`lib/ytSession.ts` dual-lane funnel** — youtubei.js `/youtubei/*` API calls are host-rewritten onto `youtubei.googleapis.com` and fetched DIRECT (network-failure → per-request relay fallback; HTTP verdicts never re-laned). The mint's WAA legs (jnn-pa, CORS-open) follow automatically — PO tokens now bind to the phone's IP, coherent with the player calls that use them.
- **The stale-search fix** (`lib/searchStore.ts`)** — a request-epoch guard: a superseded query's response can never land its results (the "searched blinding lights, a Bohemia track played" anomaly class).
- **`decisions/G4-residential-direct.md`** — the full diagnosis (13-client × 2-video live matrix: the relay egress is selectively burned for licensed music on every client), the OSS research (yt-dlp client policies, kira's SABR architecture, googlevideo/BgUtils), and the probe evidence for every rung.

### Changed
- **Default-On Sovereign GPU Beta & Liquid Glass (`S01`, `S02`, `S24`)**: Changed `SovereignGraphicsBetaController` default state to `true` (`SovereignGraphicsBetaController.kt`, `App.kt`, `SettingScreen.kt`) and added a one-time `LIQUID_GLASS_DEFAULT_V1_KEY` seed in `StreamifyDefaultsInitializer` with matching `StartupThemeSnapshot` / `MainActivity` / `SettingsViewModel` / `MiniPlayer` / `FakeDataStoreManager` defaults while preserving explicit user toggles; updated `SovereignGraphicsBetaControllerTest`, `ColdStartGateTest`, and `StreamifyDefaultsInitializerTest`.
- **The resolver ladder is now direct-first** (`visionos-direct → ios-direct → ios-pot-direct → web-pot-direct → visionos-relay → web-safari-hls`): the licensed-music unlock is `IOS + player PO token` on the direct surface (yt-dlp's `not_required_with_player_token` waiver); the www-surface relay rungs remain as the standard-content lifeline and direct-hostile-network fallback. The relay itself is UNCHANGED and was NOT redeployed.
- **`searchMusic` rides the YouTube.js session** (`yt.search`, direct googleapis via the funnel rewrite) — one session envelope for search + playback; the Rust engine's relay-egressed `search_music` becomes the fallback lane.
- **`g3b-test.html` is the G4 matrix** — direct-lane CORS probe, three canonical resolves (standard / the phone-failure case / the G3b target), the instrumented mint, and the SABR + HLS lane element probes.

## [Unreleased] — WS-B "Apple Integration": from showroom to first note (B1–B7)

### Added
- **`UniFFIFeatureLibrary` (B1)** — the real feature lane over the shared `UniFFIEngineGateway`: live search, a search-composed home feed, snapshot-driven queue-event synthesis, the ten-band EQ mapping and host-side jam sessions. Honest-empty defaults for every surface the Rust contract does not expose yet (community, stats, updates, profiles, ingestion, lyrics, blend). `AppServices` now owns ONE engine per process and `FeatureLibraryLoader` performs the lane switch (CI-proven by new `UniFFIContractTests`).
- **The drivetrain v2 mapping (B3)** — `resolveStreamFormats` (+ session memo + the persistent resolver cache via `set_resolver_cache_db`), the full play path (`play(track:)`: resolve → stage → attach → `play_track`), `playStagedTrack` for queue-row taps, `attachSink`/`detachSink`/`bufferProgress`/`recordDacClock`, and staged-track snapshot enrichment (pushed snapshots now carry now-playing metadata).
- **The CoreAudio data plane (B4)** — `PlaybackViewModel` mounts `CoreAudioRenderCore` and the 10 Hz `DacClockPublisher` drain (hardware → `record_dac_clock`, never the reverse); the native bracket: an abstract `RenderFrameSource` pull edge in the RT core, `streamify_coreaudio_start_rust_ring()` in the pull adapter, and the Rust ring's frozen C ABI (`streamify-playback/src/ring_export.rs`, installed by `attach_sink`). No AVPlayer anywhere on the path.
- **The checked-in host app target (B5)** — `iosApp/Host/`: committed `StreamifyHost.xcodeproj` (app + widget extension, synchronized folders), CarPlay scene manifest, `NSSupportsLiveActivities`, `streamify://` deep links, background audio, App Group; `project.yml` as the XcodeGen source of truth; CI "Host app build gate" builds it from a fresh clone.
- **Platform surface activation (B6)** — the CarPlay scene delegate is public + manifest-instantiated with its router assigned by the shell; the Live Activity controller is driven on the admitted push cadence with a cold-launch `endAllStale()` sweep; `StreamifyWidgetBundle` is public for the extension target.
- **Downloads (B7)** — `DownloadViewModel` (manifest-indexed correlation, progress aggregation, resume-data verification with a remove-race sweep, real storage numbers) + the model-driven `DownloadsView` with offline play through the same engine path (`file://` resolved URL).
- **`scripts/preview_catalog_guard.py` (B2)** — the production-path fixture lint (mirrors `docs_ledger_check.py`): zero `PreviewCatalog` references outside previews/tests/comments, enforced in CI preflight.
- **`coreaudio_render_core_test_suite` in CI (C3)** — the Apple render core's host-lane RT audit joined the sanitizer matrix.
- **Gate 4 runbook** — `docs/playbooks/gate4_fluidity_runbook.md`: the Instruments procedure + evidence format (the gate itself remains honestly unexecuted).

### Changed
- **Default-On Sovereign GPU Beta & Liquid Glass (`S01`, `S02`, `S24`)**: Changed `SovereignGraphicsBetaController` default state to `true` (`SovereignGraphicsBetaController.kt`, `App.kt`, `SettingScreen.kt`) and added a one-time `LIQUID_GLASS_DEFAULT_V1_KEY` seed in `StreamifyDefaultsInitializer` with matching `StartupThemeSnapshot` / `MainActivity` / `SettingsViewModel` / `MiniPlayer` / `FakeDataStoreManager` defaults while preserving explicit user toggles; updated `SovereignGraphicsBetaControllerTest`, `ColdStartGateTest`, and `StreamifyDefaultsInitializerTest`.
- **All 14 view models ride live lanes (B2)** — the 9 orphaned VMs (Home, Search, Queue, Community, StatsWrapped, UpdatesHub, UserProfile, Ingestion, Settings) are constructed by their screens; `RootShellView` takes queue truth from the engine (`QueueViewModel` + a derived projection), drives search through the 300 ms-debounced `SearchViewModel`, and routes every play action into the engine. Album/Artist detail pages source their rows from live search; the player/lyrics/queue panes lost their fixture defaults.
- **`UniFFIEngineGateway` push fan-out** — the snapshot stream supports multiple subscribers (transport ingest + the feature library's queue bridge) with late-subscriber hydration; fixes a latent single-consumer competition the second subscriber would have exposed.
- **`HttpRangeFetcher` local-file lane** — `file://` (and bare absolute-path) resolved URLs read ranges straight off disk: the airplane-mode offline path (B7).
- **`iosApp/README.md`** — the manual 5-minute host-husk recipe is retired in favor of the checked-in project.

### Verified on the host lane (this PR's CI + local runs)
- `cargo test -p streamify-contract --test test_live_audio_selftest` — 3/3 (engine says 440 through the producer + exported ring, resample leg, 100-intent skip-under-load with the ring export swapping on every attach/detach).
- `cargo test -p streamify-playback` (21) and `--test test_uniffi_contract` (21) green; `cargo check --workspace` clean.
- `coreaudio_render_core_test_suite` — 41/41 under the new `RenderFrameSource` abstraction (RT zero-alloc audit intact).
- `preview_catalog_guard.py` — clean (negative-tested).
- Pending hardware gates (recorded on the PR, not claimed): audible playback on device, interruption/route-change against the live path, CarPlay/Live Activity presentation, airplane-mode offline play, Gate 4 frame pacing.
## [Unreleased] — WS-A Drivetrain Wave 2: the audio data plane (A3/A4/A5, issue #151)

### Added
- **`streamify-playback` crate (A3)** — the producer-side audio data plane: the dedicated producer thread
  (segmented range fetch → decode → `CanonicalSrc` 48 kHz resample → BS.1770-4 LUFS chain → SPSC sink write edge),
  the Rust-side mirror of the frozen C++ sink ABI (`AudioSink` trait, cacheline-aligned `SpscAudioRing` with the
  cooperative `RequestFlush` generation handshake, the 96-byte `SinkStats` wire image), the codec-agnostic
  `TrackDecoder` trait + symphonia 0.6 backend with an incremental-feed checkpoint protocol, and the `RangeFetcher`
  abstraction (production HTTP lane: `StreamDownloader::fetch_stream_range`; hermetic lane: `LossyFixtureFetcher`
  with scripted loss/jitter). Zero allocation on the write edge (counting-allocator proof); skips handled
  cooperatively at stage boundaries; 100-rapid-skip stress green.
- **UniFFI surface (A4)** — `attach_sink`/`detach_sink`/`play_track`/`buffer_progress` + the `BufferProgress`
  dictionary; `CONTRACT_VERSION` bumped additively to 2; Kotlin bindings regenerated drift-free.
- **Live-audio self-test harness (A5)** — `test_live_audio_selftest.rs`: the "engine says 440" gate (FFT-verified
  dominant bin, zero underruns on both sink and VirtualHAL accounting, DAC-clock position truth), the 44.1 kHz
  resample leg, and the 100-skip-under-load stress. Reusable as the desktop smoke test (C5's AC).
- Golden-vector fixtures: `fixtures/audio/playback_selftest_440hz_{48k,44k1}.wav` +
  `scripts/generate_playback_fixtures.py` (deterministic 440 Hz stereo f32 LE).

### Changed
- **Default-On Sovereign GPU Beta & Liquid Glass (`S01`, `S02`, `S24`)**: Changed `SovereignGraphicsBetaController` default state to `true` (`SovereignGraphicsBetaController.kt`, `App.kt`, `SettingScreen.kt`) and added a one-time `LIQUID_GLASS_DEFAULT_V1_KEY` seed in `StreamifyDefaultsInitializer` with matching `StartupThemeSnapshot` / `MainActivity` / `SettingsViewModel` / `MiniPlayer` / `FakeDataStoreManager` defaults while preserving explicit user toggles; updated `SovereignGraphicsBetaControllerTest`, `ColdStartGateTest`, and `StreamifyDefaultsInitializerTest`.
- `apply_media_command` lifecycle arms now drive the producer (Play→resume, Pause→park, Stop→stop-and-flush) and
  the transport arms emit play intents post-lock; `clear_queue` drops the producer session. Transport commands
  still never touch the lifecycle (A2 semantics preserved).

### Dependencies
- `symphonia 0.6` (aac/isomp4/ogg/pcm/wav features, MPL-2.0, pure Rust, decode-only). **Audit finding**: symphonia
  ships no Opus decoder in any release (upstream #8) — the RFC §5.2 fallback applies; the `TrackDecoder` trait
  keeps the Opus decision reversible. Full rationale in the issue #151 PR description.

## [Unreleased] — WS-A Drivetrain opens: playback data-plane RFC, transport commands, panic-policy reconciliation (#148)

### Added — the sovereign playback transport (AHEAD.md WS-A A2)
- `MediaCommand::Seek` / `Next` / `Previous` now drive a queue-scoped
  transport in `apply_media_command` instead of being acknowledged
  no-ops: the staged typed queue gains a transport cursor
  (`QueueLane`: rows + cursor behind one lock, so a cursor move and the
  row page it indexes are always one consistent generation), `Seek`
  re-anchors the position target (clamped to the current row's duration
  when known; unknown durations clamp nothing), `Next`/`Previous` move
  the cursor with wrap-around — mirroring the legacy `get_next_track`
  circular loopback — and reset the position; `clear_queue` resets the
  whole transport. Transport commands never touch the lifecycle state
  (a `Next` while paused stays paused) and every applied command bumps
  the snapshot revision per the MP-C03 acknowledgment contract.
- Rust-side typed getters `get_current_queue_item()` /
  `get_playback_position_ms()` pin the transport for the integration
  tests; UDL exposure lands with the A4 surface so the frozen bindings
  stay drift-free in this PR.
- Four contract tests in
  `rust/crates/streamify-contract/tests/test_uniffi_contract.rs`:
  walk/wrap/reset, seek round-trip + duration clamp + debounce,
  no-current-row no-ops, revision bumps + `clear_queue` reset.

### Added — panic-policy contract (AHEAD.md WS-A A6)
- Decision record (RFC §8): **keep `panic = "abort"` for shipped
  release artifacts** (the MP-C06/MP-C07 consensus), with the
  per-profile `ffi_shield` semantics table, the reversal triggers and
  the documented non-host-target fallback.
- `src/bin/panic_probe.rs`: the cfg-split executable probe — the
  unwind leg proves the shield marshals a deliberate panic into
  `EngineError::Internal` (exit 0, `SHIELD_MARSHALED_PANIC`); the abort
  leg terminates at the panic site (SIGABRT — verified locally, exit
  134).
- `tests/test_panic_policy.rs`: the marshaling contract for unwind
  configurations (runs the probe) plus the release-profile abort pin —
  the shipped crash semantics cannot silently drift.

### Documentation
- **New engine manual** `docs/architecture/engines/13_playback_dataplane.md`
  (AHEAD.md WS-A A1): the playback data-plane RFC — four-plane
  architecture (control / transport / producer / sink edge + HAL), the
  producer spec including the decode dependency decision, the Rust-side
  `AudioSink` trait mirroring the frozen
  `native/include/streamify_audio_sinks.h` ABI, the A4 UDL delta plan
  and the A5 "engine says 440" self-test harness spec.
- **AHEAD.md** (the lead maintainer's engineering directive) checked
  into the repository; WS-A A1/A2/A6 marked done with evidence, and the
  §1/§9 claims this PR invalidates updated in the same commit (the
  truth program's own rule).

## [Unreleased] — Horizon 0: security, CI-truth & governance closeout (PRs #145–#146)

### Security
- **SEC-06** — the offline vault and the audio-cache chunk cipher use real
  AEAD now: ChaCha20-Poly1305 with fresh random nonces, BLAKE3-derived
  keys and chunk-id AAD, replacing the repeating-key XOR "encryption".
  Legacy XOR chunks stay readable via a read-only migration path
  (read-old/write-new). Tamper and known-plaintext tests included;
  `docs/playbooks/CRYPTO_SPEC.md` documents the envelope.
- **SEC-07** — the hardcoded InnerTube key was purged from
  `streamify-resolver` into the env-overridable fleet-config path;
  the gitleaks allowlist was reconciled with what actually ships.
- **SEC-08** — the five pooled ZhipuAI API keys were removed from
  Kotlin; keys arrive via env/BuildConfig injection and an
  unconfigured build ships with AI features off (matching the C++
  bridge's env-var pattern).
- **SEC-09** — the display-name admin bypass (`displayName.contains(
  "sireen")`) was killed at all sites; `is_admin` is a server-side
  flag-only claim, fail-closed, with a regression test.
- **SEC-10** — Supabase RLS hardened: rate-limited track ingest, every
  `OR TRUE` policy dropped, `is_admin()` flag-only behind a trigger
  guard. `supabase/sql/tests/rls_test.sql` runs 11 assertions against a
  real Postgres+pgvector container in a new blocking CI job.

### Changed
- **Default-On Sovereign GPU Beta & Liquid Glass (`S01`, `S02`, `S24`)**: Changed `SovereignGraphicsBetaController` default state to `true` (`SovereignGraphicsBetaController.kt`, `App.kt`, `SettingScreen.kt`) and added a one-time `LIQUID_GLASS_DEFAULT_V1_KEY` seed in `StreamifyDefaultsInitializer` with matching `StartupThemeSnapshot` / `MainActivity` / `SettingsViewModel` / `MiniPlayer` / `FakeDataStoreManager` defaults while preserving explicit user toggles; updated `SovereignGraphicsBetaControllerTest`, `ColdStartGateTest`, and `StreamifyDefaultsInitializerTest`. — CI truthfulness (TRUTH-01) & real-lane linking (IOS-02)
- The Apple-target engine check is now **blocking** on every non-fork
  event: a failing `aarch64-apple-ios` / `-sim` compile fails the job
  instead of printing "BLOCKED UPSTREAM (reported, not failed)".
- The Apple Unified lane builds `StreamifyCore.xcframework`, stages it
  into `iosApp/Frameworks/` and **links it before the test pass** — the
  28 real-lane UniFFI contract tests executed for the first time
  (SWIFT_MIGRATION_PLAN Gate 2). This took eleven rounds of CI fixes,
  each a latent Swift bug that had never compiled against a real SDK
  (bindgen SDK targets, the FFI module name `streamifyFFI`, type-name
  collisions, throwing FFI signatures, async test annotations, and the
  lib-prefix rule for xcframework static members that `swift build`
  requires to emit a linker flag).
- Release no longer tolerates a missing xcframework: the
  `continue-on-error` download was removed — every promised release
  artifact exists or the release fails.
- The three never-bootable macOS emulator legs in the nightly matrix
  (HV_UNSUPPORTED) were replaced by one KVM Android emulator lane
  (TEST-01 infrastructure). The Windows desktop probe-gate was deleted
  (the engine compiles and is consumed like Linux — closes RFX-02).
- The Apple lane followed GitHub's macos-14 runner retirement
  (2026-11-02) and migrated to macos-15.

### Governance (GOV-05)
- The resolver canary no longer force-pushes to `main` — rotations open
  reviewed pull requests from the evergreen `bot/fleet-rotation`
  branch (branch protection had been silently rejecting four
  consecutive canary pushes since 2026-10-31).
- `CODEOWNERS` review routing installed; the release signing secrets
  moved behind a protected `release` environment.

## [Unreleased] — Multiplatform program: contracts → workspace → desktop → Apple (PRs #110–#138)

### Added
- **Phase 3 contracts & engine hardening (PRs #110–#111)** — frozen
  multiplatform UniFFI contract surface (`DacPresentationClock`,
  reactive `EngineEventListener` with monotonic snapshot dispatch,
  debounced `MediaCommand` plane), SPSC ring hardening, Rubato 48 kHz
  sinc SRC with the golden-vector suite.
- **Rust core modularized into a 7-crate workspace (PR #126)** —
  `streamify-core / -audio / -jam / -resolver / -storage / -contract /
  -ffi`, replacing the monolith; pure-Rust RustyPipe stream extraction
  integrated end-to-end (JNI resolver lane, SQLite deobf cache,
  3-tier resolution with ISRC + fuzzy fallback).
- **Phase 4a/4b audio HALs (PRs #114–#121)** — Windows WASAPI
  IAudioClient3→shared→exclusive ladder, Linux PipeWire RT callback
  with dlopen'd ALSA fallback (frozen embedded ABI), Android AAudio
  float pull adapter, host-testable render cores with dedicated suites,
  desktop CI matrix + the <250 MiB installer size-budget gate.
- **Phase 5 OS capability adapters (PR #122)** — SMTC (Windows), MPRIS
  (Linux), Apple RemoteCommandCenter, and the cross-platform secure
  store delegation (DPAPI / Secret Service / Keychain / KeyStore).
- **Compose Multiplatform desktop shell (PR #123)** — responsive
  sidebar shell, checked-in UniFFI Kotlin proxies, JNA engine smoke
  suite, jpackage .deb/.msi/.dmg installers (DMG CI-verified, PR #130).
- **Apple Swift migration — Engineers 1–4 (PRs #133–#138)** — 180
  Swift files / 37 kLOC: the universal SPM package (iOS 17+ / macOS 14+),
  UniFFI typed-contract gateway + storage, SwiftUI design system and
  30-screen multiplatform shell, CoreAudio render core + audio-session
  and remote-command adapters, BLE/LAN jam discovery, state models and
  lyrics. 235 unit tests.
- **Unified Hub-and-Spoke CI DAG (PRs #125, #127, #129)** — 3-tier
  reusable workflows, single blocking `ci-gate`, path-filtered
  preflight, blocking gitleaks, build-once native fan-out; CI
  turnaround collapsed under 5 minutes.

### Changed
- **Default-On Sovereign GPU Beta & Liquid Glass (`S01`, `S02`, `S24`)**: Changed `SovereignGraphicsBetaController` default state to `true` (`SovereignGraphicsBetaController.kt`, `App.kt`, `SettingScreen.kt`) and added a one-time `LIQUID_GLASS_DEFAULT_V1_KEY` seed in `StreamifyDefaultsInitializer` with matching `StartupThemeSnapshot` / `MainActivity` / `SettingsViewModel` / `MiniPlayer` / `FakeDataStoreManager` defaults while preserving explicit user toggles; updated `SovereignGraphicsBetaControllerTest`, `ColdStartGateTest`, and `StreamifyDefaultsInitializerTest`.
- Android track search and stream resolution route through the pure-Rust
  RustyPipe JNI lane; NewPipe and WebView surfaces purged (PRs #131–
  #132).
- `USE_RUST_AUDIO` dogfood toggle landed (default off — the cutover
  MP-CUT01/02 remains the open Horizon-1 work).

### Deprecated
- The monolithic `extreme-test-matrix.yml` workflow was retired in favor
  of the hub-and-spoke DAG; nightly deep lanes (fuzzing, mesh chaos) and
  the resolver canary live on as their own workflows.

## [Unreleased] — audit #44 P0-1: JNI ingress bridge + ABI parity gates

### Fixed
- **Liquid Glass `MiniPlayer` Black Patch & Tier 2/3 Folded Tab Shift (`S24`, `S01`)**: Replaced the one-shot `remember` full-optics slot latch in `LiquidGlassContainer.kt` with `DisposableEffect` + `opticsSlotTick` retry (`LiquidGlass.kt`) so returning from Settings during `AnimatedVisibility`'s exit overlap re-acquires freed slots instead of staying stuck on `AcrylicScrimGlassEngine`; aligned `MiniPlayer`'s `liquidGlass` shape to `CircleShape` (`MiniPlayer.kt`); added `shouldCaptureDedicatedCrop` + `readFlushTick()` in `LiquidGlassContainer.kt` so Tier 2/3 fold morphs never skip size/position updates; and subtracted `padPx` in `acrylicBackdropTranslateOffset` (`AcrylicScrimGlassEngine.kt`) when `ownsBackdropLayer == true`, with unit tests in `SovereignBackdropPyramidTest` and `AcrylicScrimGlassEngineTest`.
- `nativeP2pRegisterIncomingCallback` had **no native export** — the
  declared JNI symbol simply did not exist, so every call degraded to a
  swallowed `UnsatisfiedLinkError` and `NativeBridge.incomingFrames`
  NEVER received a frame from the real mesh: the entire Jam v4 ingress
  path was silent on devices (JVM tests never noticed — they exercise the
  `meshOverride` mock). Implemented in `rust/src/jni_bridge_p2p.rs`:
  a global-ref listener + JavaVM bridge, a frame forwarder subscribed to
  the new `MSG_JAM_APP` envelope, and a peer join/leave watcher, all
  stop-signal-driven and panic-contained per house rules.
- JamWire↔mesh **wire-type collision** (found while fixing the above):
  the Kotlin Jam vocabulary (Msg 1..=31) collides with the mesh's frozen
  control registry (OP=3 is MSG_CHUNK_DATA, CONTINUATION=4 is
  MSG_HEARTBEAT, TICK=1 masquerades as PTP_SYNC), so the JNI guard
  rejected most Jam egress as protocol spoofing. Native egress now folds
  the JamWire family into the app-visible envelope `MSG_JAM_APP` (0x20);
  the payload self-describes its sub-type. The mock/test seam is
  unchanged (raw types both directions).

### Added
- `scripts/jni_parity_check.py` — Kotlin `external fun` ↔ native JNI
  export parity tripwire, in two modes: `--source` (fast, fail-first in
  CI before the native build) and `--nm` (authoritative, on the built
  `.so` artifacts). Wired into `extreme-test-matrix.yml` (both modes) and
  `build-ref.yml` (`--nm`).
- `MeshNode::stop_signal()` — public subscription to the node's shutdown
  watch, required by the bridge tasks (and any future strong-`Arc`
  consumer) to tear down with the node.
- Rust integration test `test_jam_app_envelope.rs` (envelope legality,
  end-to-end routing, stop-driven teardown) and Kotlin
  `NativeBridgeWireTypeTest` (mapping + mock-seam raw types).

## [Unreleased] — Modular Architecture & Documentation Overhaul

Zero logic changes: a structural + documentation pass that carves the
monolith into layered, domain-scoped packages and documents every folder.

### Restructured (behavior-preserving package moves)
- `data/` root grab-bag (21 files) split into `repository/`, `persistence/`,
  `discovery/`, `ingestion/`, `telemetry/`, `lyrics/`, `native/`.
- `data/remote/` (16 files) split into `data/supabase/` (11), `data/spotify/`
  (3), `data/youtube/` (3), `data/update/`; `JamTrackCodec` moved to `jam/`.
- `service/` (25 files) reorganized into `media/` domains: `playback/`,
  `audio/`, `cache/`, `sync/`, `ingestion/`, `lyrics/`.
- 34 `Yt*` widgets grouped under `ui/components/yt/`.
- Radio strays (`ContinuumRadioEngine`, `UniversalCandidateBroker`) folded
  into `radio/`. `FuzzyTitleMatcherTest` moved to `data.discovery`.

### Kept stable (hard contracts honored)
- `data/NativeBridge` package unchanged (name-mangled JNI ABI).
- `data/models/`, `ui/models/` unchanged (ProGuard keep rules).
- No logic, behavior, resource, or manifest-permission changes; playback,
  sync, jam and UI behavior are byte-identical.

### CI
- JVM shard renamed `data-identity-fuzzy` -> `jvm-unit-suite` and now runs
  the **full** unit-test suite (no package filter), so reorganizations
  can't silently de-scope tests and new tests run automatically.

### Documentation
- 45 new folder-level READMEs (every Kotlin package + every repo directory).
- New guides: `docs/ARCHITECTURE.md`, `docs/CODEBASE_GUIDE.md`,
  `docs/ADD_A_FEATURE.md` (feature playbooks), refreshed
  `docs/CI-TESTING-GUIDE.md`.
- Root declutter: `goalarchitct.md` -> `docs/architecture/GOALS.md`,
  `MASTER-README.md` -> `docs/MASTER-STREAM-RESOLUTION.md`,
  `JAM-ENGINE.md` -> `docs/JAM-ENGINE.md`, historical logs -> `docs/history/`.

## [1.1.0] — Professional Polish & Performance Refactor

This release is a full-codebase quality pass: jank elimination, error-handling
discipline, dead-code removal and architectural decomposition. No user-facing
feature removals; the UI look-and-feel is preserved by design.

### Performance (UI)

- Every Compose lazy list now declares stable `key`s (21 previously keyless
  sites) — ending positional-reuse recomposition storms and enabling item
  animation and scroll restoration.
- Fixed a latent **duplicate-key crash**: Up Next / Play History can contain
  the same track twice; their keys are now index-qualified in QueueScreen and
  FullPlayerSheet.
- All always-on animations are now gated:
  - The branding badge shimmer is a one-shot sweep instead of a permanent
    frame loop on three primary screens.
  - Equalizer "now playing" indicators render a static silhouette while
    playback is paused (previously they animated forever due to a
    "current-track vs actually-playing" semantics bug), and disappear-free
    semantics on Queue/FullPlayer.
  - The pull-to-refresh spinner only animates while a refresh is actually in
    flight; the pull gesture itself is arc-progress only.
  - The Wrapped persona ring pulses a bounded number of times, then rests.
- The comments sheet no longer recomposes the entire player sheet five times
  per second: the 5 Hz position ticker is now collected inside the sheet's
  own recomposition scope.
- Album-art decode sizes are deterministic at small-cell call sites
  (TrackCard 150dp, TrackListItem 48dp) instead of relying on layout timing.
- The Jam session queue renders a bounded 8 rows collapsed with a
  "Show all N tracks" toggle instead of composing an unbounded distributed
  queue.
- Track-tap disk work (offline-vault probe, local-file existence check)
  moved off the main thread; playlist JSON parsing during pull-to-refresh
  moved to `Dispatchers.IO`.

### Robustness

- All 96 bare `printStackTrace()` sites across 36 files now route through
  the SLog facade (`SLog.st` with class + operation context) — failures are
  visible to the opt-in diagnostic spool, crash forensics and redaction
  pipeline.
- 33 of 37 unsafe `!!` assertions eliminated, including two genuinely
  dangerous ones: an unchecked OkHttp response body on the radio gzip path
  and a TOCTOU media-item dereference across a thread hop in the CDN
  renewal path. The remaining 4 are documented as guarded invariants.
- `CancellationException` is rethrown instead of swallowed in online-track
  resolution, restoring structured-cancellation correctness.
- The last raw `android.util.Log` call moved to SLog.

### Concurrency & Lifecycle

- SearchViewModel's speculative-prefetch scope is cancelled in `onCleared`
  (previously leaked SupervisorJob + IO threads per nav entry).
- PlaybackService CDN-token recovery runs on a service-lifecycle scope
  instead of a fresh unmanaged `CoroutineScope(...)` per player error.
- Explicit `kotlinx.coroutines.cancel` import added for the existing
  jam-scope cancellation call.

### Architecture

- **di/AppGraph** — single wiring point for the service-layer graph,
  owning the process-wide applicationScope, the init-order contract
  (SLog → fleet config → repositories → native async engines → services →
  authenticated resolution) and repository access. Application.onCreate is
  now app-level concerns only.
- **di/DispatcherProvider** — injectable dispatcher abstraction for
  deterministic testing.
- **TrackRepositoryApi** — interface over the track catalog; the four
  repository-consuming ViewModels depend on the abstraction while keeping
  their all-default constructors (reflective `viewModel()` wiring
  untouched).
- Single-writer rule for `TrackRepository.appContext` (owned by
  AppGraph.initialize).
- **SupabaseClient split**: the 2641-line god object is now a 518-line
  facade (session state, auth, HTTP/RPC plumbing, delegation stubs) over
  eight domain clients — Realtime, Stats, Tracks, Community, Jam, Admin,
  EdgeMesh, PlaylistSync — plus extracted wire models and the jam-track
  codec. Zero external call-site changes; 11 dead members deleted.
- **PlayerViewModel split**: 1816 lines of mixed concerns → ~1150 lines of
  cohesive playback control plus PlayerModels, PlayerTrackMedia (pure
  helpers), PlayerTrackLoader (loading pipeline), PlayerTicker (position
  and jam tickers) and PlayerHousekeeping (controller wiring, restore,
  lyric fetching) via same-package extensions. Public API unchanged.
- **FullPlayerSheet split**: the three self-contained landscape panes
  moved to FullPlayerSheetPanes.kt.

### Removed (dead code)

- `PlayerSeekBar` (unused legacy seekbar with the per-tick recomposition
  anti-pattern), `RecentPlayCard` and `PaletteExtractor` (zero call sites),
  `LatencyProbe` (never bound to the audio path; its estimate was
  permanently 0), 11 dead SupabaseClient members, 3 write-only
  PlayerViewModel state properties.

### Build

- versionName 1.1.0; lint safety net (`abortOnError = false`) so historical
  warnings inform instead of blocking release builds; official Kotlin code
  style; boot banner now reads `BuildConfig.VERSION_NAME` (was a hard-coded
  "1.0." prefix).

### Known issues (deliberately not actioned this release)

- Supabase credentials remain committed in `app/build.gradle.kts` per
  maintainer decision; rotation is strongly recommended before any public
  distribution.
- Release builds fall back to debug signing when no CI keystore is present.
- 128 silent/empty catch blocks remain (mostly intentional haptic/native
  cleanup fallbacks); the printStackTrace routing in this release covers
  the failure-visibility gap they represented.
- `runBlocking` in the NewPipe PO-token provider is retained: it mirrors
  upstream NewPipe's synchronous provider contract and blocks an IO-pool
  thread, not the main thread.
