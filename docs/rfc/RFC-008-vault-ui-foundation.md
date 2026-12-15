# RFC 008: Vault UI Foundation — Adapt an Open-Source File Explorer

**Status**: Accepted (implemented phases 1–3 on `feat/vault-ui-teledrive-base`; see [ADR-034](../adr/ADR-034-vault-ui-foundation.md)). See the [RFC index](README.md).
**RFC ID**: 008
**Authors**: Senior research review (December 2026), Vault UI team
**Scope**: [S28](../systems/S28-vault-storage.md) (Streamify Vault Storage)
**Target Modules**: `composeApp` vault screens (`ui/screen/vault/`, vault ViewModels, `expect/ui/` picker/drop actuals); no engine changes in `:streamify-vault-storage` beyond the existing `VaultApi` contract

---

## 1. Executive summary

Replace the hand-built Vault workspace UI with an adaptation of an existing open-source Compose file explorer, rather than continuing to patch the current screens slice by slice.

Recommended base: **TeleDrive's `:ui` module** (`Mahmud0808/TeleDrive`, Apache-2.0) — a Compose Multiplatform (Android + Desktop JVM) encrypted-cloud-drive UI whose mental model matches Streamify Vault almost 1:1. Strip its Telegram/TDLib data layer entirely and wire the UI to our existing `VaultApi` + Koin ViewModels. Cherry-pick two narrower things from other candidates:

- **Findex** (`aiyu-ayaan/Findex`, Apache-2.0): Material 3 Expressive surface-token hierarchy and opaque sticky header (fixes our tonal "melting" and transparent-banner overlap).
- **AdbFileManager** (`wkbin/AdbFileManager`, MIT): persisted collapsible-sidebar pattern and Koin wiring reference (fixes our fixed 236dp rail).

Estimated adaptation effort: **2.5–3.5 engineer-weeks** (Section 6). The Vault engine — encryption, sync, transfers, playback, export — is unchanged; only the presentation layer is replaced.

---

## 2. Problem and current context

### 2.1 What we have

Streamify Vault (S28) is a zero-knowledge encrypted cloud drive: client-side Argon2id keyring with per-file DEKs, Supabase metadata + delta sync, chunked/packfile transfers over a Cloudflare gateway, encrypted thumbnails/previews, offline copies, download-outside-the-app export, and quarantined in-app playback. The stack is Kotlin Multiplatform + Jetpack Compose (Material 3 Expressive), Android + Desktop, Koin DI, SQLDelight local catalog. The engine boundary is a clean `VaultApi` facade consumed by `composeApp` ViewModels.

Phase-2 UI slices already landed on `feat/vault-ui-playback-export-selection`: offline-playback fix (core patch 0039), full-file export, selection completion, format polish, folder upload, and desktop pointer parity (shift-range, Ctrl+click, right-click inspect). Functionally the vault is complete.

### 2.2 What is still wrong visually

A tablet-landscape review of the shipped workspace shows three systemic presentation problems that slice-by-slice patching has not converged on:

1. **Banners mix into content.** The workspace header is a floating overlay column; only the search pill has a background. The sync-status row, breadcrumbs, and category chips render transparently over thumbnails, and clearance depends on a measured header height that starts at 0 (`VaultWorkspaceChrome.kt`, `VaultWorkspaceScreen.kt` `headerHeightPx`).
2. **No colour separation.** The quick-access rail column is transparent over the screen background, unselected entries are colourless, and quota/settings cards sit one tonal step above the background — sidebar, content, and cards read as one flat dark surface.
3. **Sidebar cannot collapse.** `VaultQuickAccessRail` is hard-fixed at 236dp whenever the window is not Compact; there is no icon-only or hidden state, permanently costing tablet/desktop width.

Continued hand-design is producing diminishing returns against mature open-source file-explorer UIs. This RFC proposes adopting one instead.

---

## 3. Constraints (non-negotiable)

