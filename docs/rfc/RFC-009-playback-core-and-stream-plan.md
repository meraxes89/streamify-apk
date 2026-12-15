# RFC-009: Pure-Kotlin Playback Core & Ahead-of-Time StreamPlan

* Status: Accepted
* Date: 2026-12-15
* Subsystems: [S06 — Playback engine](../systems/S06-playback-engine.md), [S07 — Desktop playback](../systems/S07-desktop-playback.md), [S12 — Stream resolution](../systems/S12-stream-resolution.md)
* Decision: [ADR-034](../adr/ADR-034-playback-contract-phase0-freeze.md)

## Context

Playback orchestration currently resides inside the upstream `core/` submodule across `CrossfadeExoPlayerAdapter.kt` (~3,555 lines) and `MediaServiceHandlerImpl.kt` (~3,137 lines), while `ResolvingDataSource` in `Media3ServiceModule.kt` performs provider-switching and upgrade races mid-read on ExoPlayer's loader thread. This coupling has required 38 stacked patches in `patches/core/` and leaves the core state machine without a deterministic unit-test harness.

## Proposal

Split the architecture into a pure-Kotlin KMP boundary and a two-phase rollout:

1. **Phase 0 (Contract Freeze — `:streamify-playback-contract`):**
   - Lock `ContentKey` (`<provider>:<trackId>:<variant>`), `EpochId`, `StreamLease`, `StreamPlanEvent` (`InitialLease`, `UpgradeCandidateLease`, `ResolutionFailed`), `StreamResolutionBroker`, `PlaybackDomainEvent` (`LogicalTrackChanged` vs. `StreamQualityUpgraded`), and `SlotTargetSpec` / `AudioOutputLease` in `streamify-modules/playback-contract/`.
2. **Phase 1 (Parallel Decouple & Prove):**
   - **S12:** Ahead-of-time `StreamPlan` broker and provider-prefixed `ContentKey` isolation; `ResolvingDataSource` becomes a stateless HTTP/cache byte-pipe with same-key `403` URL refresh only.
   - **S06 (`playback-core`):** Single-actor Mealy FSM over physical `SlotId`s, mutually exclusive `SlotRole`s, monotonic `EpochId` fencing, single `AudioOutputLease`, and 10s `OUTGOING_WATCH` revert logic, proven in `commonTest` via `FakePlayerSlotDriver` and `FakeStreamBroker`.
   - **S06 (`MediaServiceHandlerImpl` split):** Extract `QueueOrchestrator` and `PlaybackSessionTracker` subscribing strictly to `LogicalTrackChanged`.
3. **Phase 2 (Thin Driver, Shadow Mode & Cutover):**
   - Build thin `Media3SlotDriver` (~400 lines) keeping `StreamifyDspAudioSink` untouched, verify via read-only Shadow Mode and `PlaybackEngineMode` (`LEGACY` vs `FSM_V2`), then retire `CrossfadeExoPlayerAdapter` and collapse obsolete `patches/core/` patches (optionally adding `LibMpvSlotDriver` for S07).

<!-- doc-verified-against: cc857ec28ed3aea84202d300d1f80f923515436c -->
