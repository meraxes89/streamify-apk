---
id: S29
title: Playlist Collaboration (Plane G)
tier: feature
status: active
owner: core-engineering
sources: [supabase/migrations/20261216000000_plane_g_playlist_collaboration.sql, supabase/migrations/20261216010000_plane_g_phase3_fast_follows.sql, patches/core/0040-unified-playlist-sync-v29.patch, streamify-modules/supabase/src/commonMain/kotlin/com/streamify/supabase/v5/PlaneGPlaylistClient.kt, streamify-modules/supabase/src/commonMain/kotlin/com/streamify/supabase/v5/PlaneGRealtimeClient.kt, composeApp/src/commonMain/kotlin/com/streamify/sync/playlist/PlaylistSyncEngine.kt, composeApp/src/commonMain/kotlin/com/streamify/sync/playlist/PlaylistSyncStore.kt, composeApp/src/nonWasmMain/kotlin/com/streamify/sync/playlist/RoomPlaylistSyncStore.kt, composeApp/src/commonMain/kotlin/com/streamify/sync/playlist/PlaylistRealtimeDoorbell.kt, composeApp/src/commonMain/kotlin/com/streamify/sync/playlist/CollabFeatureFlags.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/viewModel/PlaylistCollaborationViewModel.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/UserAvatar.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/PlaylistCollabComponents.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/library/LocalPlaylistScreen.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/CreateSheet.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/App.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/utils/AppLinks.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/icon/Lock.kt]
tests: [supabase/sql/tests/09_playlist_collaboration.sql, supabase/sql/tests/10_playlist_collaboration_phase3.sql, streamify-modules/supabase/src/commonTest/kotlin/com/streamify/supabase/v5/PlaneGPlaylistClientTest.kt, streamify-modules/supabase/src/commonTest/kotlin/com/streamify/supabase/v5/PlaneGRealtimeClientTest.kt, composeApp/src/commonTest/kotlin/com/streamify/sync/playlist/PlaylistSyncEngineTest.kt, composeApp/src/jvmTest/kotlin/com/streamify/sync/playlist/RoomPlaylistSyncStoreTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/viewModel/PlaylistCollaborationViewModelTest.kt, composeApp/src/jvmTest/kotlin/com/maxrave/simpmusic/di/ViewModelModuleGraphTest.kt]
---

# S29 — Playlist Collaboration (`Plane G`)

Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- **Cloud Aggregate Log (`Plane G`, `supabase/migrations/20261216000000_plane_g_playlist_collaboration.sql`):**
  - `playlists.head_seq`, `playlists.member_count`, server-maintained `playlists.is_collaborative`, and `playlist_tracks.entry_epoch`.
  - `playlist_members`, `playlist_invites` (SHA-256 `token_hash`), `playlist_oplog` (180-day retention), `collab_rate_limits` (zero client grants), and `playlist_reports`.
  - Recursion-safe `private.playlist_role(playlist_id)` helper and `SELECT`-only `FORCE ROW LEVEL SECURITY` policies.
  - `SECURITY DEFINER` RPCs: `sync_playlist_heads`, `pull_playlist_snapshot`, `pull_playlist_delta`, `push_playlist_ops` (with `entry_epoch` anti-ABA protection and server-atomic `order_rebalanced` when `sort_key` > 64 chars), `create_playlist_invite`, `preview_playlist_invite` (sanitized 8-field preview card), `accept_playlist_invite`, `revoke_playlist_invite`, `set_member_role`, `remove_member`, `leave_playlist`, and `restore_playlist` (30-day trash window).
  - Legacy `sync_push_v5` fence returning `UPGRADE_REQUIRED` when targeting collaborative playlists.

## Does not own

- Personal sync planes A–F (owned by S11/S22).
- Core Room v29 local persistence (`patches/core/0040`, scheduled for Phase 2B).
- Client `PlaneGPlaylistClient`, `PlaylistSyncEngine`, and collaborative UI surfaces (scheduled for Phases 2B–2C).

## Current truth

