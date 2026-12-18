# Subsystem B6 — Presentation, Multi-Avatar & Story Surface

**Status:** Implemented locally on `feat/plane-h-blend`  
**Owners:** `composeApp` (`ui/component/`, `ui/screen/library/`, `viewModel/`, `sync/blend/`, `sync/v5/di/`, `utils/`) + `supabase/migrations/20261217020000_plane_h_preview_kind.sql`

---

## 1. Zero-`core/` Boundary & Responsibility

B6 renders Streamify Blend as a read-only Material 3 Expressive surface over existing Plane G collaboration screens without modifying `core/` (Room remains at v29):

- **Entry points:**
  - `CreateSheet` (`CreateSheet.kt`): adds the *"Create a Blend"* action tile opening `BlendInviteCreationSheet` backed by exhaustive `BlendInviteUiState` (`Idle`, `MintingLink`, `Ready`, `Error` with Retry); mints `PlaneHBlendClient.createBlendInvite()` immediately (8s timeout) while `CapsuleExportCoordinator.triggerCapsuleSyncAsync()` runs in parallel in an app-scoped single-flight coroutine.
  - `LibraryScreen`: adds a conditional *"Blends"* chip when `BlendPlaylistRegistry` contains active Blends.
  - `AppLinks.kt` & `App.kt`: parses `https://streamify.app/blend#t=<token>` and `streamify://blend#t=<token>` (`isBlendLink = true`) and falls back to `preview_playlist_invite.playlist_kind == 'blend'` (`20261217020000_plane_h_preview_kind.sql`). Opens `BlendJoiningOverlaySheet` for the 3-step join flow.

- **Multi-Avatar Attribution (`AddedByUi` & `AddedByTrackByline`):**
  - `AddedByUi` holds `contributors: List<ContributorBadgeUi>` and `isBlendAttribution: Boolean`, with a backward-compatible secondary constructor `(userId, displayName, avatarUrl)` for standard Plane G playlists.
  - `PlaylistCollaborationViewModel.buildAddedByMap` reads `BlendOverlayV1.trackAttributions` and gracefully falls back to Room's primary `addedByUserId` before `overlay_v1` hydrates.

- **Read-Only Chrome, Procedural Cover & Story (`LocalPlaylistScreen` + `BlendUiComponents.kt`):**
  - `BlendProceduralCover`: deterministic Canvas intersecting radial orbs + member rings seeded from `epochSeedHex`.
  - `BlendMatchHeaderCard`: animated match percentage, `[Story]` pill, horizontal 2–5 avatar filter chips, and pairwise `"You & <Name>"` switcher.
  - `BlendStoryModal`: 3-slide `HorizontalPager` (*Vibe & Match Score*, *Anchor Song / Sound Bridge*, *What Everyone Brings*).
  - `BlendTrackWhySheet`: explains *Mutual Favorite* vs *Taste Bridge* attribution when tapping a track's multi-avatar byline.
  - Optimistic Veto (`requestHideTrackFromBlend` / `undoHideTrackFromBlend`): hides track locally in `BlendOverlayStore` with a 4-second Undo snackbar before committing `vetoBlendTrack` + `HomeEvent.TrackVetoed`.

- **Cross-Platform GZIP & Koin DI:**
  - `GzipCodec` (`expect`/`actual` across `androidMain`, `jvmMain`, `iosMain` via `platform.zlib`, and `wasmJsMain`).
  - `SyncV5Module.kt` registers `PlaneHBlendClient`, `TasteCapsuleUploadPort` (`BlendUploadPortAdapter`), `BlendOverlayPersistence`, `BlendOverlayStore`, and `BlendAssemblyCoordinator`.

<!-- doc-verified-against: f775e078d69e0371e691a15b9c16632b3215e949 -->
