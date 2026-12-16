---
id: S29
title: Real-time continuity
tier: feature
status: active
owner: core-engineering
sources: [supabase/migrations/20261216000000_s11_s29_watermarks_and_partitions.sql, supabase/migrations/20261216010000_s29_realtime_publication.sql, streamify-modules/supabase/src/commonMain/kotlin/com/streamify/supabase/v5/PlaneCPresenceClient.kt, streamify-modules/supabase/src/commonMain/kotlin/com/streamify/supabase/realtime/SupabaseRealtimeClient.kt, streamify-modules/continuity/build.gradle.kts, streamify-modules/continuity/src/commonMain/kotlin/com/streamify/continuity/ConnectSessionCoordinator.kt, streamify-modules/continuity/src/commonMain/kotlin/com/streamify/continuity/arbiter/PlaybackCommandArbitrator.kt, streamify-modules/continuity/src/commonMain/kotlin/com/streamify/continuity/queue/FractionalQueueEngine.kt, composeApp/src/commonMain/kotlin/com/streamify/continuity/bridge/ConnectPlaybackBridge.kt, composeApp/src/commonMain/kotlin/com/streamify/continuity/di/ContinuityModule.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/viewModel/ConnectViewModel.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/ConnectDeviceSheet.kt]
tests: [supabase/sql/tests/09_sync_v5_watermarks_and_handoff.sql, streamify-modules/supabase/src/commonTest/kotlin/com/streamify/supabase/realtime/SupabaseRealtimeClientTest.kt, streamify-modules/continuity/src/commonTest/kotlin/com/streamify/continuity/ConnectSessionSimulationTest.kt, composeApp/src/commonTest/kotlin/com/streamify/continuity/ConnectQuarantineAndBridgeTest.kt]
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
- **Phase 3 Complete:** Added `:streamify-continuity` (`streamify-modules/continuity/`, registered in `settings.gradle.kts`) with `< 1.5 KB` `ConnectStateSync` / `ConnectCommand` / `ConnectHandoffIntent` wire models, `PlaybackCommandArbitrator` (128-slot `cmd_id` dedup ring, 40 ms trailing-edge conflated `SET_VOLUME`/`SEEK` channels, causal mutation tokens), `FractionalQueueEngine` (UUIDv7 + Base-62 LexoRank + FNV-1a `queue_hash` + 16-op delta ring), and `ConnectSessionCoordinator` (two-phase `HANDOFF_INTENT` + `claimEpoch` CAS, dead-reckoning playhead, partition self-fencing, 1,500 ms optimistic rollback, and quarantine air-gap), pinned by `ConnectSessionSimulationTest`.
- **Phase 4 Complete:** Wired `:streamify-continuity` into `composeApp/build.gradle.kts`, implemented `ConnectPlaybackBridge` (over `MediaPlayerHandler` with causal mutation tokens, `VAULT_PRIVATE` (`S28`) / `ListenTogether` air-gaps, and Presence device roster), `continuityModule` Koin DI across Android/JVM/WasmJS/iOS, `ConnectViewModel`, and `ConnectDeviceSheet` hosted in `NowPlayingScreen`, pinned by `ConnectQuarantineAndBridgeTest` and [ADR-036](../adr/ADR-036-s29-realtime-continuity-protocol.md).

## Interfaces

- `claim_active_playback_epoch` RPC (`PlaneCPresenceClient`) ↔ `user_playback_handoff` / `user_handoff_queue_snapshot`.

## Decisions and specs

- Decision: [ADR-036: S29 Real-Time Continuity Protocol & Sync v5 Watermarks](../adr/ADR-036-s29-realtime-continuity-protocol.md)
- Spec: [RFC-010: Real-Time Multi-Device Continuity & Sync v5 Remediation](../rfc/RFC-010-realtime-continuity-and-sync-v5.md)

## Known limits / debt

- Phases 2–4 (Realtime WebSocket transport, `:streamify-continuity`, and Connect UI) are not yet implemented.

<!-- doc-verified-against: 0f4d4c91a6eff40fe9a97e719cf81fcaa79e6e6a -->
