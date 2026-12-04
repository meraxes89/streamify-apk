# `:streamify-sdui-core`

Pure-KMP runtime, validation, caching, pagination, and telemetry module (`com.streamify.sdui.core`).
See [Engineer Instructions](../SDUI_ENGINEER_INSTRUCTIONS.md). The upstream architecture docs
`docs/nano/reply10.md` / `docs/nano/reply10.1.md` are not committed on this branch; this README
carries the distilled authoritative contract for this module.

## Allowed Dependencies
- `:streamify-sdui-contract` + `kotlinx-coroutines-core` + `kotlinx-serialization-json`.
- **No** `java.io.File`, `android.*`, `synchronized(...)`, Compose UI, Room, or Koin. `Mutex` (and
  lock-free `Channel`s) for thread/coroutine safety; the mutex is never held across port calls.

## Ports (`ports/SduiPorts.kt`) — implemented later in `composeApp`
| Port | Purpose |
|---|---|
| `SduiCryptoPort` | Ed25519 verify (raw 64-byte signatures) + SHA-256 hex |
| `SduiStoragePort` | 3-tier scoped KV (`DEVICE_PERSISTED`/`PROFILE_PERSISTED`) + verified-bundle blob cache |
| `SduiNetworkPort` | single fetch with `ETag` revalidation (`SduiFetchResult` 200/304/…) |
| `SduiStringResPort` | resolve `SduiText.ResKey` against native `strings.xml` per locale |
| `SduiTelemetryPort` | emit `SduiDiagnosticEvent` |
| `SduiClockPort` | epoch ms for TTL, triggers, backoff and rate limiting |

## Components
- **`SduiValidator`** — every wire limit and trust rule: `maxSections <= 60`, `maxTreeDepth <= 8`,
  `maxTotalNodes <= 600`, `maxPayloadBytes <= 256 KiB`, expr/predicate depth `<= 5`, id grammars
  (`SduiIds`), state-ref legality (declared / `exp.*` / `item.*` — item refs only inside
  `LocalDataBoundList.itemTemplate`), `https://` + deep-link allowlist (exact or `star`-prefix),
  icon-only interactive `contentDescription` gate, pagination ranges, experiment/trigger/table
  sanity; `validatePatch` validates the **post-state** (apply-then-validate, mapped to patch paths).
- **`SduiExprEvaluator` + `SduiValue`** — closed-AST evaluation with soft-failure semantics
  (numeric promotion `Long`→`Double`, string concat via left operand, deep equality where
  `IntNum(1) == DoubleNum(1.0)`, div/mod-by-zero → `Null`, predicates fail **closed**); internal
  depth guard as defense in depth.
- **`SduiTextResolver` + `SduiPluralRules`** — BCP-47 fallback chain (exact → case-insensitive →
  primary subtag → `en` → single entry), CLDR cardinal rules for ~20 languages (integer counts),
  `{0}`/`{count}` substitution, FSI/PDI (`\u2068…\u2069`) bidi isolation around every interpolated
  argument, `TableRef` document-table resolution with cycle guard.
- **`SduiRuntimeStore`** — 3-tier state: ephemeral in memory, persisted scopes write-through to
  `SduiStoragePort` (`sdui.state.<ref>`), `StateFlow` snapshots, `exp.*` auto-refs, item-scope
  `SduiEvalScope` (`item.<path>` resolved against the current data item).
- **`SduiPatchEngine`** — immutable document patching (`INSERT_AFTER`/`REPLACE_SECTION`/
  `REMOVE_SECTION`/`UPDATE_STATE`/`AppendSectionItems`); validate-then-apply, atomic re-validation
  of the post-state, `UpdateState` entries returned for the caller to route through the store.
- **`SectionPaginationState<T>`** — generation-guarded single-flight pagination actor: fling-safe
  (`DuplicateInFlight`), filter-change safe (`Superseded` on stale generation), capped exponential
  backoff (500 ms → 8 s) with `canRetryNow`, page budget (`maxPages`), `shouldPrefetch`.
- **`SduiExperimentBucketer`** — deterministic `fnv1a64` (UTF-16 code units) over
  `salt|name|subject` → 10 000 buckets, cumulative-weight variant assignment; stickiness is the
  caller's persisted `exp.<name>` state ref.
- **`SduiTriggerEngine`** — event match + predicate conditions + `cooldownMs` / rolling-24 h
  `maxPerDay` / `minSessionGapMs` frequency caps, persisted per trigger id (`DEVICE_PERSISTED`),
  `reset()` for "Reset Promos & Nudges".
- **`SduiEnvelopeVerifier`** — Ed25519 envelope verification: algorithm/key allowlist, SHA-256
  payload digest, clock-skew window (`timestampMs`…`expiresAtMs`/default TTL), bounded nonce
  replay set; `verifyFastIntegrity` is the cold-boot SHA-only fast path.
- **`HotBundleMemoryCache` / `SduiBundleStore` / `SduiPreloader`** — LRU hot cache; two-lane fetch
  (Cloudflare primary → server-rs fallback on transport failure/5xx, `ETag` 304 handling, verify →
  decode → persist verified blob `sdui.bundle.<screenId>`); `coldBoot` warms the hot cache from
  disk with SHA fast-path integrity (no network, no Ed25519), `warmRefresh` for background lanes.
- **`RateLimitedSduiTelemetry`** — non-blocking `emit` (bounded `Channel.trySend`), pump coroutine
  applies token bucket (capacity/min continuous refill) + `type|screenId|message` dedupe window;
  `stats()` for diagnostics.
- **`SduiCircuitBreaker`** — `(screenId, bundleRevision, appVersionCode)`-scoped failure counter
  (persisted index `sdui.breaker.index`); `onAppVersionChanged` un-poisons older builds so a
  poisoned revision never bricks later releases.
- **`SduiDiagnosticsCollector` / `SduiDiagnosticsSnapshot`** — hot-cache + cached-bundle +
  telemetry stats + poisoned revisions + bounded recent-event ring; consumed by the compose
  `SduiDiagnosticsCard`.
- **`SduiRuntime`** — thin integration seam: `create(...)` hydrates state and materializes sticky
  experiments; `isVisible` / `resolveText` / `applyPatch` (+ `documentFlow`) for the renderer.

## Tests (`src/commonTest/`) — 210 tests
In-memory fakes for all six ports; per-component suites including: the 50-way concurrent fling
race (exactly one fetch), mid-flight generation bump (`Superseded`), backoff schedule 500→8000 ms,
CLDR tables, BCP-47 fallback chains, bidi isolation, breaker un-poisoning across `appVersionCode`,
two-lane failover + 304 handling, cold-boot SHA fast path (tampered payload skipped), validator
rule matrix (every `SduiValidationIssue`), patch atomicity, sticky experiments, and the
telemetry token-bucket/dedupe behavior.

## Building
Pre-integration standalone (module-local [settings.gradle.kts](settings.gradle.kts) mirroring the
root catalog and project paths; requires an Android SDK for the `android` target — `jvmTest` runs
on any JDK):

```bash
cd streamify-modules/sdui-core && ../../gradlew jvmTest
```

Post-integration suggested root include:

```kotlin
include(":streamify-sdui-core")
project(":streamify-sdui-core").projectDir = File(streamifyDir, "sdui-core")
```
