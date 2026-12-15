# ADR-035: Vault UI Foundation — TeleDrive `:ui` Transplant into `:streamify-vault-ui`

* Status: Accepted
* Date: 2026-12-15
* Verified against: 069daca487619ab9edbdcde7522f200841acca20

## Context

The hand-built Vault workspace accumulated three systemic presentation defects that slice-by-slice patching did not converge on: transparent header sub-rows (sync status, breadcrumbs, category chips) rendering over thumbnails in an overlay measured from height 0 at first frame; no tonal separation between the transparent quick-access rail, content canvas, and cards; and a fixed 236dp sidebar with no collapse state (tablet review, December 2026). Functionally the vault was complete (phase-2 slices: playback fix via core patch 0039, full-file export, selection completion, format polish, folder upload, desktop pointer parity), so the remaining problem was purely presentational.

RFC-008 evaluated the licence-clean open-source Compose file-explorer landscape. GPL-3.0 candidates (Proton Drive Android, Prism, FileManagerSphere, KArchiver) were excluded for commercial use. Read-only audits of the three finalists (TeleDrive `a1717e1d`, Findex `ae8602eb`, AdbFileManager `933e2e93`) produced keep/adapt/strip inventories; the key correction to the initial research was that TeleDrive has no section sidebar, its media previewers live outside `:ui`, and its model is filesystem paths rather than content URIs.

## Decision

1. **Adopt TeleDrive's `:ui` module as the structural base**, transplanted into a new downstream module `:streamify-vault-ui` (commonMain Compose; android/jvm/wasm/ios targets following the `sdui-compose` conventions), keeping its `jvmCommonMain` shape. Its Telegram/TDLib data layer, onboarding/auth flows, channels, proxy, and backup/key-backup code are excluded; screens are rewired behind Vault-owned seam interfaces (`VaultUiRepository`, `VaultThumbnailProvider`) implemented in `composeApp` over the existing `VaultApi`. The engine module (`:streamify-vault-storage`) is untouched.
2. **Take Findex's theme as the token system**: the fully-pinned tonal-spot surface-container ladder (`VaultLight/DarkColorScheme`) plus TeleDrive's shape scale and an 8dp dimension grid. Header layout follows Findex's pinned opaque stack (single `surfaceContainerHigh` surface in layout flow) instead of the old transparent overlay rows.
3. **Take AdbFileManager's mechanics, not its design system**: persisted collapsible-pane pattern (236dp ↔ 72dp rail, state in the ViewModel), transfer-conflict staging concepts, and the Material-shaped-controls-shim idea. Its Fluent theming is not adopted.
4. **Exclude Liquid Glass entirely** (TeleDrive's largest optional subsystem; the contrast failure mode this project already shipped once).
5. **Deliberate deviations from the donors for maintainability**: one shared pure selection controller instead of per-screen copies; list-based `Flow<List<…>>` repository queries instead of Room PagingData; SAF/content-URI imports materialize at the picker boundary (`VaultInputSource` relative paths preserved); document previews reuse the shipped preview destination instead of transplanting TeleDrive's document engine; media playback stays on the phase-2 quarantined coordinator (core patch 0039 semantics unchanged).
6. **Cutover:** the new UI is the default (`VaultUiFeatureFlags.vaultNewUiEnabled = true`) with the previous workspace kept behind the flag as the one-release rollback path. Deletion of the old screens is a follow-up after on-device QA — not part of the cutover commit.

## Consequences

Positive:

- The three systemic defects are removed structurally (opaque in-flow header, tonal ladder separation, collapsible rail) rather than patched per symptom.
- One screen = one seam: future backend changes land in the composeApp adapter, not in 40+ transplanted files.
- Keyboard collection, drag-select, and fast-scroll patterns come from a tested upstream implementation instead of new hand-rolled gesture code.

Negative / follow-ups:

- Vendored code drifts from upstream; the upstream commit recorded in RFC-008 is the rebase reference, and the adapted surface is kept token-driven to minimize merge cost.
- TeleDrive's `jvmCommonMain` path-centric model (`PickResult` paths, `java.io.File`) needs the SAF materialization seam on Android; dropped directories currently import flat (recursive expansion is picker-only).
- Full TeleDrive keyboard-collection semantics (focus preservation across paging, D-pad) were distilled to the argv/Home/End/Enter/Space model implemented here; the upstream 450-line subsystem can be adopted later if device QA demands it.
- Device performance profiling (120Hz with 1,000+ encrypted items) remains QA work; code-level guards (stable keys, content types, `@Immutable` items, versioned thumbnail cache keys) are in place.
- Old workspace screens are dead-but-compiled until the follow-up deletion; their tests remain as engine-level coverage of the shared `VaultApi` surface.

## Alternatives rejected

- **Findex as base:** Android-only, Hilt-saturated, zero keyboard/hover/scrollbar/drag-drop support — the port cost exceeds its token win.
- **AdbFileManager as base:** desktop-only, Fluent design system requiring a 36-file restyle, transport-coupled state.
- **Continuing to patch the in-house UI:** the three defects survived multiple focused slices because they are properties of the layout structure (transparent overlay + measured padding, single-tone surfaces, fixed rail), not of individual rows.