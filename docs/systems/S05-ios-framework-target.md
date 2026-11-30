---
id: S05
title: iOS framework target
tier: shell
status: active
owner: platform-ios
sources: [composeApp/src/iosMain]
tests: []
---

# S05 — iOS framework target

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- iOS framework binary configuration (`iosArm64`, `iosSimulatorArm64`) and platform actuals.

## Does not own

- Apple audio session implementation; DSP (S08) is Android/desktop only.

## Current truth

- Framework is produced from composeApp; no separate iOS app shell lives in this repo.
- Shared Compose navigation, motion, and reactive chrome use `:streamify-navigation` (S24, [ADR-012](../adr/ADR-012-streamify-navigation-module.md)), with `LocalFallbackBackHandler` bridging `PlatformBackHandler`.

## Interfaces

- Framework → host app → platform APIs.

## Decisions and specs

- Spec: [MULTIPLATFORM_PLAN_27_10.MD](../architecture/MULTIPLATFORM_PLAN_27_10.MD)

## Known limits / debt

- Core playback (`ExpectMediaHandler.ios.kt`) and several core crypto/scraper actuals in `core/` remain `TODO()` until an iOS host shell + AVPlayer bridge is implemented.
- `DolbySpatialManager.ios.kt` and `UnmeteredNetwork.ios.kt` fail safe (`false`) rather than fabricating Atmos/head-tracking or unmetered network support.
- `withSyncApplying()` on iOS is `EmptyCoroutineContext` until a common `SyncApplying` context key is exposed outside `core/`.

## Refinement backlog

- Document the real iOS capability surface once an app shell exists.

<!-- doc-verified-against: 358012400edeb418f4cdcda0da281139abc10650 -->
