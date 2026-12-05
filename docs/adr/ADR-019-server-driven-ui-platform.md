---
id: ADR-019
title: Four-module Server-Driven UI (SDUI) platform with Ed25519 TUF-Lite verification and native fallback
status: Accepted
date: 2026-12-04
verified: 2a698ae087e1c08adeaa8bb80e69bb0cc44a9c2a
---

# ADR-019: Server-Driven UI (SDUI) platform

## Context

Streamify ships across Android, Vivo Android, Desktop JVM, iOS, and WasmJS. Delivering dynamic home layouts, editorial banners, and hybrid `HomeBrain` shelves without waiting for binary store releases requires a cross-platform SDUI runtime with strict cryptographic integrity, zero platform leakage into shared logic, and guaranteed fallback to native UI if any remote bundle is unavailable or invalid.

## Decision

1. **Split SDUI into four isolated modules (`S26`)**:
   - `:streamify-sdui-contract`: Pure KMP serializable models, 20-node `SduiNode` hierarchy, tokens, `SduiAction`, `SduiExpr`, `SduiPatchDocument`, and `SignedEnvelope`.
   - `:streamify-sdui-core`: Pure KMP runtime (`SduiBundleStore`, `SduiEnvelopeVerifier`, `SduiPreloader`, `SduiValidator`, `SduiPatchEngine`, `SduiCircuitBreaker`, `SduiTriggerEngine`, `SduiRuntime`) communicating with `composeApp` solely via six `*Port` interfaces.
   - `:streamify-sdui-compose`: Pure KMP Compose Multiplatform renderer (`SduiScreen`, `SduiOverlayHost`, `SduiDiagnosticsCard`) communicating with `composeApp` via `SduiComposePorts`.
   - `:tools-sdui-studio`: JVM CLI and Kotlin DSL for authoring, validating, schema-diffing, and Ed25519-signing bundles.
2. **Enforce TUF-Lite Ed25519 + SHA-256 verification**: Every network bundle uses Edge CDN (`sdui.streamify.app`) with GitHub raw static fallback (`SduiRuntimeConfig`), verified via pure-Kotlin RFC 8032 `PureKotlinEd25519` against the pinned Ed25519 public key over domain-separated `streamify-sdui-envelope-v2` transcripts (`screenId` + `revision` bound), with separate `VerifyMode.NETWORK_INGEST` and `VerifyMode.LOCAL_CACHE_BOOT` modes.
3. **Always-on `HomeScreen` with deterministic native fallback**: `SduiScreenCoordinator` memoizes `SduiRuntime` per `(screenId, revision, locale, subjectKey)`, arms a persisted pre-render crash strike via `SduiCircuitBreaker.armRenderAttempt` (cleared only after `withFrameNanos` commits), stages `warmRefresh()` updates without mid-scroll disruption, and renders `SduiScreen` when ready—otherwise rendering the native `HomeScreen` feed with zero blocking UI.

## Consequences

- `composeApp` adapters (`com.streamify.sdui`) remain thin and testable via `commonTest` fakes.
- `AdminDashboardScreen` exposes a dedicated `"SDUI"` diagnostics tab (`SduiDiagnosticsCard`) with cache and trigger-engine reset controls.
- Any bundle failing validation or runtime checks trips `SduiCircuitBreaker` and transparently restores native `HomeScreen` rendering.

## Compliance

- Enforced by `verify_docs.py`, `SduiAdaptersTest`, `StreamifySduiComposePortsTest`, `SduiHomeFallbackTest`, and module test suites in `:streamify-sdui-contract`, `:streamify-sdui-core`, `:streamify-sdui-compose`, and `:tools-sdui-studio`.
