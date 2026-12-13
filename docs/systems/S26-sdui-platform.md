---
id: S26
title: SDUI platform
tier: client
status: active
owner: core-engineering
sources: [streamify-modules/sdui-contract/, streamify-modules/sdui-core/, streamify-modules/sdui-compose/, tools/sdui-studio/, composeApp/src/commonMain/kotlin/com/streamify/sdui/]
tests: [streamify-modules/sdui-contract/src/commonTest/, streamify-modules/sdui-core/src/commonTest/, streamify-modules/sdui-compose/src/commonTest/, tools/sdui-studio/src/test/, composeApp/src/commonTest/kotlin/com/streamify/sdui/]
---

# S26 — SDUI platform

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md). Detailed capability & hosting guide: [SDUI_PLATFORM_GUIDE.md](../architecture/SDUI_PLATFORM_GUIDE.md).

## Owns

- **Contract (`:streamify-sdui-contract`, package `com.streamify.sdui.contract`)**:
  - `SduiScreenDocument`, `SduiSection`, 22-node `SduiNode` sealed hierarchy (layouts with `ResponsiveColumns`, atoms, composites including `ChipRow`/`StickyActionBar`, domain widgets with tap/secondary/now-playing hooks, hybrid data nodes), `SduiAction` (including `PlayMedia`, `PlayCollection`, `EnqueueMedia`, `OpenMediaMenu`, `ToggleLibrarySave`), `SduiExpr`, `SduiPatchDocument`, `SduiText` (`ResKey.fallback`), `SduiA11ySpec`, `ShellConfig` (`SduiRouteTemplate`), `SduiStringKeys`, `SduiNowPlayingSummary`, `SduiGlassStyle`, and `SignedEnvelope` (`schemaVersion = 1`).
- **Core Runtime (`:streamify-sdui-core`, package `com.streamify.sdui.core`)**:
  - Six KMP ports (`SduiCryptoPort`, `SduiStoragePort`, `SduiNetworkPort`, `SduiStringResPort`, `SduiTelemetryPort`, `SduiClockPort`).
  - `SduiBundleStore` (two-lane fetch, ETag `304` revalidation, blob cache), `SduiEnvelopeVerifier` (Ed25519 + SHA-256 + replay/skew guard), `SduiPreloader` (`coldBoot` + `warmRefresh`), `SduiValidator`, `SduiPatchEngine`, `SduiExprEvaluator`, `SduiTextResolver`, `SduiRuntimeStore` (three-tier state scopes), `SduiExperimentBucketer`, `SduiTriggerEngine`, `SduiCircuitBreaker`, `RateLimitedSduiTelemetry`, `SduiDiagnosticsCollector`, and `SduiRuntime`.
- **Compose Renderer (`:streamify-sdui-compose`, package `com.streamify.sdui.compose`)**:
  - `SduiComposePorts`, `SduiScreen`, `SduiOverlayHost`, `SduiSection`, `SduiNodeRenderer`, `SduiInteractiveWrapper`, `SduiPagerFooter`, `SduiHero`, `SduiDiagnosticsCard`, and exhaustive token mappers.
- **Studio CLI (`:tools-sdui-studio`, package `com.streamify.sdui.studio`)**:
  - Type-safe Kotlin DSL (`sduiScreen`), `CanonicalJson`, `SchemaDiff` (`schemaVersion - 1` backwards-compatibility checks), and Ed25519 `EnvelopeSigner` CLI.
- **`composeApp` Wiring (`com.streamify.sdui`)**:
  - Koin `sduiModule`, `SduiCryptoAdapter` (`PureKotlinEd25519` + pure-Kotlin SHA-256), `DataStoreSduiStorageAdapter`, `KtorSduiNetworkAdapter`, `StreamifySduiComposePorts` (`GraphicsCapabilityTier`, `SduiMediaContextRegistry`, `SduiPlaybackStatePort`), `SduiHostedScreen`, `SduiPlayerOverlayHost`, `SduiScreenCoordinator` (3-runtime LRU, per-screen kill switches, mount-pinned revisions, parameterized `entityKey`/`initialParams`), `App.kt` tiered preloading (`BOOT_CRITICAL` `"home"` + `IDLE_PREFETCH` `"search_explore"`/`"library"`), `HomeScreen`/`SearchScreen` (zero-query)/`LibraryScreen`/`ArtistScreen` (`artist_detail`)/`PlaylistScreen` (`playlist_detail`)/`NowPlayingScreen` (`player_overlays` low-frequency sheets only) SDUI hosting with native fallback, and `AdminDashboardScreen` `"SDUI"` diagnostics tab.

