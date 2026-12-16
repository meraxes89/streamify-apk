---
id: S29
title: Real-time continuity
tier: feature
status: planned
owner: core-engineering
sources: [supabase/migrations/20261216000000_s11_s29_watermarks_and_partitions.sql, streamify-modules/supabase/src/commonMain/kotlin/com/streamify/supabase/v5/PlaneCPresenceClient.kt]
tests: [supabase/sql/tests/09_sync_v5_watermarks_and_handoff.sql]
---

# S29 — Real-time continuity (Streamify Connect)

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Same-account real-time playback control, dead-reckoned playhead sync, remote volume, fractional-indexed queue sync, and two-phase epoch-fenced device handoff over Supabase Realtime.

## Does not own

- Multi-user social rooms (`ListenTogether` in `core/service/listenTogether/` and `S21`), local player engines (`S06`/`S07`), or durable library/history sync (`S11`/`S22`).

## Current truth

- **Phase 1 Complete:** `20261216000000_s11_s29_watermarks_and_partitions.sql` is live on `dbgtvzgwixerhnwvhtil`: added `source_context`, `source_id`, and `continuation_token` to `user_handoff_queue_snapshot`, and shipped the atomic `claim_active_playback_epoch` CAS RPC (`PlaneCPresenceClient.claimActivePlaybackEpoch`), pinned by `supabase/sql/tests/09_sync_v5_watermarks_and_handoff.sql`.
- **Phase 2 Complete:** `20261216010000_s29_realtime_publication.sql` is live on `dbgtvzgwixerhnwvhtil` (`user_sync_state` + `user_playback_handoff` published to `supabase_realtime`); shipped `SupabaseRealtimeClient` (Phoenix Channels v2, 4s `phx_reply` watchdog, `PlatformNetworkMonitor` across Android/JVM/WasmJS/iOS, in-band JWT rotation, 4-sample NTP min-RTT clock filter) and `RealtimeSyncWakeupCoordinator` (`SupabaseRealtimeClientTest`, `RealtimeSyncWakeupCoordinatorTest`).
- **Phases 3–4 Planned:** `:streamify-continuity` deterministic core, `ConnectPlaybackBridge` over `MediaPlayerHandler`, and Connect UI are specified in [RFC-010](../rfc/RFC-010-realtime-continuity-and-sync-v5.md).

## Interfaces

- `claim_active_playback_epoch` RPC (`PlaneCPresenceClient`) ↔ `user_playback_handoff` / `user_handoff_queue_snapshot`.

## Decisions and specs

- Spec: [RFC-010: Real-Time Multi-Device Continuity & Sync v5 Remediation](../rfc/RFC-010-realtime-continuity-and-sync-v5.md)

## Known limits / debt

- Phases 2–4 (Realtime WebSocket transport, `:streamify-continuity`, and Connect UI) are not yet implemented.

<!-- doc-verified-against: 0f4d4c91a6eff40fe9a97e719cf81fcaa79e6e6a -->
