---
id: S22
title: Supabase
tier: backend
status: active
owner: backend-data
sources: [supabase/]
tests: [supabase/sql/tests/]
---

# S22 — Supabase

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Postgres schema, migrations, RLS policies, RPCs, triggers, realtime publications and the device fleet tables.

## Does not own

- Local persistence (S10) and client sync (S11) policies — this layer stores, it does not decide client state.

## Current truth

- Plane A Delta Sync v5 (`20261201000000_v5_plane_a_expand_and_backfill.sql`, `20261201000100_v5_plane_a_rpcs_and_shim.sql`) is deployed on `dbgtvzgwixerhnwvhtil` per [ADR-011](../adr/ADR-011-sync-v5-six-plane-architecture.md), replacing `tg_*_changelog` triggers with `sync_push_v5`, `sync_pull_v5`, `sync_bootstrap_v5`, `sync_gc_v5`, single-policy `FORCE ROW LEVEL SECURITY`, and v4 compatibility shims (`sync_push`/`sync_pull`).
- Plane B Append-Only Event Ingestion (`20261201000200_v5_plane_b_events_and_wrapped.sql`) is deployed on `dbgtvzgwixerhnwvhtil`: monthly range-partitioned `user_listening_history` + 30-day `playback_session_checkpoints` + `user_listening_daily`, `user_search_state` (`clear_epoch`) + `(user_id, query_norm)` `user_search_history`, `user_wrapped_snapshots`, `v_user_listening_daily`/`v_user_graph_summary` views, `tg_history_changelog`/`tg_search_changelog` dropped, daily `pg_cron` job `plane-b-partition-maintenance` (`maintain_plane_b_partitions`), all 10 Plane B RPCs, and v4 `sync_push` shim routing for `history`/`search`.
- Plane C Real-Time Presence & Device Fleet (`20261201000300_v5_plane_c_presence_and_fleet.sql`) is deployed on `dbgtvzgwixerhnwvhtil` per [ADR-011](../adr/ADR-011-sync-v5-six-plane-architecture.md): TTL-leased `user_presence` + `v_live_presence`, durable `user_playback_handoff`, platform-normalized `user_devices`, `user_daily_activity`, `service_role`-only `admin_fleet_overview` / `admin_active_users_overview`, `_plane_c_is_device_revoked` + 2-minute throttled `_plane_c_touch_activity` (`streamify.trusted_activity_touch`), all 6 Plane C RPCs + legacy `heartbeat_presence` bridge, and `pg_cron` maintenance.
- Plane D Authoritative Catalog & Hydration (`20261201000400_v5_plane_d_catalog_and_hydration.sql`) is deployed on `dbgtvzgwixerhnwvhtil`: `artist_index`, `album_index`, trust-tiered `track_index`, `service_role`-only `catalog_enrichment_queue` (`SKIP LOCKED`), read-only catalog RLS + hint-only `tg_tracks_view_upsert()` shim, `get_tracks_batch`, `ingest_track_hints`, S21 worker RPCs (`claim_catalog_enrichment_batch`, `upsert_catalog_authoritative`, `complete_catalog_enrichment_batch`), `sync_pull_v5` catalog sidecar, `tg_plane_d_seed_track`, and `fetch_listening_history` catalog `LEFT JOIN`.
- Plane F Companion Read-Models, Admin Analytics & Shelves (`20261201000500_v5_plane_f_companions_and_shelves.sql`) is deployed on `dbgtvzgwixerhnwvhtil`: epoch-locked `user_handoff_queue_snapshot`, `update_active_session_v5` / `fetch_active_session_v5` (delegating to Plane C), `is_admin()`-gated `get_admin_dashboard_stats` / `get_admin_edge_compute_stats` / `get_admin_top_tracks` / `get_admin_fleet_overview`, $k$-anonymous (`>= 3`) `mv_shelf_community_hits` / `mv_shelf_hourly_community_tracks` + `get_hybrid_home_shelves`, and `pg_cron` refresh jobs. The Admin Command Center (`S27`) consumes the dashboard-stats and top-tracks RPCs through typed DTOs in `PlaneFCompanionClient` (`AdminDashboardStatsDto`, `AdminTopTracksResponseDto`); the hand-rolled telemetry aggregation and Jam/Comments/Broadcast stubs in `SupabaseAdminClient` were deleted in #527 Phase 1, leaving only `getUsersPage`/`getUserById`/`setUserAdminRole` there. Per-listener profile reads follow the same gated-RPC pattern: `get_admin_listener_devices` (`20261214000000`, extended `20261216000000`) plus `get_admin_listener_activity` / `get_admin_listener_history` (`20261216000100_admin_listener_activity_history.sql`, `SECURITY DEFINER` + `is_admin()` → 42501 over `user_listening_daily` / `user_listening_history`; source tables keep owner-only FORCE RLS — no admin SELECT policies) and `get_admin_listener_top` / `get_admin_listener_library` / `get_admin_listener_presence` (`20261216000200_admin_listener_top_library_presence.sql`, same gate; library returns counts/playlist summaries only).
- The `supabase/sql/tests/` suite is hardened to Phase 6 (#623): `05_catalog_metadata_guards.sql` and `06_sync_v5_catalog_and_contribute.sql` now carry explicit `RAISE EXCEPTION` assertions (previously plain `ASSERT`s), and two new suites cover the December migrations that had none — `07_tracks_read_boundary_and_announcements.sql` (the sealed `public.tracks` view never leaks NULL/sentinel stubs, carries its own API-role grants — the `20261206000000` seal now `GRANT SELECT`s the view like Plane B's views — and rejects client writes; `get_tracks_batch` auth gate / 200-id cap / stub-missing / unchanged short-circuit; `user_announcements` RLS isolation and `get_targeted_announcements` filtering + Kotlin key shape) and `08_wrapped_and_admin_audit.sql` (`playback_telemetry_v5` owner RLS, `sync_push/pull_telemetry_v5` UNAUTHENTICATED/idempotency/normalization; `log_admin_action` guards, admin-only audit reads, `set_user_admin_role` self-demotion rejection + atomic audit writes, S27 dashboard/top-tracks envelopes). All suites run in the `ci.yml` `supabase-rls` job with `ON_ERROR_STOP=1`; SQL↔Kotlin DTO key parity is pinned by `Phase6RpcContractJsonTest` in `streamify-modules/supabase`.
- Admin audit log (`20261209000000_admin_audit_log.sql`) is deployed on `dbgtvzgwixerhnwvhtil`: append-only `public.admin_audit_log` (admin-select FORCE RLS, no client insert grant), `log_admin_action(p_action, p_target_id, p_metadata)` SECURITY DEFINER RPC (actor from `auth.uid()`, 42501 for non-admins), a `profiles_prevent_self_demotion` BEFORE UPDATE trigger, and `set_user_admin_role` replaced with a version that rejects self-demotion (42501) and writes the audit row in the same transaction. Additive only; no existing rows were modified.
- S20 Phase 2 Targeted User Announcements (`20261202000000_s20_user_announcements.sql`) is deployed on `dbgtvzgwixerhnwvhtil`: `public.user_announcements` with `FORCE ROW LEVEL SECURITY` (`user_id IS NULL OR user_id = auth.uid()` read, `is_admin` write) and `SECURITY DEFINER` RPC `public.get_targeted_announcements()` for `authenticated`.
- Phase 5 of the testing initiative (#622) pins the client side of the REST/RPC surface in `streamify-modules/supabase/src/commonTest/`: `SupabaseLibrarySyncClientTest`, `SupabaseFriendSyncClientTest`, and `SupabaseWrappedSyncClientTest` round-trip the legacy HTTP clients through the `SupabaseClient.setTestingEnvironment` MockEngine seam (paginated `user_likes` fetch with bearer headers, HTTP 5xx → `Result.failure`, signed-out no-ops, `v_live_presence`+`profiles` join filtering, deterministic Wrapped event UUIDs with duration clamps, and `applied=false`/foreign-user upload gates), all gated by CI via `:streamify-supabase:jvmTest` (desktop) and `:streamify-supabase:testAndroidHostTest` (Android).

- **Phase 1 Continuity & Partitioned Retention (`20261216000300_s11_s29_watermarks_and_partitions.sql`):** Deployed on `dbgtvzgwixerhnwvhtil`: added `user_sync_state.activity_head_rev` + `tg_user_listening_daily_bump_rev` trigger, backfilled `playback_telemetry_v5.user_telemetry_rev` (10,305 rows) with `telemetry_pull_v5(p_since_rev, p_limit)`, converted `sync_changelog_v5` (101,949 rows) and `sync_mutations_applied` (105,939 rows) to monthly range-partitioned tables with `pg_cron` job `sync_v5_partition_retention` (`maintain_sync_v5_partitions` 60-day `DROP TABLE` retention), added `source_context`/`source_id`/`continuation_token` to `user_handoff_queue_snapshot`, and shipped `claim_active_playback_epoch` CAS RPC; covered by `supabase/sql/tests/11_sync_v5_watermarks_and_handoff.sql`.

- **Phase 2 Realtime Publication (`20261216000400_s29_realtime_publication.sql`):** Deployed on `dbgtvzgwixerhnwvhtil`: published `public.user_sync_state` and `public.user_playback_handoff` to `supabase_realtime` (`REPLICA IDENTITY DEFAULT`, `user_id = auth.uid()` RLS).

- **Security, Partition & Advisor Hardening (`20261218010000_security_partition_and_advisor_hardening.sql`):** Deployed on `dbgtvzgwixerhnwvhtil`: fixed `maintain_sync_v5_partitions()` partition-month regex (`y([0-9]{4}m[0-9]{2})$`), backfilled `y2026m12` partitions, enforced `FORCE ROW LEVEL SECURITY` + `anon` revokes across all `sync_changelog_v5_*` and `sync_mutations_applied_*` child partitions (and future partitions created by `maintain_sync_v5_partitions`), set `security_invoker = true` on `public.tracks` (revoking `anon`), revoked `anon` `EXECUTE` on 7 `SECURITY DEFINER` functions (`checkpoint_active_playback`, `claim_active_playback_epoch`, `telemetry_pull_v5`, `get_server_time_ms`, `maintain_sync_v5_partitions`, `_plane_g_broadcast_head_seq`, `_tg_bump_activity_head_rev`), pinned `search_path` on `private._compute_blend_member_hash` and `private._plane_g_base62_4`, moved `vector` extension to `extensions`, wrapped `auth.uid()` in `(SELECT auth.uid())` across 6 vault/quota RLS policies, added 10 covering FK indexes, and unscheduled 2 duplicate `pg_cron` jobs; covered by `supabase/sql/tests/11_sync_v5_watermarks_and_handoff.sql`.

## Interfaces

- RPC/realtime → RLS-scoped rows → client sync cursor.

## Decisions and specs

- Spec: [RFC-002-backend-cloud-graph.md](../rfc/RFC-002-backend-cloud-graph.md)
- Decision: [ADR-003-hybrid-sqlite-supabase-sync](../adr/ADR-003-hybrid-sqlite-supabase-sync.md)
- Decision: [ADR-006-unified-hybrid-sync-v2](../adr/ADR-006-unified-hybrid-sync-v2.md)
- Decision: [ADR-008-server-contract-v4-and-sync-dataplane-hardening](../adr/ADR-008-server-contract-v4-and-sync-dataplane-hardening.md)
- Decision: [ADR-011-sync-v5-six-plane-architecture](../adr/ADR-011-sync-v5-six-plane-architecture.md)

## Known limits / debt

- Historical audits found RLS exposure and catalog cascade defects; see RFC-002.
- Planes B, C, D, and F migrations are next in sequence under `ADR-011`.
- **2026-12-16 Phase 0/1 Live DB & Realtime Spike Verification (`dbgtvzgwixerhnwvhtil`, `ap-south-1`):**
  - **Migrations & Dead Columns:** Verified live that `vault_files` (S28), `log_admin_action` (admin audit), and `get_admin_listener_devices` are deployed on `dbgtvzgwixerhnwvhtil`, and `public.playlists.collaborator_ids` has `0` non-empty rows across all live playlists (safe to drop in `Plane G`).
  - **Backups & Pooler:** `walg_enabled = true`, **`pitr_enabled = false`**, `backups = []` (no automated PITR on current plan), and Supavisor `pool_mode = transaction` on port `6543` (SCRAM auth). Because PITR is disabled, `Plane G` relies on 180-day `playlist_oplog` retention, 30-day soft-delete trash, and non-evicting client dead-letter recovery.
  - **M1 Realtime Private-Channel Authz Spike & Phase 3 Provisioning (`dbgtvzgwixerhnwvhtil`):** `realtime.messages` has `relrowsecurity = true` and daily partitions (`messages_2026_12_13..19`); Phase 3 (`20261216010000_plane_g_phase3_fast_follows.sql`) provisioned the `playlist_collab_realtime_select` RLS policy (`^playlist:<uuid>$` + `private.playlist_role(...) IS NOT NULL`) and `tg_plane_g_broadcast_head_seq` trigger (`realtime.send`). Live Phoenix v1 TLS WebSocket `phx_join` verified fail-closed `Unauthorized` for non-members. Pull-Only (`sync_playlist_heads()` + 30s active-screen poll) remains the resilient fallback behind `PlaylistRealtimeDoorbell`.

## Refinement backlog

- Keep migration numbering and RLS tests in the same PR as RPC changes.
- Verify and record live Supabase PITR RPO and Supavisor pooler mode before `Plane G` schema rollout.

<!-- doc-verified-against: 1793857acda798f5ffcbad15f1d3a7810aefc9db -->
