---
id: S04
title: Web/wasm shell
tier: shell
status: active
owner: platform-web
sources: [composeApp/src/wasmJsMain, room-wasm-stub/]
tests: []
---

# S04 — Web/wasm shell

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Browser target, wasm platform actuals, and the Room wasm stub used to keep common code compiling.

## Does not own

- Real Room persistence (S10 is Android/JVM); server bundle delivery (S21).

## Current truth

- wasmJs browser target is configured in `composeApp/build.gradle.kts`; it is a **browser/demo target** where `:data` is substituted with `:room-wasm-stub` (`WebKoin.kt` + `DemoCatalogLoader.kt`).
- `room-wasm-stub`'s `UUID.randomUUID()` generates RFC 4122 v4 UUIDs, `isOnUnmeteredNetwork()` fails safe to `false`, and `WasmFakeSyncOutboxRepository` persists pending/rejected outbox state in `localStorage`.
- `server/src/platform/bundle-gate.mjs` (`verifyMerkle`) fails closed when `.bundle.json` or `rootHash` is missing and verifies `manifest.rootHash` against the content-addressed directory name.
- Shared Compose navigation, motion, and reactive chrome use `:streamify-navigation` (S24, [ADR-012](../adr/ADR-012-streamify-navigation-module.md)), with `LocalFallbackBackHandler` bridging `WebBackHandlerRegistry`.

## Interfaces

- Browser → server bundle gate → Compose wasm UI.

## Decisions and specs

- None recorded.

## Known limits / debt

- Audio DSP is not implemented in the browser target.

## Refinement backlog

- State explicitly which features are browser-only no-ops.

<!-- doc-verified-against: 358012400edeb418f4cdcda0da281139abc10650 -->
