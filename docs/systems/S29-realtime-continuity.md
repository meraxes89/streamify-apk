---
id: S29
title: Real-time continuity & playlist collaboration
tier: feature
status: active
owner: core-engineering
sources: [supabase/migrations/20261216000300_s11_s29_watermarks_and_partitions.sql, supabase/migrations/20261216000400_s29_realtime_publication.sql, supabase/migrations/20261217000000_s29_checkpoint_active_playback.sql, streamify-modules/supabase/src/commonMain/kotlin/com/streamify/supabase/v5/PlaneCPresenceClient.kt, streamify-modules/supabase/src/commonMain/kotlin/com/streamify/supabase/realtime/SupabaseRealtimeClient.kt, streamify-modules/continuity/build.gradle.kts, streamify-modules/continuity/src/commonMain/kotlin/com/streamify/continuity/ConnectSessionCoordinator.kt, streamify-modules/continuity/src/commonMain/kotlin/com/streamify/continuity/arbiter/PlaybackCommandArbitrator.kt, streamify-modules/continuity/src/commonMain/kotlin/com/streamify/continuity/queue/FractionalQueueEngine.kt, composeApp/src/commonMain/kotlin/com/streamify/continuity/bridge/ConnectPlaybackBridge.kt, composeApp/src/commonMain/kotlin/com/streamify/continuity/router/PlaybackSurfaceRouter.kt, composeApp/src/commonMain/kotlin/com/streamify/continuity/di/ContinuityModule.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/viewModel/ConnectViewModel.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/ConnectDeviceSheet.kt, supabase/migrations/20261216000000_plane_g_playlist_collaboration.sql, supabase/migrations/20261216010000_plane_g_phase3_fast_follows.sql, patches/core/0040-unified-playlist-sync-v29.patch, streamify-modules/supabase/src/commonMain/kotlin/com/streamify/supabase/v5/PlaneGPlaylistClient.kt, streamify-modules/supabase/src/commonMain/kotlin/com/streamify/supabase/v5/PlaneGRealtimeClient.kt, composeApp/src/commonMain/kotlin/com/streamify/sync/playlist/PlaylistSyncEngine.kt, composeApp/src/commonMain/kotlin/com/streamify/sync/playlist/PlaylistSyncStore.kt, composeApp/src/nonWasmMain/kotlin/com/streamify/sync/playlist/RoomPlaylistSyncStore.kt, composeApp/src/commonMain/kotlin/com/streamify/sync/playlist/PlaylistRealtimeDoorbell.kt, composeApp/src/commonMain/kotlin/com/streamify/sync/playlist/CollabFeatureFlags.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/viewModel/PlaylistCollaborationViewModel.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/UserAvatar.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/PlaylistCollabComponents.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/library/LocalPlaylistScreen.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/CreateSheet.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/App.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/utils/AppLinks.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/icon/Lock.kt]
tests: [supabase/sql/tests/11_sync_v5_watermarks_and_handoff.sql, streamify-modules/supabase/src/commonTest/kotlin/com/streamify/supabase/realtime/SupabaseRealtimeClientTest.kt, streamify-modules/continuity/src/commonTest/kotlin/com/streamify/continuity/ConnectSessionSimulationTest.kt, composeApp/src/commonTest/kotlin/com/streamify/continuity/ConnectQuarantineAndBridgeTest.kt, composeApp/src/commonTest/kotlin/com/streamify/continuity/PlaybackSurfaceRouterTest.kt, supabase/sql/tests/09_playlist_collaboration.sql, supabase/sql/tests/10_playlist_collaboration_phase3.sql, streamify-modules/supabase/src/commonTest/kotlin/com/streamify/supabase/v5/PlaneGPlaylistClientTest.kt, streamify-modules/supabase/src/commonTest/kotlin/com/streamify/supabase/v5/PlaneGRealtimeClientTest.kt, composeApp/src/commonTest/kotlin/com/streamify/sync/playlist/PlaylistSyncEngineTest.kt, composeApp/src/jvmTest/kotlin/com/streamify/sync/playlist/RoomPlaylistSyncStoreTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/viewModel/PlaylistCollaborationViewModelTest.kt, composeApp/src/jvmTest/kotlin/com/maxrave/simpmusic/di/ViewModelModuleGraphTest.kt]
---

