# ADR-039: Absorb `core/` In-Tree as First-Party Source

* Status: Accepted
* Date: 2026-12-18
* Verified against: 8727189d9d9bd660b30fe96f76fdaef50a8d59a9

## Context

Streamify previously consumed `maxrave-dev/core` as a git submodule pinned at commit `8413a257cbe45d102a9f101f2760e35b549e4d9e` with an ordered series of 44 patches (`patches/core/0001-*.patch` through `0044-*.patch`, ~30,000+ diff lines) applied at checkout time in CI and local builds.

Because the upstream pin never advanced, the patch stack became a pure maintenance tax: patches stacked on top of earlier patches (`0028`–`0034`), CI workflows across Android, Desktop, Wasm, iOS, Graphics, and CodeQL spent extra time initializing submodules and applying diffs with `--ignore-space-change --ignore-whitespace`, and critical playback/resolver/DSP subsystems were harder to review and test directly.

## Decision

1. **Absorb `core/` directly into the repository** at the exact materialized state of `maxrave-dev/core @ 8413a257cbe45d102a9f101f2760e35b549e4d9e` with `patches/core/0001`–`0044` applied, preserving all existing Gradle module paths (`:core:*` mappings in `settings.gradle.kts`) so all five shells compile with zero import churn.
2. **De-register the git submodule** by removing `.gitmodules` and the `core` gitlink entry, and **delete `patches/core/`** along with all submodule checkout and patch-application steps across `.github/workflows/*.yml`.
3. **Preserve upstream attribution** in `THIRD_PARTY_NOTICES.md` (referencing `core/LICENSE`, GPL-3.0) and treat `core/` as first-party source under normal PR review, unit test, and `Sxx` documentation rules.

## Consequences

- **Positive:** Direct Kotlin edits, standard `git diff` / `git blame` history, faster CI checkouts with zero patch-application drift, and direct unit testing in `core/`.
- **Negative:** One-time large mechanical cutover commit in git history; future upstream cherry-picks (if any) are applied as normal commits rather than rebased patch files.

## Compliance

- Enforced by `scripts/verify_docs.py` (which now validates `core/` source paths directly in-tree) and `.github/workflows/ci.yml` / `_ci-*.yml` running without submodule or patch steps.

<!-- doc-verified-against: 8727189d9d9bd660b30fe96f76fdaef50a8d59a9 -->
