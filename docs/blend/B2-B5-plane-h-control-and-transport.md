# Subsystems B2 & B5: Plane H Control Plane, Ledger, Transport & Doorbell Sync

**Status:** Active (in implementation on `feat/plane-h-blend`)  
**Locations:**
- **B2 (`supabase/`):** `supabase/migrations/20261217010000_plane_h_blend.sql`, `supabase/migrations/20261219030000_plane_h_blend_builtin_uuid.sql`
- **B5 (`:streamify-supabase`):** `streamify-modules/supabase/src/commonMain/kotlin/com/streamify/supabase/v5/PlaneHBlendClient.kt`
- **B5 (`composeApp`):** `composeApp/src/commonMain/kotlin/com/streamify/sync/blend/` & `PlaylistSyncEngine.kt`

---

## 1. Zero-Knowledge Boundaries

- **B2 (Postgres + Storage RLS):** Owns Blend lifecycle, 2–5 member caps, `member_set_hash` 1-per-group uniqueness, `blend_epoch` CAS fencing, `track_index` monotonic stub seeding (`metadata_authority = 50`), and read-only locks on `playlist_kind = 'blend'`. Never runs recommendation math or parses capsule JSON.
- **B5 (Transport & Sync Bridge):** Treats the 50-track slate as an opaque ordered payload; never alters track ranking or attribution rules.

---

## 2. B2 Schema, RLS & Plane G Hardening

1. **`public.playlists.playlist_kind`**: `'standard' | 'blend'` (default `'standard'`).
2. **`public.user_taste_heads`**: `(user_id PK, capsule_rev, capsule_sha256, storage_path, updated_at)`.
3. **`public.blend_sessions`**: `(playlist_id PK, status IN ('pending','active','archived'), member_set_hash, blend_epoch, match_pct, overlay_v1, last_assembled_at, last_opened_at, last_computed_by)`.
   - Partial unique index `uq_blend_sessions_active_members ON blend_sessions (member_set_hash) WHERE status = 'active'`.
4. **`public.blend_track_vetoes`** & **`public.blend_impression_history`**: Per-Blend vetoes and rolling 3-day serve streaks.
5. **Storage RLS (`taste-capsules`, 160 KB cap)**: Owner write + authenticated peer read via `private.shares_active_blend_with(uid)` scoped strictly to `status = 'active'` Blends (`playlist_kind = 'blend'`).
6. **Plane G Trap Mitigations**:
   - **Owner `leave_blend`**: Transfers `playlists.user_id` + `playlist_tracks.user_id` to oldest remaining member (or archives if `< 2` remain or remaining set already has an active Blend).
   - **Standard RPC Guards**: `create_playlist_invite`, `accept_playlist_invite`, `set_member_role`, `remove_playlist_member`, `leave_playlist`, `push_playlist_ops`, and `sync_push_v5` reject `playlist_kind = 'blend'`.
   - **`SEQ_EXPIRED` Compaction**: `_apply_single_blend_slate` deletes `playlist_oplog` and inserts 1 anchor row; `pull_playlist_delta` short-circuits `playlist_kind = 'blend'` to `'SEQ_EXPIRED'`.
   - **Automatic Doorbell**: Bumping `playlists.head_seq` with `is_collaborative = TRUE` fires `tg_plane_g_broadcast_head_seq` automatically.
   - **Built-in UUIDs, `chk_playlists_by` & `DISTINCT` Ordering (`20261219030000`)**: `create_blend_invite` and `_apply_single_blend_slate` use `pg_catalog.gen_random_uuid()` instead of `extensions.uuid_generate_v4()`/`extensions.gen_random_bytes()` under their pinned `search_path = public, private, pg_temp` (keeping `raw_token` at 48 lowercase hex chars so `accept_blend_invite` never treats it as a 64-char pre-hashed digest); `create_blend_invite` sets `modified_by = 'plane_h'` to satisfy `chk_playlists_by`; and `accept_blend_invite` orders deduplicated member UUIDs in an outer `SELECT` to avoid `42P10`.
   - **Hybrid Targeted Invites & Shared Atomic Join Core (`20261221000000`)**: Adds `idx_playlist_invites_pending_inbox`, guards `create_targeted_playlist_invite`/`accept_targeted_playlist_invite` with `USE_BLEND_INVITE_RPC`, replaces 0-arg `get_my_playlist_invites()` with `get_my_playlist_invites(p_include_blend BOOLEAN DEFAULT FALSE)`, extracts deadlock-free `private._finalize_blend_join` (`playlists → blend_sessions → playlist_invites` + `pg_advisory_xact_lock`), refactors `accept_blend_invite` onto it, and adds `search_blend_invite_candidates`, `create_targeted_blend_invite`, and `accept_targeted_blend_invite` (verified by `13_plane_h_hybrid_invites.sql`).

---

## 3. B5 Client, Overlay Store & Sync Hooks

1. **`PlaneHBlendClient`**: Wraps Storage capsule `PUT`/`GET` and Plane H RPCs (`upsert_taste_head`, `create_blend_invite`, `accept_blend_invite`, `leave_blend`, `prepare_blend_assembly`, `commit_blend_slate`, `get_blend_overlays_batch`, `veto_blend_track`, `touch_blend_opened`).
   - `PlaylistCollaborationViewModel.formatBlendRpcError` sanitizes raw PostgREST/PostgreSQL JSON payloads and `HTTP_*` terminal errors before surfacing messages in `BlendInviteUiState.Error` or `BlendJoinStep.FAILED`.
2. **`BlendOverlayStore`**: Persists `Map<String, BlendSessionOverlay>` in DataStore/JSON and synchronizes `BlendPlaylistRegistry` so `PlaybackBrainObserver` tags Blend playback as `PlaybackOriginKind.BLEND`.
3. **`PlaylistSyncEngine` Hooks**:
   - `observeForegroundPlaylist(playlistSyncId)`: Subscribes `PlaneGRealtimeClient` only while `LocalPlaylistScreen` is `STARTED..STOPPED`.
   - `pullSnapshot`: Immediately triggers `CatalogHydrationCoordinator` for missing track metadata + refreshes `BlendOverlayStore` when `playlist_kind == "blend"`.
   - Outbox Guard: Drops local outbox mutations targeting Blend playlists.

<!-- doc-verified-against: d3739351ea4c6ea1346a0222fb249ef4fa28e6af -->