# S29 — Real-time continuity & playlist collaboration (Streamify Connect / Plane G)

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

S29 carries two facets, merged into this single page when PR #667 (Plane G playlist collaboration) and PR #668 (real-time continuity) were stacked: same-account real-time playback continuity (Streamify Connect) and unified per-playlist collaboration (Plane G). All original content from both pages is preserved below.

## Real-time continuity (Streamify Connect)

### Owns

- Same-account real-time playback control, dead-reckoned playhead sync, remote volume, fractional-indexed queue sync, and two-phase epoch-fenced device handoff over Supabase Realtime.

### Does not own

- Multi-user social rooms (`ListenTogether` in `core/service/listenTogether/` and `S21`), local player engines (`S06`/`S07`), or durable library/history sync (`S11`/`S22`).

### Current truth

- **Phase 1 Complete:** `20261216000300_s11_s29_watermarks_and_partitions.sql` is live on `dbgtvzgwixerhnwvhtil`: added `source_context`, `source_id`, and `continuation_token` to `user_handoff_queue_snapshot`, and shipped the atomic `claim_active_playback_epoch` CAS RPC (`PlaneCPresenceClient.claimActivePlaybackEpoch`), pinned by `supabase/sql/tests/11_sync_v5_watermarks_and_handoff.sql`.
- **Phase 2 Complete:** `20261216000400_s29_realtime_publication.sql` is live on `dbgtvzgwixerhnwvhtil` (`user_sync_state` + `user_playback_handoff` published to `supabase_realtime`); shipped `SupabaseRealtimeClient` (Phoenix Channels v2, 4s `phx_reply` watchdog, `PlatformNetworkMonitor` across Android/JVM/WasmJS/iOS, in-band JWT rotation, 4-sample NTP min-RTT clock filter) and `RealtimeSyncWakeupCoordinator` (`SupabaseRealtimeClientTest`, `RealtimeSyncWakeupCoordinatorTest`).
- **Phase 3 Complete:** Added `:streamify-continuity` (`streamify-modules/continuity/`, registered in `settings.gradle.kts`) with `< 1.5 KB` `ConnectStateSync` / `ConnectCommand` / `ConnectHandoffIntent` wire models, `PlaybackCommandArbitrator` (128-slot `cmd_id` dedup ring, 40 ms trailing-edge conflated `SET_VOLUME`/`SEEK` channels, causal mutation tokens), `FractionalQueueEngine` (UUIDv7 + Base-62 LexoRank + FNV-1a `queue_hash` + 16-op delta ring), and `ConnectSessionCoordinator` (two-phase `HANDOFF_INTENT` + `claimEpoch` CAS, dead-reckoning playhead, partition self-fencing, 1,500 ms optimistic rollback, and quarantine air-gap), pinned by `ConnectSessionSimulationTest`.
- **Phase 4 Complete:** Wired `:streamify-continuity` into `composeApp/build.gradle.kts`, implemented `ConnectPlaybackBridge` (over `MediaPlayerHandler` with causal mutation tokens, `VAULT_PRIVATE` (`S28`) / `ListenTogether` air-gaps, and Presence device roster), `continuityModule` Koin DI across Android/JVM/WasmJS/iOS, `ConnectViewModel`, and `ConnectDeviceSheet` hosted in `NowPlayingScreen`, pinned by `ConnectQuarantineAndBridgeTest` and [ADR-037](../adr/ADR-037-s29-realtime-continuity-protocol.md).
- **Player-thread confinement (crash fix, 2026-12-16):** `ConnectPlaybackBridge`'s effects and handler-observer jobs run on an injected `mainDispatcher` (Dispatchers.Main in production), and `MediaPlayerHandlerConnectPort` dispatches seek/volume/track-load to its Main `portScope` like play/pause/skip — the bridge's Default scope previously read `getPlayerDuration()`/`player.volume` and seeked off the player application thread, crashing authenticated playback with `IllegalStateException: Player is accessed on the wrong thread` (Vivo/Android 16) once the device became ACTIVE_SPEAKER. Pinned by `ConnectPlayerThreadTest` (duration reads and port seek/volume must not land on Dispatchers.Default) plus the adapter-side guard in `patches/core/0042` (`S06`).
- **Connect Bridge & Metadata Phase 1:** `ConnectSessionCoordinator.requestHandoffToSelf` and `SupabaseConnectTransport.claimEpoch` forward `trackTitle`, `artistName`, and `artworkUrl` to `claimActivePlaybackEpoch`; `ConnectPlaybackBridge` publishes `STATE_SYNC` on `ACTIVE_SPEAKER` track changes, shuffle/repeat transitions, and `onLocalSeek`; `handleEffect` wires `SET_SHUFFLE`, `SET_REPEAT`, and authoritative `QUEUE_INSERT`/`QUEUE_MOVE`/`QUEUE_DELETE`/`SET_QUEUE` mutations; `NtpClockFilter.seedOffsetMs` seeds initial clock skew from `SupabaseRpcExecutor.estimatedClockOffsetMs`. Pinned by `ConnectSessionSimulationTest`, `ConnectQuarantineAndBridgeTest`, and `SupabaseRealtimeClientTest`.
- **Cold-Boot & Late-Join Hydration Phase 2:** `ConnectPlaybackBridge` invokes `PlaneCPresenceClient.getLivePresence` on `RealtimeEvent.Connected` and hydrates `ConnectSessionCoordinator` (`hydrateFromRemoteSnapshot` with `stateSeq = 0L`) when the handoff owner is live (falling back to `dormantHandoff` when offline); `ACTIVE_SPEAKER` re-broadcasts `STATE_SYNC` on `PresenceDiff.joins` (`onRemoteDeviceJoined`), with `(epoch, seq)` fencing preventing stale DB snapshots from overwriting newer WebSocket `STATE_SYNC` frames. Pinned by `ConnectSessionSimulationTest` and `ConnectQuarantineAndBridgeTest`.
- **PlaybackSurfaceRouter & UI Parity Phase 3:** Added `PlaybackSurfaceRouter` (`PlaybackSurfaceState` with 250 ms dead-reckoning playhead ticker and `"Playing on <Device>"` `activeTargetBanner`), wired into `SharedViewModel` (`playbackSurface`, `onUIEvent`, and `loadMediaItemFromTrack` remote `PLAY_TRACK` interception), `App.kt` (`isShowMiniPlayer` reveals MiniPlayer when `CONTROLLER`), `MiniPlayer.kt` (Android + Desktop remote track/playhead projection), and `NowPlayingScreen.kt` (clickable `"Playing on <Device>"` pill). Pinned by `PlaybackSurfaceRouterTest`.
- **Multi-Device Target Transfer Phase 4:** Added `ConnectCommandType.TRANSFER_TO_DEVICE` and `ConnectSessionCoordinator.requestTransferToDevice(targetDeviceId)` so any device can transfer playback to another online device (triggering `requestHandoffToSelf()` on the target), wired `ConnectViewModel.transferPlaybackToDevice`, and updated `ConnectDeviceSheet` with an `"Listening on this device"` active-speaker header and clickable `"Tap to transfer"` device rows. Pinned by `ConnectSessionSimulationTest`.
- **Root Connect Sheet, MiniPlayer Cast Button & `NowPlayingScreen` Cutover (Steps 1–2):** Hoisted `ConnectDeviceSheet` to `App.kt` root overlay driven by `SharedViewModel.isConnectSheetVisible` (`openConnectSheet()` / `dismissConnectSheet()`) and added the stateful `MusicCast` button to `MiniPlayer.kt` (primary tint when `CONTROLLER`, online-device dot when `hasOtherOnlineDevices`); added `PendingSeek` optimistic seekbar lock (`1,500 ms` lease until `stateSeq` advances) in `PlaybackSurfaceRouter`, asynchronous Room `RemoteMetadataEnricher` sidecar in `SharedViewModel`, and `surfaceScreenData` / `surfaceTimeline` / `surfaceControllerState` cutover in `NowPlayingScreen.kt`. Pinned by `PlaybackSurfaceRouterTest`.
- **Solo Checkpoint Worker & Speaker Queue Reconciler (Steps 3–4):** Added epoch-fenced `checkpoint_active_playback` RPC (`20261217000000_s29_checkpoint_active_playback.sql`, `PlaneCPresenceClient.checkpointActivePlayback`) and `ConnectPlaybackBridge` dual-lane `HandoffCheckpointWorker` (500 ms debounced track/context lane + immediate 2 s-throttled pause/lifecycle flush); added `ConnectCommand.trackSummary` (`tsum`) hydration in `PlaybackSurfaceRouter` / `SharedViewModel`, `loadTrackWithSummary` + `applyQueueCommand` on `ConnectPlayerPort` / `MediaPlayerHandlerConnectPort`, and `isApplyingRemoteQueueMutation` re-entrancy guard. Pinned by `ConnectQuarantineAndBridgeTest`.

