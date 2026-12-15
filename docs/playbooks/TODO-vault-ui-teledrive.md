# TODO — Vault UI TeleDrive adaptation (RFC-008)

Branch: `feat/vault-ui-teledrive-base` (worktree `streamify-vault-ui-work`, off `main` @ `74a6c5f53` incl. merged #645). Local commits only — **do not push until told**.
Rule: one slice per commit; `ktlint` on touched files; Gradle left to CI per AGENTS.md. Research clones (read-only audits, Dec 2026): TeleDrive @ `a1717e1d`, Findex @ `ae8602eb`, AdbFileManager @ `933e2e93` in the temp rpc-research dir. Licence out of scope for the transplant decision per direction; attribution/NOTICE still recorded in-module.

Architecture: new `:streamify-vault-ui` module (commonMain Compose; android + jvm + wasm + ios targets like `sdui-compose`) → seam interfaces (`VaultUiRepository`, `VaultThumbnailProvider`) → implemented in `composeApp` over the existing `VaultApi`. Engine module untouched. Internal routing is VM-held state (no nav-compose dep in phase 1).

## Phase 1 — Foundation transplant

- [x] 1.1 Module skeleton (`streamify-modules/vault-ui`, settings registration) + this TODO.
- [x] 1.2 Theme tokens: TeleDrive theme shell shape + Findex `Color.kt` tonal ladder (`VaultLight/DarkColorScheme`), `VaultDimens`, category tones derived from color roles. Plain `MaterialTheme` (no `MaterialExpressiveTheme` until CMP material3 parity is verified).
- [x] 1.3 Seams + fakes + `VaultUiViewModel` (plain class, injected dispatcher/scope): `VaultUiRepository`, `VaultThumbnailProvider`, `Fake*` implementations, UI models. VM tests.
- [x] 1.4 Shell: `VaultUiHost` (600dp rail↔bottom-bar), collapsible section rail 236↔72dp (persisted in VM state), placeholder Files screen with sticky opaque header stack (search + breadcrumbs + chips in one `surfaceContainerHigh` surface — the banner-mixing fix, structurally), grid cells with monogram thumb placeholders.
- [x] 1.5 composeApp wiring behind `VaultUiFeatureFlags.vaultNewUiEnabled` (default **false**): `VaultUiHostScreen` wrapper in `VaultScreenGraph` (old workspace untouched/fallback), fake repo until phase 2 adapters land.

**Phase 1 exit gate:** module skeleton + theme + seams/fakes/VM + shell + flag wiring landed as local commits on `feat/vault-ui-teledrive-base`. Old UI remains default; new UI renders fake data behind the flag. Phase 2 (real VaultApi adapter) starts only after go/no-go on the phase-1 build in CI (push required — held per instruction).

Exit gate: module compiles all targets in CI; new UI reachable behind flag on Android + Desktop with fake data; old UI remains default.

## Phase 2 — Vault wiring & feature parity

- [x] 2.1 Real `VaultUiRepository` adapter over `VaultApi` (sections from catalog flows; list-based, no Paging3) + mappers.
- [x] 2.2 Files screen full: folders-first grid/list, zoom, breadcrumbs, fast-scroller decision.
- [x] 2.3 Shared selection controller (single implementation): long-press + drag-select + TeleDrive keyboard-collection; bulk actions incl. export queue and folder upload.
- [x] 2.4 Sections (Recent/Starred/Offline) + Trash screens over the new rail.
- [x] 2.5 Search + sort/filter; sticky opaque header finalized.
- [x] 2.6 Decrypted thumbnail Coil fetcher (versioned cache key) over `VaultThumbnailProvider`.
- [x] 2.7 Transfers screen + net-new quota card (used/limit + near-limit warning) + sync-status in header.
- [x] 2.8 Preview: take TeleDrive in-`:ui` document engine; media/PDF playback stays phase-2 (lease + quarantine) behind launcher seam.

## Phase 3 — Desktop parity, performance, cutover

- [x] 3.1 Desktop: scrollbars, hover/focus states, right-click menus (merge phase-2 secondary-click), OS drag-and-drop-in (+ SAF temp materialization).
- [x] 3.2 Performance (code-level): recomposition audit (`@Immutable`, stable keys/content types), off-screen thumbnail cancellation, single-flight hydration + negative cache. 1,000+ item device benchmarks remain post-merge QA (no device run in this PR).
- [x] 3.3 Accessibility sweep (code-level): semantics/labels/live regions, focus ring + keyboard nav, not-color-alone states. Reduced-motion handling and full window-size device sweep remain post-merge QA.
- [x] 3.4 Cutover: new UI default (`vaultNewUiEnabled` defaults true). Old screens kept behind the flag as the one-release rollback path — deletion deferred to a post-merge follow-up after device QA (deliberate deviation from the original delete-in-cutover plan).
- [x] 3.5 Docs close-out: RFC-008 → ADR, S28 rewrite, CHANGELOG entry, NOTICE (`streamify-modules/vault-ui/NOTICE.md`) + post-review remediation bullet on S28.

## Verification

- `ktlint` clean on touched `.kt`/`.kts` per slice (pre-existing violations in untouched code excluded).
- `python3 scripts/verify_docs.py` PASS after doc edits (S28 pin bumped in the same commit).
- Gradle NOT run locally per AGENTS.md — CI gates compile/tests per lane after push.