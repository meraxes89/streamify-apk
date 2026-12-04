# `:streamify-sdui-core`

Pure-KMP runtime, validation, caching, pagination, and telemetry module (`com.streamify.sdui.core`).
See [Engineer Instructions](../SDUI_ENGINEER_INSTRUCTIONS.md). The upstream architecture docs
`docs/nano/reply10.md` / `docs/nano/reply10.1.md` are not committed on this branch; this README
carries the distilled authoritative contract for this module.

## Allowed Dependencies
- `:streamify-sdui-contract` + `kotlinx-coroutines-core` + `kotlinx-serialization-json`.
- **No** `java.io.File`, `android.*`, `synchronized(...)`, Compose UI, Room, or Koin. Use `Mutex` for thread/coroutine safety.

## Ports to Define (Implemented Later in `composeApp`)
- `SduiCryptoPort` (Ed25519 verify + SHA-256 hex)
- `SduiStoragePort` (read/write scoped blobs for `DEVICE_PERSISTED` / `PROFILE_PERSISTED` & verified disk bundles)
- `SduiNetworkPort` (fetch bundle/manifest/patch with `ETag`)
- `SduiStringResPort` (resolve `SduiText.ResKey` against native `strings.xml`)
- `SduiTelemetryPort` (emit `SduiDiagnosticEvent`)
- `SduiClockPort` (epoch ms for TTL, triggers, and rate limiting)

## Responsibilities
- `SduiValidator`: `maxSections <= 60`, `maxTreeDepth <= 8`, `maxTotalNodes <= 600`, `maxPayloadBytes <= 256 KB`, `SduiExpr` depth `<= 5`, `https://` + `DeepLinkAllowlist` validation, and icon-only interactive a11y `contentDescription` check.
- `SduiExprEvaluator` & `SduiTextResolver` (BCP-47 fallback, CLDR plurals, `\u2068...\u2069` bidi isolation).
- `SduiBundleStore`, `HotBundleMemoryCache`, `SduiPreloader` (`warmBootAsync`, cold-boot SHA-256 fast path).
- `SduiRuntimeStore`, `SduiPatchEngine`, and generation-guarded single-flight `SectionPaginationState` actor.
- `SduiExperimentBucketer` (`fnv1a64`) & `SduiTriggerEngine` (local frequency caps & cooldowns).
- `RateLimitedSduiTelemetry` + `(screenId, bundleRevision, appVersionCode)`-scoped circuit breaker (`poisonedRevisions`) + `SduiDiagnosticsSnapshot`.

## Required Tests (`src/commonTest/`)
- Unit tests with in-memory fake ports for every component above (including pagination fling/filter-race tests and circuit-breaker `appVersionCode` un-poisoning).
