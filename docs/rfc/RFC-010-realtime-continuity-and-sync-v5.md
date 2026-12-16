# RFC-010: Real-Time Multi-Device Continuity (`S29`) & Sync v5 Remediation (`S11`/`S22`)

* **Status:** Accepted (Phase 1 implemented)
* **Date:** 2026-12-16
* **Owner:** Core engineering / sync
* **Subsystems:** [S11](../systems/S11-sync-engine.md), [S22](../systems/S22-supabase.md), [S29](../systems/S29-realtime-continuity.md)

## Problem

1. **Sync v5 (`S11`/`S22`) split-brain & data-loss gaps:** `StreamifySyncEngine` (v4) and `StreamifySyncCoordinator` (v5) raced at startup in `App.kt`, `PlaybackEventPipeline` used volatile `InMemoryPlaybackEventStorage`, `sync_pull_telemetry_v5` watermarked by `utc_ms` (vulnerable to Postgres MVCC commit reordering), `sync_changelog_v5`/`sync_mutations_applied` grew past 100k+ unpruned rows, and `supabase_realtime` had zero published tables.
2. **No real-time multi-device continuity:** `QueueEntity` was local-only, `user_handoff_queue_snapshot` had 0 rows, and there was no sub-50 ms control plane for same-account play/pause/seek/skip/volume/queue/handoff across non-Wi-Fi networks.

## Proposal (4-Phase Hardened Architecture)

1. **Three-Plane Multiplexed Topology (`realtime:user:<uid>`):**
   - **Plane 0 (Ephemeral Reflex, 15–45 ms):** Supabase Realtime Broadcast for transport commands, 40 ms conflated volume/seek channels, 128-slot discrete `cmd_id` deduplication, 60/120fps dead-reckoned playhead anchors (±8 ms NTP min-RTT clock filter), and UUIDv7 + fractional-index queue deltas (`< 1.5 KB` `STATE_SYNC`).
   - **Plane 1 (Lease & Session, 60–120 ms):** Two-phase handoff (`HANDOFF_INTENT` ~25 ms pre-mute + atomic `claim_active_playback_epoch` CAS RPC) and `user_handoff_queue_snapshot` with `source_context`/`source_id`/`continuation_token`.
   - **Plane 2 (Durable Convergence, 150–400 ms):** Local durable outbox + `user_sync_state` (`library_head_rev`, `activity_head_rev`) O(1) Realtime wake-up doorbell + 30s fallback polling + offline WAL compaction.
2. **Database & Partitioning (`S22`):**
   - Publish only `user_sync_state` and `user_playback_handoff` to `supabase_realtime`.
   - Monthly range-partition `sync_changelog_v5` and `sync_mutations_applied` with `pg_cron` `DROP TABLE` retention (`maintain_sync_v5_partitions`).
3. **Privacy & Quarantine Invariants:**
   - `VAULT_PRIVATE` (`S28`) and active `ListenTogether` rooms detach `S29` before serialization.

<!-- doc-verified-against: 74e9b70440805d2b725cec64e88dd27cbe33952d -->
