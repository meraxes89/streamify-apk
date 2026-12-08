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

- Doc integrity is part of Tier-1 preflight: `docs_ledger_check.py` and `verify_docs.py` both run there.
- In `.github/workflows/_ci-desktop.yml`, non-release Windows packaging (`release_mode != true`) passes `-Pstreamify.windows.upgradeUuid=a8f3d2c1-4b5e-4f9a-8c1d-9f1f0000004c` and `-Pstreamify.windows.packageVersion=${MAJOR_MINOR}.${CI_BUILD}` (`<major>.<minor>.<10000 + versionCode % 55000>`) to `:desktopApp:packageReleaseDistributionForCurrentOS` so CI `.msi` artifacts use a separate Windows Installer product line (`ProductCode` + `UpgradeCode`) from `release.yml` / `manual-builds.yml` builds (#413).
- In `.github/workflows/_ci-android.yml`, release mode stages only the two universal Android APKs (`Streamify-v<tag>.apk` and `Streamify-vivo-v<tag>.apk`), which `scripts/make_version_json.py` maps to `android-universal`/`android` and `android-vivo-universal`/`android-vivo` and `scripts/generate_release_notes.py` renders in the `### Android` download table.
- `.github/workflows/manual-builds.yml` (`Manual Test Builds`, replacing the retired `nightly.yml` rolling prerelease) is a `workflow_dispatch`-only, `contents: read` + `packages: read` pipeline that builds only the selected targets (`build_vivo`, `build_android`, `build_desktop_linux`, `build_desktop_windows`, `build_desktop_macos`, `release_mode`) from the dispatched branch HEAD and uploads them solely to the run's Artifacts tab without creating tags or GitHub Releases.
- `ci.yml`, `manual-builds.yml`, and all `_ci-*.yml` spoke workflows grant `packages: read` and export `GITHUB_ACTOR`/`GITHUB_TOKEN` so Gradle resolves `dev.weft:weft-*:0.3.0` from GitHub Packages (`meraxes89/Weft`).

## Interfaces

- PR → preflight → impact-filtered shards → release artifacts → update manifest.

## Decisions and specs

- Spec: [CI_TESTING_GUIDE.md](../playbooks/CI_TESTING_GUIDE.md)

## Known limits / debt

- Verification pins are checked by `verify_docs.py` (both ancestry and `git cat-file -e <pin>:<doc>`); keep pins in lockstep whenever a doc or its owned subsystem changes.

## Refinement backlog

- Move pins forward as each doc's area is re-verified; do not bulk-bump without review.

<!-- doc-verified-against: eab1285641cf37ef489c20d91f5ae1c8f8c6b482 -->