## Does not own

- Native `HomeScreen` fallback feed, `HomeBrain` shelves, `StreamifyNavigator` route definitions, or `SovereignGraphics` backdrop rendering (owned by `composeApp` / S16 / S24 / S25).

## Current truth

- All three runtime modules (`sdui-contract`, `sdui-core`, `sdui-compose`) target `android`, `jvm`, `wasmJs`, `iosArm64`, and `iosSimulatorArm64` in pure `commonMain`.
- `SduiRuntimeConfig` uses Edge CDN (`https://sdui.streamify.app/v1/screens/<screenId>.json`) with GitHub raw static fallback (jittered backoff) and pinned Ed25519 release public key verification (`PinnedManifestSignatureVerifier.PINNED_STREAMIFY_RELEASE_PUBKEY_HEX`) over domain-separated `streamify-sdui-envelope-v2` transcripts (`screenId` + `revision` bound).
- `SduiCryptoAdapter` uses `PureKotlinEd25519` (RFC 8032 + SHA-512) and pure-Kotlin SHA-256 across Android (API 26+), JVM, iOS, and WasmJS.
- `SduiEnvelopeVerifier` separates `VerifyMode.NETWORK_INGEST` (expiry + monotonic revision anti-rollback) from `VerifyMode.LOCAL_CACHE_BOOT` (Ed25519 + SHA-256 + `screenId` without offline clock/TTL rejection).
- `HomeScreen`, `SearchScreen` (`search_explore` zero-query), `LibraryScreen` (`library`), parameterized `ArtistScreen` (`artist_detail`) / `PlaylistScreen` (`playlist_detail`), and `NowPlayingScreen` (`player_overlays` low-frequency overlay sheets only—never the 60 Hz playback surface) render via `SduiScreenCoordinator` / `SduiHostedScreen` / `SduiPlayerOverlayHost` (3-runtime LRU memoization per `(screenId, revision, locale, subjectKey, entityKey)` with `cacheEpoch` reset guard, idempotent `ensureLoaded`, parallel `BOOT_CRITICAL` `coldBoot` alongside `StreamifyAuthManager.initAsync`, `INTERACTIVE_READY`-gated `warmRefresh` + `IDLE_PREFETCH` `"search_explore"`/`"library"` + `ON_DEMAND_CACHED` detail/overlay templates, mount-pinned revisions, per-screen kill switches, and pre-render `SduiCircuitBreaker.armRenderAttempt` / `withFrameNanos` `markRenderHealthy` crash protection), falling back to native UI on missing cache, verification failure, circuit-breaker poison, or kill-switch activation.

- `App.kt` yields 1 `withFrameNanos` frame after `SPLASH_PREMOUNT_SHELL` before mounting `MainAppContent` so `NavHost` + SDUI `HomeScreen` subcomposition do not stack onto the splash transition frame.
- Host-adapter seam (#631): `SduiHostAdaptersIntegrationTest` (composeApp commonTest) drives the real `KtorSduiNetworkAdapter` over `MockKtorClientFactory` → `SduiBundleStore` → real `SduiCryptoAdapter` verifier → `SduiScreenCoordinator`, with a frozen Ed25519-signed envelope fixture; valid envelopes persist and reach `Ready`, tampered signature/digest envelopes persist nothing and land on `Fallback`. Storage uses the adapter's in-memory (`dataStoreManager = null`) path.

<!-- doc-verified-against: ce77bd5bde2afdb8a9aa196149e20efeac868777 -->
