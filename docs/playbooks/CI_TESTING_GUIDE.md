# CI/CD Testing & Chaos Suite Workflow

This document outlines how the **Unified CI Pipeline** (the hub-and-spoke DAG
in `.github/workflows/ci.yml`) and its companion lanes execute automated
tests across Kotlin Multiplatform (Android/JVM/wasmJs), the Rust relay
server, and the Supabase backend — and where to locate the aggregated test
logs. **Read this before attempting to reproduce a test failure locally.**

> TRUTH-02 (2026-11): this guide previously described the retired
> monolithic workflow (deleted 2026-10-27, `git log` has the history).
> Every table below is verified against the live workflow files.

## How the Unified Pipeline Works

**Trigger:** every pull request to `main`, every merge-queue entry, every
push to `main`, plus a `workflow_dispatch` escape hatch (GitHub
occasionally drops pull_request events; a manual dispatch run evaluates
the same matrix and satisfies the same required check).

### Tier 1 — Fast-Fail Preflight (ubuntu, ~2 min)

`preflight` (job name: "Preflight"):

1. **gitleaks secret scan** — blocking, at t=0, full commit range
   (SEC-05).
2. **Docs-vs-reality lint** — workflow badges, release-tag links,
   relative doc links, stale-workflow claims, and checked-ledger file
   claims are grepped against the tree
   (`scripts/docs_ledger_check.py`, TRUTH-02).
3. **Documentation integrity gate** — markdown link targets, the
   S01–S27 system-page contract (frontmatter, index coverage, source
   paths), and `doc-verified-against` pin ancestry
   (`scripts/verify_docs.py`).
4. **Canonical resolver integrity check (P5-A)** — the feishin resolver
   tree's existence, provenance headers, imports, and the
   `getStreamUrl`/`recentResolveLog` contract
   (`scripts/check_feishin_resolver.py`).
5. **dorny/paths-filter impact analysis** — decides which Tier-2 spokes
   run (core / android / desktop / wasm / graphics / supabase /
   packaging); on non-PR events the full matrix always runs (fail-safe:
   a queue entry must never under-test).

### Tier 2 — Domain Spokes (parallel, reusable workflows)