- **Phase 2A Complete:** Migration `20261216000000_plane_g_playlist_collaboration.sql` is applied live on `dbgtvzgwixerhnwvhtil`, dropping the unused `playlists.collaborator_ids` column (`0` non-empty rows) and deploying all `Plane G` tables, `FORCE RLS` policies, and RPCs.
- `supabase/sql/tests/09_playlist_collaboration.sql` is wired into `.github/workflows/ci.yml` (`supabase-rls`) and passed against live `dbgtvzgwixerhnwvhtil`, verifying private-playlist preview isolation, the Owner/Editor/Viewer/Stranger permission matrix, `entry_epoch` anti-ABA protection, server-atomic `order_rebalanced`, `sync_push_v5` `UPGRADE_REQUIRED` rejection, and `restore_playlist`.
- Pull-Only sync (`sync_playlist_heads()` + 30s active-screen poll) is locked for v1 per the M1 Realtime spike ([S22](S22-supabase.md)).
- **Phase 2B Complete:** Cut `patches/core/0040-unified-playlist-sync-v29.patch` (Room v29 `AutoMigration(28, 29)`, `PlaylistCollabDao`, `playlist_outbox_op`, `playlist_member_cache`, `playlist_sync_cursor`, `FractionalIndex` in `core/domain`, `PlaylistSyncWriteGuard`), implemented `PlaneGPlaylistClient` (`PlaneGPlaylistClientTest`), `PlaylistSyncEngine`, `PlaylistSyncStore`, `NoOpPlaylistRealtimeDoorbell` (`PlaylistSyncEngineTest`), wired `syncV5Module`, and added `planeGPlaylistFenceEnabled` in `StreamifySyncEngine`.
- **Phase 2C Complete:** Added `CollabFeatureFlags` (hiding collab affordances on Wasm), `PlaylistCollaborationViewModel` (role permissions, `#t=` SHA-256 invite minting, pre-auth deep-link stash, preview/accept, member role/remove/leave, Keep-a-Copy/Discard recovery, `addedByMap` state), unified `UserAvatar`, `PlaylistCollabComponents`, `SimpIcons.Lock`, `collab_*` string resources, `parsePlaylistJoinDeepLink` (`AppLinks.kt`), `RoomPlaylistSyncStore` (`nonWasmMain`) wired via `createPlatformPlaylistSyncStore()` in `SyncV5Module`, and host wiring in `LocalPlaylistScreen`, `CreateSheet`, and `App.kt` (`JoinPlaylistPreviewModalSheet`), verified by `PlaylistCollaborationViewModelTest`, `RoomPlaylistSyncStoreTest`, and `ViewModelModuleGraphTest`.
- **Phase 3 Complete (Fast-Follows):** Applied `supabase/migrations/20261216010000_plane_g_phase3_fast_follows.sql` live on `dbgtvzgwixerhnwvhtil` and verified `supabase/sql/tests/10_playlist_collaboration_phase3.sql` live (wired into `ci.yml`). Added `realtime.messages` RLS policy `playlist_collab_realtime_select` + `tg_plane_g_broadcast_head_seq` (`realtime.send`), `PlaneGRealtimeClient` (using existing `libs.ktor.client.websockets` catalog dependency in `:streamify-supabase` for Phoenix v1 WebSockets without `supabase-kt`), `KtorPlaylistRealtimeDoorbell` wired in `SyncV5Module`, paged `pull_playlist_activity`, targeted people search/inbox (`search_collaborator_candidates`, `create_targeted_playlist_invite`, `get_my_playlist_invites`, `accept_targeted_playlist_invite`, `decline_playlist_invite`), 30-day trash listing (`get_deleted_collaborative_playlists`), `report_playlist`, and corresponding UI (`ActivityHistoryModalSheet`, people search inside `LinkInviteModalSheet`, `PendingInvitesModalSheet`, `TrashPlaylistsModalSheet`, `ReportPlaylistDialog`).

## Decisions and specs

- [ADR-036: Plane G Unified Per-Playlist Aggregate Sync & Collaboration](../adr/ADR-036-plane-g-playlist-collaboration.md)

## Known limits / debt

- Room v30 `LocalPlaylistEntity.tracks` JSON column removal remains deferred until legacy library/sidebar/brain readers (`LibrarySidebarViewModel`, `RoomLibraryAdapter`, `RoomBrainBootstrapMiner`, `ModalBottomSheet`) migrate exclusively to `PairSongLocalPlaylist`.

<!-- doc-verified-against: 0f4d4c91a6eff40fe9a97e719cf81fcaa79e6e6a -->