- **Licence:** commercial-clean only (MIT / Apache-2.0). GPL-3.0 candidates are excluded upfront (Section 4).
- **Stack:** Compose Multiplatform `commonMain` code we can adapt; Material 3; Android + Desktop JVM. No hard dependency on a foreign backend, navigation framework, or DI system — ours is Koin (`koinViewModel`), wired to the existing `VaultApi` contracts.
- **Engine untouched:** adaptation replaces presentation only. Encryption, sync, transfer, preview, playback (incl. core patch 0039 behaviour), and export semantics must not regress.
- **Performance:** 120Hz grid scrolling with hundreds of items; stable keys + `contentType`; thumbnail DEK decryption remains viewport-throttled and cancellable.
- **Accessibility/platform parity:** no new mouse-only or touch-only paths; colour never the only carrier of state.

---

## 4. Options considered

### 4.1 Excluded on licence

GPL-3.0 candidates eliminated before evaluation: Proton Drive Android (`ProtonDriveApps/android-drive`), Prism File Explorer (`Raival-e/Prism-File-Explorer`), FileManagerSphere (`Ruan625Br/FileManagerSphere`), KArchiver (`sysrv64/KArchiver`).

### 4.2 Shortlist (MIT/Apache-2.0)

| Attribute | TeleDrive | Findex | AdbFileManager |
|---|---|---|---|
| Repo | `Mahmud0808/TeleDrive` | `aiyu-ayaan/Findex` | `wkbin/AdbFileManager` |
| Licence | Apache-2.0 (strip BSL-1.0 TDLib via `:shared`) | Apache-2.0 (verify recent relicence from PolyForm) | MIT (+ Fluent Icons MIT/Apache-2.0) |
| Targets | Android + Desktop JVM (KMP, isolated `:ui`) | Android-only (`:ui`, Hilt, SDK 37) | Desktop JVM only |
| Design system | Material 3 / Material You | Material 3 Expressive | Fluent UI (v3.x); M3 (v1–v2.x) |
| DI | custom seams (easy Koin swap) | Hilt (must strip) | Koin (matches us) |
| Domain fit | E2EE cloud drive — exact match | Local + network file explorer | Dual-pane desktop device explorer |
| Collapsible sidebar | needs toggle added | adaptive dual-pane/drawer | built-in, persisted |
| Maintenance | very active (~844★, v1.8.1, Dec 2026 commits) | active, newer (~15★) | active (~201★, v3.3.0, Dec 2026) |
| Adaptation estimate | 2.5–3.5 weeks (as base) | 4–5 weeks (KMP + Desktop port) | 4.5–6 weeks (M3 restyle + mobile UI) |

Honourable mention: `SysAdminDoc/FileExplorer` (MIT, 19-module Android/M3 explorer with previews and an encrypted-vault UI) — excluded from the top three for heavy Android/Hilt coupling and extraction overhead.

### 4.3 TeleDrive keep/strip

