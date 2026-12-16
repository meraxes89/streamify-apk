# ADR-037: S29 Real-Time Continuity Protocol & Sync v5 Watermarks

* Status: Accepted
* Date: 2026-12-16
* Verified against: 0f4d4c91a6eff40fe9a97e719cf81fcaa79e6e6a

## Context

Prior to this decision, multi-device sync relied on boot-only `StreamifySyncEngine` (v4) and `StreamifySyncCoordinator` (v5) racing on `sync_change`, volatile `InMemoryPlaybackEventStorage`, `utc_ms`-watermarked telemetry pulls vulnerable to Postgres MVCC commit reordering, unpruned `sync_changelog_v5`/`sync_mutations_applied` tables (>100k rows), zero Supabase Realtime publications, and no real-time playback/queue/handoff continuity. See [RFC-010](../rfc/RFC-010-realtime-continuity-and-sync-v5.md).

## Decision

1. **Three-Plane Multiplexed Realtime Topology (`realtime:user:<uid>`):**
   - **Plane 0 (Ephemeral Reflex):** Supabase Realtime Broadcast via `SupabaseRealtimeClient` (Phoenix Channels v2 over `ktor-client-websockets`, 4s `phx_reply` watchdog, OS `PlatformNetworkMonitor` 0 ms cutover, in-band JWT rotation, 4-sample NTP min-RTT clock filter) for sub-50 ms control, 40 ms conflated `SET_VOLUME`/`SEEK` scrub channels, 128-slot `cmd_id` deduplication, `< 1.5 KB` `STATE_SYNC`, and UUIDv7 + Base-62 LexoRank queue deltas.
   - **Plane 1 (Lease & Session):** Two-phase handoff (`HANDOFF_INTENT` ~25 ms pre-mute + atomic `claim_active_playback_epoch` CAS RPC on `user_playback_handoff`) with partition self-fencing.
   - **Plane 2 (Durable Convergence):** `PersistentPlaybackEventStorage`, `LegacyV4DrainBarrier`, and `user_sync_state` (`head_rev`, `activity_head_rev`) O(1) Realtime wake-up doorbell + 30s fallback polling.
2. **Minimalist Realtime Publication & Partitioned Retention:** Publish only `user_sync_state` and `user_playback_handoff` (`REPLICA IDENTITY DEFAULT`), and monthly range-partition `sync_changelog_v5` and `sync_mutations_applied` with `pg_cron` `DROP TABLE` retention (`maintain_sync_v5_partitions`).
3. **Quarantine & Module Isolation:** `:streamify-continuity` stays pure KMP; `ConnectPlaybackBridge` lives in `composeApp` over `MediaPlayerHandler` (zero edits to `core/`) and detaches on `VAULT_PRIVATE` (`S28`) or active `ListenTogether` rooms.

## Consequences

- **Positive:** Sub-50 ms remote playback/volume/seek/handoff across any network (4G/5G/Wi-Fi/VPN), zero-loss local outboxes, gap-safe monotonic telemetry pulls, and O(1) Realtime fanout.
- **Negative:** Requires two active-user tables in `supabase_realtime` and client migration from legacy v4 `StreamifySyncEngine` (mitigated via `LegacyV4DrainBarrier` and preserved v4 server shims).

## Compliance

- Enforced by `11_sync_v5_watermarks_and_handoff.sql`, `SupabaseRealtimeClientTest`, `RealtimeSyncWakeupCoordinatorTest`, `LegacyV4DrainAndWatermarkTest`, `ConnectSessionSimulationTest`, and `ConnectQuarantineAndBridgeTest`.

<!-- doc-verified-against: 74e9b70440805d2b725cec64e88dd27cbe33952d -->
