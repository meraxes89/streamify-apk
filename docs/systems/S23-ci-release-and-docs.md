---
id: S23
title: CI, release & docs
tier: engineering
status: active
owner: tooling
sources: [.github/workflows/, scripts/, docs/]
tests: []
---

# S23 — CI, release & docs

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Fifteen GitHub workflows (Tier-1 preflight, platform shards, CodeQL, nightly/deep matrix, release, sync-governance-s23, triage/labeling/notifications), release scripts, doc-integrity gates and the version manifest.

## Does not own

- Product behaviour — this subsystem enforces how changes are verified and shipped.

## Current truth

- The `core/` submodule divergence is carried by the ordered, append-only series in `patches/core/*.patch` (adopted in #541 Phase 1, [ADR-023](../adr/ADR-023-core-patch-series-jiosaavn.md)); all 7 CI workflows apply the series in filename order (`for p in patches/core/*.patch; do git -C core apply … "../$p"; done`) and `ci.yml` triggers on `patches/core/**` — including in its `core:` path filter, so a patch-only PR runs the Android/Desktop shards and not just Wasm (before #547, `patches/core/**` fed only the wasm filter and patch-only PRs silently skipped the shards that compile `core/`). `0001-base-core.patch` is the former monolithic `core.patch`, moved verbatim; each patch file is inventoried in `patches/core/README.md`.
- Doc integrity is part of Tier-1 preflight: `docs_ledger_check.py` and `verify_docs.py` both run there.
- The Android spoke's `jvm-unit` job runs `:androidApp:testDebugUnitTest` **and** `:composeApp:testAndroidHostTest` (#615): the shared `commonTest` suites (570 cases) and the `androidHostTest` compilation (enabled via `withHostTest` in `composeApp/build.gradle.kts` — the KMP android-library plugin disables host tests by default) now gate every `run_android` PR, not just the desktop lane's `:composeApp:jvmTest`; both modules' HTML test reports upload on failure. `androidHostTest` runs against the stub `android.jar`, so `commonTest` allocates no real platform graphics: size/identity bitmap logic uses the harness `FakeImageBitmap` on both lanes, and the four `Path`/`PathMeasure` contour cases (`PlayerTransportMotionGraphicsTest`) run on the desktop lane's Skia actuals — both lanes are in the blocking gate, so no case is excluded.
- The media-hal suite gates both lanes the same way (#619 Phase 4): the desktop spoke's per-OS lanes run `:streamify-media-hal:jvmTest` beside the `:composeApp:jvmTest` suite, and the Android spoke's unit job adds `:streamify-media-hal:testAndroidHostTest` (host tests enabled via `withHostTest` in `streamify-modules/media-hal/build.gradle.kts`).
- The sync-engine client suites gate both lanes the same way (#622 Phase 5): the desktop spoke's per-OS lanes run `:streamify-supabase:jvmTest` beside the `:composeApp:jvmTest` suite, and the Android spoke's unit job adds `:streamify-supabase:testAndroidHostTest` (host tests enabled via `withHostTest` in `streamify-modules/supabase/build.gradle.kts`) — the `SupabaseLibrarySync`/`SupabaseFriendSync`/`SupabaseWrappedSync` MockEngine round-trip suites and the module's pre-existing commonTest suites now gate every `run_android`/`run_desktop` PR instead of being executed by no lane at all.
- The `supabase-rls` job executes the full SQL suite `00`–`08` (`05_catalog_metadata_guards.sql` and `06_sync_v5_catalog_and_contribute.sql` wired in #615; `07_tracks_read_boundary_and_announcements.sql` and `08_wrapped_and_admin_audit.sql` added by #623 Phase 6 for the sealed read boundary, user announcements, wrapped telemetry Plane B, and admin audit/S27 RPCs) against the Postgres+pgvector service container, all with `ON_ERROR_STOP=1`.
- The shared deterministic test harness for the 10-phase testing initiative lives in `composeApp/src/commonTest/kotlin/com/streamify/testing/` (`TestClock`, `TestDispatchers`/`MainDispatcherRule`, `MockKtorClientFactory`, `FakeSettingsStore`, `FakePlaybackPort`/`FakeQueueController`, `FakeImageBitmap`), documented in [CI_TESTING_GUIDE.md](../playbooks/CI_TESTING_GUIDE.md); its smoke suite must stay green under both `:composeApp:jvmTest` and `:composeApp:testAndroidHostTest`.
- Phase 10 of the testing initiative (#632) closes the top of the testing pyramid: 16 new ViewModel suites in `:composeApp` (`jvmTest`/`commonTest`) cover the previously-untested core ViewModels (Search, Library, Playlist, LocalPlaylist, Album, Artist, Podcast, Browse, Mood, Notification, Import, LogIn, Comments, Wrapped, SongSelection, NowPlayingBottomSheet) with the `com.streamify.testing` harness conventions (StandardTestDispatcher + JVM `Proxy` repository fakes; Koin started only where the ViewModel under test actually injects); `ExpressiveTransportRowA11yTest` pins the transport row's accessibility contract — its icons now carry real `contentDescription`s (`play`/`pause`/`skip_to_previous`/`skip_to_next`/`shuffle`/`repeat` string resources; before #632 every one shipped as `""`, so a screen reader announced nothing on the player's transport) through the extracted `playPauseIconFor`/`repeatIconFor` selectors; and the nightly connected lane uploads its emulator reports from the live module paths (`androidApp/` and `composeApp/build/reports/androidTests/connected/**`, not the retired `app/`), with `androidApp/src/androidTest/LaunchSmokeTest` driving a launch-to-resumed-frame smoke on the API-34 x86_64 emulator via `connectedDebugAndroidTest`.
- Phase 3 of the testing initiative (#618) gates the DI graph, update ladder, Ed25519 manifest verification, and the cold-start/`expect`/actual contracts: `ViewModelModuleGraphTest` runs koin-test's `Module.verify()` constructor-closure traversal over `viewModelModule` + its `includes()` with the core/streamify-modules external surface as the allowlist (test-only `io.insert-koin:koin-test-jvm` dependency, BOM-aligned), `UpdateResolverTest` drives the 3-tier update ladder through `MockKtorClientFactory` (both lanes), `Ed25519ManifestSignatureVerifierJvmTest` and `ExpectActualDesktopContractTest` pin the desktop crypto and platform-adapter actuals, and `ColdStartGateTest`/`UrlDispatchPolicyTest` carry the concurrency and dispatch-policy edge cases.
- In `.github/workflows/_ci-desktop.yml`, non-release Windows packaging (`release_mode != true`) passes `-Pstreamify.windows.upgradeUuid=a8f3d2c1-4b5e-4f9a-8c1d-9f1f0000004c` and `-Pstreamify.windows.packageVersion=${MAJOR_MINOR}.${CI_BUILD}` (`<major>.<minor>.<10000 + versionCode % 55000>`) to `:desktopApp:packageReleaseDistributionForCurrentOS` so CI `.msi` artifacts use a separate Windows Installer product line (`ProductCode` + `UpgradeCode`) from `release.yml` / `manual-builds.yml` builds (#413).
- In `.github/workflows/_ci-android.yml`, release mode stages only the two universal Android APKs (`Streamify-v<tag>.apk` and `Streamify-vivo-v<tag>.apk`), which `scripts/make_version_json.py` maps to `android-universal`/`android` and `android-vivo-universal`/`android-vivo` and `scripts/generate_release_notes.py` renders in the `### Android` download table.
- `.github/workflows/manual-builds.yml` (`Manual Test Builds`, replacing the retired `nightly.yml` rolling prerelease) is a `workflow_dispatch`-only, `contents: read` pipeline that builds only the selected targets (`build_vivo`, `build_android`, `build_desktop_linux`, `build_desktop_windows`, `build_desktop_macos`, `release_mode`) from the dispatched branch HEAD and uploads them solely to the run's Artifacts tab without creating tags or GitHub Releases.

## Interfaces

- PR → preflight → impact-filtered shards → release artifacts → update manifest.

## Decisions and specs

- Spec: [CI_TESTING_GUIDE.md](../playbooks/CI_TESTING_GUIDE.md)

## Known limits / debt

- Verification pins are checked by `verify_docs.py` (both ancestry and `git cat-file -e <pin>:<doc>`); keep pins in lockstep whenever a doc or its owned subsystem changes.

## Refinement backlog

- Move pins forward as each doc's area is re-verified; do not bulk-bump without review.

<!-- doc-verified-against: 42d53e0b674d9c9652e2dd55f5d32c1d957d9124 -->