### Interfaces

- `claim_active_playback_epoch` RPC (`PlaneCPresenceClient`) ↔ `user_playback_handoff` / `user_handoff_queue_snapshot`.

### Decisions and specs

- Decision: [ADR-037: S29 Real-Time Continuity Protocol & Sync v5 Watermarks](../adr/ADR-037-s29-realtime-continuity-protocol.md)
- Spec: [RFC-010: Real-Time Multi-Device Continuity & Sync v5 Remediation](../rfc/RFC-010-realtime-continuity-and-sync-v5.md)

### Known limits / debt

- Migration `20261217000000_s29_checkpoint_active_playback.sql` must be applied to the live Supabase project (`dbgtvzgwixerhnwvhtil`), and Gradle compilation + 2-device E2E verification remain to be run in CI/device testing.

## Playlist Collaboration (Plane G)

### Owns

- **Cloud Aggregate Log (`Plane G`, `supabase/migrations/20261216000000_plane_g_playlist_collaboration.sql`):**
  - `playlists.head_seq`, `playlists.member_count`, server-maintained `playlists.is_collaborative`, and `playlist_tracks.entry_epoch`.
  - `playlist_members`, `playlist_invites` (SHA-256 `token_hash`), `playlist_oplog` (180-day retention), `collab_rate_limits` (zero client grants), and `playlist_reports`.
  - Recursion-safe `private.playlist_role(playlist_id)` helper and `SELECT`-only `FORCE ROW LEVEL SECURITY` policies.
  - `SECURITY DEFINER` RPCs: `sync_playlist_heads`, `pull_playlist_snapshot`, `pull_playlist_delta`, `push_playlist_ops` (with `entry_epoch` anti-ABA protection and server-atomic `order_rebalanced` when `sort_key` > 64 chars), `create_playlist_invite`, `preview_playlist_invite` (sanitized 8-field preview card), `accept_playlist_invite`, `revoke_playlist_invite`, `set_member_role`, `remove_member`, `leave_playlist`, and `restore_playlist` (30-day trash window).
  - Legacy `sync_push_v5` fence returning `UPGRADE_REQUIRED` when targeting collaborative playlists.

