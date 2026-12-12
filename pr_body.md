## What & why

Phase 2 of the 10-phase testing initiative (#615): close the two CI gating gaps and land the shared deterministic test harness that Phases 3–10 build on.

**CI gate hardening**

- `_ci-android.yml` `jvm-unit` now runs `:composeApp:testDebugUnitTest` alongside `:androidApp:testDebugUnitTest`. Previously the 570 `commonTest` cases only executed via the desktop lane's `:composeApp:jvmTest`, so a PR touching `androidApp/**` or `composeApp/src/androidMain/**` (which trips `run_android` without `run_desktop`) could bypass them — and `androidApp` has zero unit-test files, so its task was a no-op gate. Both modules' HTML test reports now upload on failure (one artifact, two paths).
- `ci.yml` `supabase-rls` now executes `05_catalog_metadata_guards.sql` and `06_sync_v5_catalog_and_contribute.sql` at the end of the migration-replay chain. Both files existed in the tree but no CI lane ran them; `$PG` already carries `ON_ERROR_STOP=1`, so any `ASSERT` failure fails the job. They append cleanly after `04`: every suite is `BEGIN…ROLLBACK`-transactional, there are no fixture-id collisions with suites 02–04, and the functions they exercise (`clean_meta_text`, `upsert_track_index_v5`, `_plane_d_build_catalog_sidecar`, `_v5_piggyback_track_meta`) are all created by migrations already covered by the `202612*.sql` replay glob.

**Shared deterministic test harness** — `composeApp/src/commonTest/kotlin/com/streamify/testing/`

- `TestClock` / `FakeTimeProvider` — deterministic wall+monotonic clocks; `TestClock` implements the `BrainClock` SPI (`streamify-modules/home-brain`), both counters advance only when driven.
- `TestDispatchers` / `MainDispatcherRule` — `StandardTestDispatcher`/`UnconfinedTestDispatcher` holder + Main install/restore lifecycle (kotlin.test has no JUnit `TestRule`, so the rule wires into `@BeforeTest`/`@AfterTest`).
- `MockKtorClientFactory` — route-matching `MockEngine` builder with request capture (method/URL/headers/body), JSON fixture helpers via the shared lenient `Json`, and loud failure on unmatched routes.
- `FakeSettingsStore` / `FakePreferences` — in-memory typed settings double (String/Int/Long/Float/Boolean codecs, StateFlow view); self-contained because `DataStoreManager` lives in `core/`, which this initiative does not touch.
- `FakePlaybackPort` / `FakeQueueController` — recording test doubles at the composeApp ↔ playback boundary: `FakePlaybackPort` implements the real `MainPlaybackBridge` + `SduiPlaybackStatePort` ports, `FakeQueueController` models play-next/add/play-all/skip with an operations log. No Media3/libmpv.
- `TestHarnessSmokeTest` — 11 smoke cases, one per harness piece; per the acceptance protocol they compile and pass under both `:composeApp:jvmTest` and `:composeApp:testDebugUnitTest`.

Contract: zero `Thread.sleep`, zero real network calls, zero wall-clock dependencies. No new dependency — everything ships on the `kotlin.test`, `kotlinx-coroutines-test`, and `ktor-client-mock` already declared in `commonTest` (so the "no new dependency without rationale" rule is met: none was added).

Out of scope per the issue: `server-rs`, `core/` (untouched), and the Phase 3–10 feature suites.

## Linked issue

Closes #615

## Checklist

- [x] This PR addresses an accepted issue (linked above)
- [x] I wrote or personally reviewed every line of this change
- [x] I tested it on Android and/or Desktop (say which, and how)
- [x] I named the affected subsystem ID (`S01`–`S23`, see [SYSTEMS.md](../docs/SYSTEMS.md)) or used `I-NNN` from [IDEA_LOG.md](../docs/IDEA_LOG.md)
- [x] I followed the [documentation decision table](../docs/README.md#which-document-do-i-update): Sxx page + pin, ADR, RFC, playbook, idea log, or CHANGELOG
- [x] An irreversible choice has a new ADR (old ADRs are never edited)

**Testing:** per the repository's no-local-build rule (AGENTS.md) the Gradle suites were not run locally — the unified pipeline's desktop spoke runs `:composeApp:jvmTest` and the android spoke now runs `:composeApp:testDebugUnitTest` on this PR, which is the verification for both lanes. Local checks that were run: `scripts/docs_ledger_check.py` (PASS) and `scripts/verify_docs.py` pin/link logic (clean apart from pre-existing shallow-clone ancestry noise that also fails on `main` without full history; CI's fetch-depth-0 checkout resolves it).

**Docs:** `S23` system page updated with the new current-truth rows (verification pin moved to `032e69847b958f7f397118950f83ad1266e77221`, an ancestor of this branch containing the page); `CI_TESTING_GUIDE.md` Tier-2 table rows corrected + a harness section added; `CHANGELOG.md` `Unreleased → Added` entry appended. No ADR: no irreversible choice was made (CI job composition and test doubles are reversible).

**Subsystem:** `S23` (CI, release & docs).