- **Keep (~70% of `:ui`):** adaptive Android/Desktop drive shell, M3 tonal surface hierarchy, folder/file grid + list cells with async thumbnail hydration (incl. desktop video thumbnails), sections (Drive, Starred/Favorites, Offline, Trash, Hidden/Archived), multi-select + bulk action bars, drag-and-drop upload hooks with conflict dialogs (merge / keep both / skip), fast-scroll indicators, built-in media/document previewers.
- **Strip (~100% of `:shared`):** TDLib/tdlight repositories, Telegram QR/phone auth, auto-backup scheduling screens, AES-256-GCM crypto classes — domain calls go straight to our `VaultApi`.
- **Known gaps to close during adaptation:** add an explicit animated rail collapse toggle; keep its "liquid glass" toggle disabled (our current contrast lesson); wire explicit desktop shortcuts (`onPreviewKeyEvent`: Ctrl/Cmd+A, Delete, Space preview, arrow traversal) — TeleDrive has reported rough edges here (its issue #151).

### 4.4 Donor components

- **From Findex (~45% of its `:ui`):** M3 Expressive surface-token mapping (canvas `surfaceContainerLowest`, sidebar `surfaceContainerLow`, cards `surfaceContainer`, sticky header `surfaceContainerHigh`), opaque top bar + breadcrumb + filter-chip layout, tablet/desktop dual-pane containers, Recycler Bin / Vault empty states. Strip its `:core` local/SMB/FTP/WebDAV engines, QR pairing, cleaner/analyzer screens, and Hilt/`Context`/`R.string` coupling.
- **From AdbFileManager (~35%, mechanics only):** persisted collapsible sidebar/local pane with draggable split divider, right-click context menus, grid/list toggles, transfer-queue UI, scrollbars/tooltips, Koin ViewModel wiring. Strip ADB/transport, Logcat, terminal, Scrcpy, APK manager, and Fluent theming.

---

## 5. Recommendation

**Adopt TeleDrive `:ui` as the structural foundation, with targeted extraction from Findex (tokens/header) and AdbFileManager (collapse mechanics).** It is the only licence-clean candidate already running shared Compose UI across Android and Desktop for an encrypted cloud drive, so sections, thumbnails, bulk selection, and desktop window behaviour arrive without an Android-only port.

The three current pain points map to concrete adaptation rules:

1. **Tonal separation:** enforce the Findex-style M3 surface-role ladder above; sidebar, sticky header, canvas, and cards become four distinguishable tones.
2. **Header collision:** replace floating transparent sub-rows with one opaque `surfaceContainerHigh` sticky header block (search + breadcrumbs + filter chips) pinned above the grid — `zIndex(1f)` + scroll-state elevation, no glass alpha, no measured-overlay padding hack.
3. **Collapse + 120Hz:** 236dp ↔ 72dp animated sidebar toggle (AdbFileManager pattern, persisted state); `key = { it.fileId }` + `contentType` on grid items; thumbnail DEK hydration tied to viewport/scroll-idle with off-screen cancellation.

Rejected alternatives: Findex as base (Android-only port costs more than its token win), AdbFileManager as base (desktop-only, Fluent restyle + mobile layout from scratch), and continuing to hand-patch the current UI (three systemic issues survive further slices).

---

## 6. Adaptation plan (2.5–3.5 engineer-weeks)

| Phase | Work | Estimate |
|---|---|---|
| 1. Extraction & skeleton | Copy TeleDrive `:ui` composables into a clean Streamify KMP UI module; strip TDLib/backup screens; align theme tokens with Streamify M3 Expressive | 3–4 days |
| 2. VaultApi & Koin wiring | Map `VaultApi` flows (sections, sync status, transfers, previews, playback, export) into Koin ViewModels; decrypted thumbnail streams; preserve phase-2 behaviours (export queue, folder upload, pointer parity) | 4–5 days |
| 3. Desktop polish | Collapsible sidebar toggle; keyboard shortcut map; OS drag-and-drop upload targets (evaluate MIT `vinceglb/FileKit` for native pickers/drop if needed) | 4–5 days |
| 4. Performance & QA | 1,000+ item grid benchmark, compiler metrics (`@Immutable` models), off-screen thumbnail cancellation under fast flings; a11y + window-size sweep | 2–3 days |

Attribution: retain TeleDrive/Findex/AdbFileManager copyright + licence notices; document significant modifications in a `NOTICE` file per Apache-2.0 (and MIT notice retention).

---

## 7. Risks and open questions

- **Licence verification:** confirm Findex's Apache-2.0 relicence at the exact commit we take donor code from (early drafts referenced PolyForm); confirm no TDLib/BSL artifacts survive the TeleDrive strip (transitive deps included).
- **Fork drift:** vendoring `:ui` code means upstream fixes stop flowing; mitigation is keeping the adapted surface small and token-driven, and recording the upstream commit hash in S28.
- **Behaviour parity:** phase-2 features (folder upload grouping/dedupe, export queue, shift-range, preview leases, playback quarantine) must be re-pinned by tests against the new UI layer; the engine test suites are the safety net.
- **Scope creep:** TeleDrive's extra surface (hidden/archived views, own previewers) must be cut to Vault's section model, not adopted wholesale.

## 8. Acceptance criteria for a follow-up ADR

An ADR recording this decision should be filed once the RFC is accepted, pinning: chosen base + upstream commit, donor components taken, NOTICE/attribution handling, and the phase plan above. Implementation slices then update S28 in the same PRs, per the documentation contract.