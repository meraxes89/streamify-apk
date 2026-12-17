# ADR-036: Plane G Unified Per-Playlist Aggregate Sync & Collaboration

* Status: Accepted
* Date: 2026-12-16
* Verified against: `0f4d4c91a6eff40fe9a97e719cf81fcaa79e6e6a`

## Context

The initial collaborative playlist draft proposed bolting multi-writer collaboration onto the personal v5 sync mailbox (`sync_changelog_v5`) using synchronous write-time fan-out across every member's `user_sync_state` row. Under concurrent edits, that design introduces:
1. $O(M)$ write amplification and cross-user Postgres row-lock convoys stalling unrelated personal syncs.
2. A private-playlist invite preview blocked by its own RLS before `accept_playlist_invite`.
3. An ABA resurrection race on concurrent move-vs-remove-vs-re-add operations.
4. Client-initiated multi-op Base62 key rebalance storms and an $O(N^2)$ `DataStoreSyncV5Store` serialization cliff.

## Decision

Unify all cloud playlists (solo and collaborative) onto a **Per-Playlist Monotonic Aggregate Log (`Plane G`)** with an isolated transactional Room outbox (`playlist_outbox_op`):
- **Single-Row Write Lock:** `push_playlist_ops` locks exactly one `playlists` row (`FOR UPDATE`), increments `head_seq`, and appends to `playlist_oplog` ($O(1)$ write cost regardless of collaborator count).
- **Anti-ABA & Rebalance Safety:** `playlist_tracks.entry_epoch` is stamped on insert/resurrection and checked on `track_moved` (`STALE_MOVE` on mismatch); `sort_key` > 64 chars triggers a server-atomic 4-char Base62 rebalance (`order_rebalanced`) inside the same transaction.
- **Preview & Token Hygiene:** `preview_playlist_invite(token_hash)` runs as `SECURITY DEFINER` and returns a sanitized 8-field preview card without exposing tracks or collaborators; raw tokens travel only in URL fragments (`#t=`) and are stored as SHA-256 hashes.
- **Pull-Only v1 Transport:** Per the M1 Realtime spike (`realtime.messages` `MissingPartition` on `private: true`), v1 ships Pull-Only (`sync_playlist_heads()` + 30s `Lifecycle.State.RESUMED`-gated active-screen poll) behind `PlaylistRealtimeDoorbell`, with `PlaylistSyncEngine` serializing per-playlist sync/push via per-entity locks and single-flight coalescing while `PlaylistCollaborationViewModel` projects reactive `PlaylistSyncStore` state.
- **Legacy Fence:** `sync_push_v5` rejects mutations targeting `is_collaborative = TRUE` playlists with `UPGRADE_REQUIRED`.

## Consequences

- Eliminates cross-user lock convoys, $O(M)$ fan-out amplification, and ABA move resurrections.
- Decouples playlist sync from `DataStoreSyncV5Store` and legacy `StreamifySyncEngine` 3-drainer races.
- Requires Room v29 (`patches/core/0040`) and `PlaneGPlaylistClient` / `PlaylistSyncEngine` in Phase 2B before client rollout.

## Compliance

- Enforced by `supabase/sql/tests/09_playlist_collaboration.sql` in `.github/workflows/ci.yml` (`supabase-rls` job) and `FORCE ROW LEVEL SECURITY` on all `Plane G` tables.

<!-- doc-verified-against: 9822e59eb529cb034c31fdb441929f95dacba37c -->