| Spoke | Workflow | What runs |
|---|---|---|
| **Android Matrix** | `_ci-android.yml` | `jvm-unit`: `:androidApp:testDebugUnitTest` + `:composeApp:testAndroidHostTest` (shared `commonTest` cases gate Android PRs too, #615; host tests enabled via `withHostTest` in `composeApp/build.gradle.kts`; with `-PskipExternalNativeBuild=true`) + `:streamify-media-hal:testAndroidHostTest` (#619 Phase 4) + `:streamify-supabase:testAndroidHostTest` (#622 Phase 5, `withHostTest` in `streamify-modules/supabase/build.gradle.kts`) + `:streamify-lyrics-slyr:testAndroidHostTest` + `:streamify-search-core:testAndroidHostTest` + `:streamify-amazon-catalog:testAndroidHostTest` (#625 Phase 7; host tests enabled via `withHostTest` in each module's `build.gradle.kts`) + `:streamify-playback-contract:testAndroidHostTest` + `:streamify-playback-core:testAndroidHostTest` + `:streamify-playback-session:testAndroidHostTest` (S06/S12 playback modules, #648/#649/#650) + `:data:jvmTest` (core data suites incl. `StreamUrlRefreshPolicyTest`, #663 Phase 1 — the suite lives in data's `jvmTest` source set, so `jvmTest` is the executing task here) + `:media3:testDebugUnitTest` (`Media3SlotDriverLogicTest` for patch `0042`, #663 Phase 2); the modules' test reports upload on failure; `apk`: debug + release `assemble*` universal 2-ABI APK with keystore decode, integrity verification, artifact upload |
| **Desktop Matrix (Linux/Windows/macOS)** | `_ci-desktop.yml` | per-OS lanes: `:composeApp:jvmTest`, `:streamify-home-brain:jvmTest`, `:streamify-sdui-contract/core/compose:jvmTest`, `:streamify-sdui-compose:jvmTest`, `:tools-sdui-studio:test`, `:streamify-media-hal:jvmTest` (#619 Phase 4), `:streamify-supabase:jvmTest` (#622 Phase 5 — the sync-engine client MockEngine round-trip suites), `:streamify-lyrics-slyr:jvmTest`, `:streamify-search-core:jvmTest`, `:streamify-amazon-catalog:jvmTest` (#625 Phase 7), `:streamify-playback-contract:jvmTest` + `:streamify-playback-core:jvmTest` + `:streamify-playback-session:jvmTest` (S06/S12 playback modules, #648/#649/#650), `:media-jvm:test` (#658 Phase 2D — the `LibMpvSlotDriver` mapping/reconciliation suites); `package_installers` mode adds `:desktopApp:packageReleaseDistributionForCurrentOS` (deb/rpm/msi/dmg) and the size-budget verification; failed-test details are printed and reports uploaded on failure |
| **Wasm Web** | `_ci-wasm.yml` | `:composeApp:compileKotlinWasmJs` + `wasmJsProcessResources`, `:composeApp:wasmJsBrowserDistribution`, demo catalog fetch, precompression, archive upload |
| **Graphics Engine (S24)** | `_ci-graphics.yml` | `:streamify-modules:streamify-graphics:assemble` (all KMP targets) + TierGovernor unit tests + iOS klib compiles; `testSoftwareRasterFallback` dedicated-JVM gate (`LIBGL_ALWAYS_SOFTWARE=1`); Kyant parity bitmaps; `ios-native-graphics` macOS lane runs `iosSimulatorArm64Test` |
| **iOS Distribution** | `_ci-ios.yml` | macOS runner: `:composeApp:linkReleaseFrameworkIosArm64` + `linkReleaseFrameworkIosSimulatorArm64`, artifact packaging (`build_xcframework` input drives the cargo/lipo framework build); release-mode distribution archive |
| **Supabase RLS hardening** | (inline in `ci.yml`) | `00_test_shim.sql` + `schema.sql` + `01_grants.sql` + `rls_test.sql` against a pgvector/pg16 container (SEC-10), then full migration replay with `02_migration_chain_replay.sql`, `03_sync_v5_rpc_tests.sql`, `04_trust_boundaries.sql`, `05_catalog_metadata_guards.sql`, `06_sync_v5_catalog_and_contribute.sql` (#615) on a clean DB, all with `ON_ERROR_STOP=1` |

Additional quality lanes alongside the spokes:

* **Rust relay (server-rs)** — `ci-server-rs.yml`: `cargo clippy
  --workspace --all-targets -- -D warnings`, `cargo test --workspace
  --all-targets`, release builds for `x86_64-unknown-linux-gnu` and
  `aarch64-linux-android` (Termux), SABR wirecap parity vs
  `googlevideo` protos, and the black-box
  `server-rs/tests/contract/api-contract.test.js` suite.
* **Sync Governance (S23)** — `sync-governance-s23.yml`: sync-contract
  manifest validation, migration naming, core-boundary guardrails,
  KMP RPC parity with `sync-contract-v5.json`, and v5 migration replay
  + SQL RPC tests on a pgvector container.

Spokes are skipped (never missing) when their subtree is untouched — a
skipped spoke reports `skipped`, which the gate folds as pass.

### Tier 3 — The One Required Check

`ci-gate` (**"CI gate (blocking)"**) is the ONLY required status check
in branch protection: it passes on success or skipped, fails loudly on
failure/cancelled. One required check means zero
"Expected — Waiting for status" deadlocks, no matter how the spoke set
changes.

### Companion lanes

* **CodeQL** (`codeql.yml`) — advisory only: source-level extraction,
  no build, can never deadlock the merge queue.
* **Nightly Deep Matrix** (`nightly-deep-matrix.yml`, schedule +
  dispatch only): `android-connected` — the TEST-01 connected lane, one
  API-34 x86_64 emulator on a KVM-enabled ubuntu runner running
  `connectedDebugAndroidTest` (this replaced the three never-bootable
  macOS emulator legs, TRUTH-01c); the `aggregate` job consolidates the
  logs and pushes them to the `testing-log` branch.
* **Manual Test Builds** (`manual-builds.yml`) — dispatch-driven
  on-demand builds.
* **Notifications GitOps (RFC-007)** (`notifications-gitops.yml`) —
  signed notification manifest verification and push.
* **Sync Governance (S23)** (`sync-governance-s23.yml`) — pull_request
  gate for the sync contract, core boundary, and SQL RPC suites (see above).
* **release.yml** — `v*`-tag releases from the protected `release`
  environment (GOV-05): dispatches the Android/wasm/desktop spokes in
  release mode and emits SHA256SUMS.
* Aux: `labeler.yml` (PR labeling), `gemini.yml` (Gemini Contributor),
  `build-public-prior.yml` (SPRA public prior asset).

## The shared deterministic test harness (#615)

`composeApp/src/commonTest/kotlin/com/streamify/testing/` is the shared
harness for the repository-wide testing initiative (Phase 2 of 10): a
minimal set of deterministic fakes that Phase 3–10 feature suites reuse
instead of re-mocking ad hoc. It ships with the dependencies
`commonTest` already provides (`kotlin.test`, `kotlinx-coroutines-test`,
`ktor-client-mock`) — no new dependency.

| Harness piece | File | Replaces |
|---|---|---|
| `TestClock` / `FakeTimeProvider` | `TestClock.kt` | `Clock.System.now()` / `System.currentTimeMillis()` reads and per-suite anonymous `BrainClock` objects; wall and monotonic counters advance only when the test drives them |
| `TestDispatchers` / `MainDispatcherRule` | `TestDispatchers.kt` | per-suite `Dispatchers.setMain` boilerplate; one scheduler for `runTest` and Main |
| `MockKtorClientFactory` | `MockKtorClientFactory.kt` | ad-hoc `MockEngine { respond(...) }` handlers; adds route matching, request capture and JSON fixture helpers, and fails loudly on unmatched routes |
| `FakeSettingsStore` / `FakePreferences` | `FakeSettingsStore.kt` | disk-backed DataStore/SharedPreferences in state tests; in-memory typed map with a StateFlow view |
| `FakePlaybackPort` / `FakeQueueController` | `FakePlaybackPort.kt` | live Media3/libmpv players at the composeApp ↔ playback boundary; implements `MainPlaybackBridge` + `SduiPlaybackStatePort` with call recording |
| `FakeImageBitmap` | `FakeImageBitmap.kt` | `ImageBitmap(w, h)` allocation (throws "not mocked" on the stub `android.jar` under `testAndroidHostTest`); pixel-less double for size/identity logic (handoff gates, mesh-cache keys), transparent-black pixels |

Contract: zero `Thread.sleep`, zero real network calls, zero wall-clock
dependencies — anything time- or dispatcher-dependent goes through the
fakes above. The smoke suite (`TestHarnessSmokeTest.kt`) pins the harness
contract and runs under both `:composeApp:jvmTest` (desktop lane) and
`:composeApp:testAndroidHostTest` (Android lane).

Host-lane graphics rule (#615): `testAndroidHostTest` executes against the
stub `android.jar`, so `commonTest` must not allocate real platform
graphics — `Bitmap.createBitmap` and `Path`/`PathMeasure` throw
"not mocked" there. Size/identity-only bitmap logic uses `FakeImageBitmap`
above and runs on both lanes; cases that genuinely sample pixels or paths
(`PlayerTransportMotionGraphicsTest`) live in `src/jvmTest`, where the Skia
actuals run the same `commonMain` code. Both lanes feed the blocking CI
gate, so moved cases still fail the build on regression — never exclude or
skip a case to make a lane green.

### Phase 3 suites (#618)

Phase 3 of the initiative layers four suites on top of the harness:

| Suite | Lane | What it locks down |
|---|---|---|
| `UpdateResolverTest` (`commonTest/.../data/update/`) | both | the 3-tier update ladder end to end through `MockKtorClientFactory` routes: T1 CDN manifest (with cache-bust bucket check), T2 redirect tag-probe repair + `TagOnly` fallback, T3 REST fallback asset mapping / `304` short-circuit / circuit breaker on 403, nightly-vs-official precedence, `requireSignature` rejection |
| `Ed25519ManifestSignatureVerifierJvmTest` (`jvmTest`) | desktop | Ed25519 parity with a JDK-generated keypair: valid verifies; tampered payload, wrong key, truncated, and non-hex signatures fail closed; the pinned wrapper gates blank inputs |
| `ViewModelModuleGraphTest` + `NetworkCoreModuleGraphTest` (`jvmTest/.../di/`) | desktop | static DI graph traversal via koin-test `Module.verify()` with the core/streamify-modules external surface as the allowlist (no instantiation); `networkCoreModule`'s named root client and pool/dispatcher sharing |
| `ColdStartGateTest` (extended, `commonTest`) + `ExpectActualDesktopContractTest` + `UrlDispatchPolicyTest` edge cases | both | concurrent `advanceTo` races never regress the boot stage; desktop `expect/actual` contracts (folder-path shape, `isOnUnmeteredNetwork` constant, wallpaper-dynamic-color off); URL dispatch case-insensitivity, trim, and lookalike-scheme anchoring |

The DI graph test adds one test-only dependency: `io.insert-koin:koin-test-jvm`
(BOM-aligned with the app's Koin), whose `Module.verify()` is the official
static constructor-closure check; the rationale lives in
`composeApp/build.gradle.kts`'s `jvmTest` block.

Phase 5 of the initiative (#622) locks down the Sync v5 engine and the
Supabase client adapters — all deterministic (`FakeRpcExecutor`,
`InMemorySyncV5Store`, the `SupabaseClient.setTestingEnvironment` MockEngine
seam, injected `nowMs` clocks; zero real network, zero wall clock):

| Suite | Lane | What it locks down |
|---|---|---|
| `FractionalIndexTest` + `SyncWriteGuardAndLifecycleTest` (`composeApp` `commonTest/.../sync/v5/`) | both | Base-62 ordering invariants (strict between-bounds bytewise, head/tail/adjacent insertion monotonicity, jitter determinism, rebalance + threshold, `isValid` shape rules); `StreamifyRemoteApplyContext` propagation; session-epoch monotonicity across auth/sign-out/account-switch/backup-restore fences; the `CoreSyncBridge` normalization + ack-keyed deletion boundary |
| `DeviceSessionRegistrarAndLeaseTest` + `SessionSecurityGuardTest` (`.../sync/v5/planec/`) | both | registration retry after failed/non-OK RPCs (throttle never burns), `force`/`reset`, hidden-web-tab TTL cadence, failed-heartbeat freeze, stop-on-failure reset, `setViewingConnect` precedence; `DEVICE_REVOKED` event broadcast + once-per-session teardown + re-arm |
| `LocalRepairBackoffStoreTest` + `PeerSyncBridgeTest` (`.../sync/v5/planed/`, `planef/`) | both | 1h/24h/7d backoff tiers, circuit-breaker decay + non-shrinking trips, bounded-LRU eviction; the three peer-transfer modes, duplicate skipping, clone-only outbox enqueueing, playlist UUID remapping, strictly ascending sort keys, forbidden-identity-key filtering |
| `SearchHistoryAndWrappedCoordinatorTest` (`.../sync/v5/planeb/`) | both | search queue coalescing, mid-drain failure retention, tombstone timestamp comparison, full-reset replacement; Wrapped checksum dedup / force bypass / `applied=false` retryability |
| `SupabaseLibrarySyncClientTest`, `SupabaseFriendSyncClientTest`, `SupabaseWrappedSyncClientTest` (`streamify-modules/supabase` `commonTest/`) | both | legacy HTTP clients through the MockEngine seam: paginated `user_likes` fetch with bearer headers, 5xx → `Result.failure`, signed-out no-ops, presence+profiles join filtering, deterministic Wrapped event UUIDs + duration clamps, `applied=false`/foreign-user upload gates |

## Where are the Test Logs?

The nightly `aggregate-and-publish-logs` job consolidates the
connected-Android emulator results into a dedicated orphan branch:

* **Branch:** `testing-log`
* **Historical Run Log:** `runs/test-run-{RUN_NUMBER}.log`
* **Latest Aggregated Log:** `latest.log`

PR-time failures (the common case) are read directly off the failed
job's log on the Actions run page — no aggregation branch involved.

## Instructions for AI Agents / Developers

If a test run fails in CI, **do not attempt to run slow full-suite
emulators or extensive builds locally first**. Follow these steps:

1. **Read the failing job's log on GitHub** (the Actions run page).
   Assertion-level failure messages are the primary debugging surface —
   the lanes deliberately do not run `-quiet`.
2. **For nightly-lane failures, fetch the testing logs branch:**
   ```bash
   git fetch origin testing-log
   git checkout origin/testing-log
   cat latest.log
   ```
3. **Inspect a specific lane** (e.g. the connected-Android run):
   ```bash
   grep -A 30 "test-run" latest.log
   ```
4. **Switch back, fix, and push:**
   ```bash
   git checkout main   # or your feature branch
   ```
   Apply the targeted fix in the relevant Kotlin, Rust, or SQL module,
   commit, and push. CI re-evaluates.

### Reproducing a spoke locally (cheap subset)

The spokes map one-to-one onto Gradle/cargo targets so you can reproduce
a failure without the emulator or full matrix:

```bash
./gradlew :androidApp:testDebugUnitTest :composeApp:testAndroidHostTest \
  :streamify-media-hal:testAndroidHostTest \
  :streamify-supabase:testAndroidHostTest \
  :streamify-playback-contract:testAndroidHostTest \
  :streamify-playback-core:testAndroidHostTest \
  :streamify-playback-session:testAndroidHostTest \
  :data:jvmTest :media3:testDebugUnitTest              # _ci-android jvm-unit
./gradlew :composeApp:jvmTest :streamify-home-brain:jvmTest \
  :streamify-sdui-contract:jvmTest :streamify-sdui-core:jvmTest \
  :streamify-sdui-compose:jvmTest :tools-sdui-studio:test \
  :streamify-media-hal:jvmTest :streamify-supabase:jvmTest \
  :streamify-playback-contract:jvmTest :streamify-playback-core:jvmTest \
  :streamify-playback-session:jvmTest \
  :media-jvm:test                                        # _ci-desktop lanes
./gradlew :composeApp:compileKotlinWasmJs              # _ci-wasm fast check
./gradlew :streamify-modules:streamify-graphics:assemble  # _ci-graphics assemble
(cd server-rs && cargo test --workspace --all-targets)  # ci-server-rs quality
```

The Supabase SQL suite needs a throwaway `pgvector/pgvector:pg16`
container — the exact sequence is in
[supabase/sql/tests/README.md](../../supabase/sql/tests/README.md).

By following this workflow, you save compute cycles, protect device
battery/thermals, and diagnose failures with exact traces directly
from CI.