### Does not own

- Personal sync planes A–F (owned by S11/S22).
- Core Room v29 local persistence (`patches/core/0040`, scheduled for Phase 2B).
- Client `PlaneGPlaylistClient`, `PlaylistSyncEngine`, and collaborative UI surfaces (scheduled for Phases 2B–2C).

### Current truth

- **Phase 2A Complete:** Migration `20261216000000_plane_g_playlist_collaboration.sql` is applied live on `dbgtvzgwixerhnwvhtil`, dropping the unused `playlists.collaborator_ids` column (`0` non-empty rows) and deploying all `Plane G` tables, `FORCE RLS` policies, and RPCs.
- `supabase/sql/tests/09_playlist_collaboration.sql` is wired into `.github/workflows/ci.yml` (`supabase-rls`) and passed against live `dbgtvzgwixerhnwvhtil`, verifying private-playlist preview isolation, the Owner/Editor/Viewer/Stranger permission matrix, `entry_epoch` anti-ABA protection, server-atomic `order_rebalanced`, `sync_push_v5` `UPGRADE_REQUIRED` rejection, and `restore_playlist`.
- Pull-Only sync (`sync_playlist_heads()` + 30s active-screen poll) is locked for v1 per the M1 Realtime spike ([S22](S22-supabase.md)).
- **Phase 2B Complete:** Cut `patches/core/0040-unified-playlist-sync-v29.patch` (Room v29 `AutoMigration(28, 29)`, `PlaylistCollabDao`, `playlist_outbox_op`, `playlist_member_cache`, `playlist_sync_cursor`, `FractionalIndex` in `core/domain`, `PlaylistSyncWriteGuard`), implemented `PlaneGPlaylistClient` (`PlaneGPlaylistClientTest`), `PlaylistSyncEngine`, `PlaylistSyncStore`, `NoOpPlaylistRealtimeDoorbell` (`PlaylistSyncEngineTest`), wired `syncV5Module`, and added `planeGPlaylistFenceEnabled` in `StreamifySyncEngine`.
- **Phase 2C Complete:** Added `CollabFeatureFlags` (hiding collab affordances on Wasm), `PlaylistCollaborationViewModel` (role permissions, `#t=` SHA-256 invite minting, pre-auth deep-link stash, preview/accept, member role/remove/leave, Keep-a-Copy/Discard recovery, `addedByMap` state), unified `UserAvatar`, `PlaylistCollabComponents`, `SimpIcons.Lock`, `collab_*` string resources, `parsePlaylistJoinDeepLink` (`AppLinks.kt`), `RoomPlaylistSyncStore` (`nonWasmMain`) wired via `createPlatformPlaylistSyncStore()` in `SyncV5Module`, and host wiring in `LocalPlaylistScreen`, `CreateSheet`, and `App.kt` (`JoinPlaylistPreviewModalSheet`), verified by `PlaylistCollaborationViewModelTest`, `RoomPlaylistSyncStoreTest`, and `ViewModelModuleGraphTest`.
- **Phase 3 Complete (Fast-Follows):** Applied `supabase/migrations/20261216010000_plane_g_phase3_fast_follows.sql` live on `dbgtvzgwixerhnwvhtil` and verified `supabase/sql/tests/10_playlist_collaboration_phase3.sql` live (wired into `ci.yml`). Added `realtime.messages` RLS policy `playlist_collab_realtime_select` + `tg_plane_g_broadcast_head_seq` (`realtime.send`), `PlaneGRealtimeClient` (using existing `libs.ktor.client.websockets` catalog dependency in `:streamify-supabase` for Phoenix v1 WebSockets without `supabase-kt`), `KtorPlaylistRealtimeDoorbell` wired in `SyncV5Module`, paged `pull_playlist_activity`, targeted people search/inbox (`search_collaborator_candidates`, `create_targeted_playlist_invite`, `get_my_playlist_invites`, `accept_targeted_playlist_invite`, `decline_playlist_invite`), 30-day trash listing (`get_deleted_collaborative_playlists`), `report_playlist`, and corresponding UI (`ActivityHistoryModalSheet`, people search inside `LinkInviteModalSheet`, `PendingInvitesModalSheet`, `TrashPlaylistsModalSheet`, `ReportPlaylistDialog`).

### Decisions and specs

- [ADR-036: Plane G Unified Per-Playlist Aggregate Sync & Collaboration](../adr/ADR-036-plane-g-playlist-collaboration.md)

### Known limits / debt

- Room v30 `LocalPlaylistEntity.tracks` JSON column removal remains deferred until legacy library/sidebar/brain readers (`LibrarySidebarViewModel`, `RoomLibraryAdapter`, `RoomBrainBootstrapMiner`, `ModalBottomSheet`) migrate exclusively to `PairSongLocalPlaylist`.

<!-- doc-verified-against: abb347b07972ca31e0a2d5dd81f20238a131571d -->
