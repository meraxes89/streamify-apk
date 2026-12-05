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
  - `SduiScreenDocument`, `SduiSection`, 20-node `SduiNode` sealed hierarchy (layouts, atoms, composites, domain widgets, hybrid data nodes), `SduiAction`, `SduiExpr`, `SduiPatchDocument`, `SduiText`, `SduiA11ySpec`, `ShellConfig`, and `SignedEnvelope` (`schemaVersion = 1`).
- **Core Runtime (`:streamify-sdui-core`, package `com.streamify.sdui.core`)**:
  - Six KMP ports (`SduiCryptoPort`, `SduiStoragePort`, `SduiNetworkPort`, `SduiStringResPort`, `SduiTelemetryPort`, `SduiClockPort`).
  - `SduiBundleStore` (two-lane fetch, ETag `304` revalidation, blob cache), `SduiEnvelopeVerifier` (Ed25519 + SHA-256 + replay/skew guard), `SduiPreloader` (`coldBoot` + `warmRefresh`), `SduiValidator`, `SduiPatchEngine`, `SduiExprEvaluator`, `SduiTextResolver`, `SduiRuntimeStore` (three-tier state scopes), `SduiExperimentBucketer`, `SduiTriggerEngine`, `SduiCircuitBreaker`, `RateLimitedSduiTelemetry`, `SduiDiagnosticsCollector`, and `SduiRuntime`.
- **Compose Renderer (`:streamify-sdui-compose`, package `com.streamify.sdui.compose`)**:
  - `SduiComposePorts`, `SduiScreen`, `SduiOverlayHost`, `SduiSection`, `SduiNodeRenderer`, `SduiInteractiveWrapper`, `SduiPagerFooter`, `SduiHero`, `SduiDiagnosticsCard`, and exhaustive token mappers.
- **Studio CLI (`:tools-sdui-studio`, package `com.streamify.sdui.studio`)**:
  - Type-safe Kotlin DSL (`sduiScreen`), `CanonicalJson`, `SchemaDiff` (`schemaVersion - 1` backwards-compatibility checks), and Ed25519 `EnvelopeSigner` CLI.
- **`composeApp` Wiring (`com.streamify.sdui`)**:
  - Koin `sduiModule`, `SduiCryptoAdapter` (`expect`/`actual` Ed25519 + pure-Kotlin SHA-256), `DataStoreSduiStorageAdapter`, `KtorSduiNetworkAdapter`, `StreamifySduiComposePorts`, `SduiScreenCoordinator`, `App.kt` startup preloading, `HomeScreen` always-on SDUI host with native fallback, and `AdminDashboardScreen` `"SDUI"` diagnostics tab.

## Does not own

- Native `HomeScreen` fallback feed, `HomeBrain` shelves, `StreamifyNavigator` route definitions, or `SovereignGraphics` backdrop rendering (owned by `composeApp` / S16 / S24 / S25).

## Current truth

- All three runtime modules (`sdui-contract`, `sdui-core`, `sdui-compose`) target `android`, `jvm`, `wasmJs`, `iosArm64`, and `iosSimulatorArm64` in pure `commonMain`.
- `SduiRuntimeConfig` uses Edge CDN (`https://sdui.streamify.app/v1/screens/<screenId>.json`) with GitHub raw static fallback (jittered backoff) and pinned Ed25519 release public key verification (`PinnedManifestSignatureVerifier.PINNED_STREAMIFY_RELEASE_PUBKEY_HEX`) over domain-separated `streamify-sdui-envelope-v2` transcripts (`screenId` + `revision` bound).
- `SduiCryptoAdapter` uses `PureKotlinEd25519` (RFC 8032 + SHA-512) and pure-Kotlin SHA-256 across Android (API 26+), JVM, iOS, and WasmJS.
- `SduiEnvelopeVerifier` separates `VerifyMode.NETWORK_INGEST` (expiry + monotonic revision anti-rollback) from `VerifyMode.LOCAL_CACHE_BOOT` (Ed25519 + SHA-256 + `screenId` without offline clock/TTL rejection).
- `HomeScreen` renders `SduiScreen` + `SduiOverlayHost` via `SduiScreenCoordinator` (memoized per `(screenId, revision, locale, subjectKey)` with `cacheEpoch` reset guard, off-main `coldBoot`, staged `warmRefresh`, and pre-render `SduiCircuitBreaker.armRenderAttempt` / `withFrameNanos` `markRenderHealthy` crash protection), falling back to the native `HomeScreen` feed on missing cache, verification failure, circuit-breaker poison, or kill-switch activation.

<!-- doc-verified-against: 27c45a70e071c90abd4ebcfdbfc97cd38cfb28e1 -->
