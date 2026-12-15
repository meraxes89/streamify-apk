# TODO — Issue #642 Vault UI audit fixes

Branch: `fix/642-vault-ui-audit` (off synced `main` @ `8b705f681`). Local commits only, no push.
Rule: one slice per commit. Full Gradle build is left to CI per AGENTS.md; `ktlint` on touched files when available.

## P0 — trust & correctness

- [x] 1. Sync visibility: collect `syncStatus` in header + Settings (spinner / Synced-at / Failed+Retry); surface `triggerSync` failure; unsupported-platform sync emits `Failed`. Persistent (nav-safe) status messages via state, collected in Settings too. — `d18d8e8f0`
- [x] 2. Loading ≠ empty: nullable `items` (`null` = loading) + skeleton; distinct search no-results state; quota loading state (no "0 B of 0 B" flash). — `ed68c40fe`
- [x] 3. Move UI: folder-picker sheet from selection bar + inspector ("New folder here"); exclude selected folders; VM `moveItemsTo` + `foldersIn` flows. — `4e2f607f7`
- [x] 4. Secrets hygiene: `remember` (not `rememberSaveable`) for passphrase/recovery/spot-check inputs; randomized spot-check indices; recovery-kit save-to-file flow before clipboard. — `2a3fb9159`
- [x] 5. Fix stale "FTS5" placeholder copy (catalog is FTS4 since `5b32133d5`). — `a15be53fe`

## P1 — correctness, accessibility & parity

- [x] 6. Search: `debounce(200)` + `distinctUntilChanged`; result count with polite live-region; title match highlighting. — `a15be53fe`, `b3967eb0c`, `833c5d4ce`
- [x] 7. Preview race fix: single `previewJob`, cancel-and-replace, `fileId` guard; `try/finally` busy/loading resets (GateVM + PreviewVM); GateVM port `refreshUnlockState()` (no `DefaultVaultApi` cast); `.update{}` toggles. — `a15be53fe`
- [x] 8. Accessibility: merged card semantics with state descriptions; `heading()` on screen/section titles; labeled search field + IME search action; live-region Gate errors + `isError` fields; 48dp custom targets (swatches, crumbs, rail); focus handoff on selection-mode swap; haptics (long-press select, lock/unlock result); quota text legend + ≥90% warning; folder icon contrast clamp. — `2a3fb9159`, `b3967eb0c`, `833c5d4ce`, `46051f3ce`
- [x] 9. Compose hygiene: `contentType` on lazy items; visible-items-by-key (not index); Coil placeholder/error painters + version cache key; header state/actions param classes; single `VaultInspectorHost`; shared Empty-Trash dialog; shared glass-gating helper; scroll-frozen Haze blur. (`modifier` was already first-optional on the remaining internal composables once required params precede it.) — `b3967eb0c`, `833c5d4ce`, `46051f3ce`
- [x] 10. Details pane: created/modified/trashed dates + file version (data already in models). — `833c5d4ce`

## P2 — desktop depth & differentiation

- [x] 11. Desktop: grid scrollbar; keyboard shortcuts (Ctrl/Cmd+F focus search, Ctrl+A select-all-visible, Esc clear selection). (Secondary-click inspect was cut: CMP common `detectTapGestures` has no `onSecondaryClick`.) — `833c5d4ce`, `46051f3ce`
- [x] 12. Trust cues: private-playback/quarantine badge in inspector; quota-full guidance. — `833c5d4ce`, `b3967eb0c`
- [x] 13. `@Preview` suite for stateless Vault components (light/dark/font-scale) following existing repo preview pattern. — previews commit

## Deferred (documented in commits)

- [ ] Full single-`UiState` WorkspaceVM refactor (largest blast radius; flows remain correct individually). Revisit after P0/P1 land.
- [x] Shift-range selection — landed in Vault UI phase 2 slice 6 (`docs/playbooks/TODO-vault-ui-phase2.md`): screen-level Shift tracking + VM anchor/range, Ctrl+click toggle, and secondary-click inspect via a commonMain `pointerInput` observer.
- [ ] Home widgets + date/size filter chips + search match *ranking* changes (product design, not audit fixes).

## Tests & docs (per slice / final)

- [x] `VaultPhase1ViewModelTest`: sync-failure status, null-loading items/quota, move delegation + failure retention, `foldersIn` filtering, debounced search, preview stale-close, Gate busy-reset-on-throw, spot-check indices, formatter date/age/highlight/tint cases.
- [x] `docs/systems/S28-vault-storage.md` updated; `CHANGELOG.md` Unreleased entry.

## Verification

- `ktlint` clean on every touched Kotlin file (per-slice runs).
- Gradle build/tests NOT run locally per AGENTS.md — CI gates `:composeApp:jvmTest` / `:composeApp:testAndroidHostTest` / `:streamify-vault-storage:jvmTest`.
