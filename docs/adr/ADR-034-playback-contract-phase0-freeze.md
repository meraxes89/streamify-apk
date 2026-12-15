# ADR-034: Phase 0 Playback Contract Freeze (`:streamify-playback-contract`)

* Status: Accepted
* Date: 2026-12-15
* Verified against: cc857ec28ed3aea84202d300d1f80f923515436c
* RFC: [RFC-009](../rfc/RFC-009-playback-core-and-stream-plan.md)

## Context

Parallel Phase 1 execution across S06 (`playback-core`, `MediaServiceHandlerImpl` decomposition) and S12 (`StreamResolutionBroker` / `ContentKey` isolation) requires a shared, dependency-free contract on `main` that lives outside the upstream `core/` submodule (`AGENTS.md` non-negotiable).

## Decision

Create `streamify-modules/playback-contract/` (`:streamify-playback-contract`) as a pure KMP contract module containing:
- `ContentKey` & `StreamProvider` (`<provider>:<trackId>:<variant>`) to isolate cache entries by provider/encoding and eliminate mid-stream byte-mixing.
- `EpochId`, `StreamLease`, `StreamPlanEvent` (`InitialLease`, `UpgradeCandidateLease`, `ResolutionFailed`), and `StreamResolutionBroker` (including same-key `refreshExpiredUrl` for `403` handling without provider switching).
- `PlaybackDomainEvent` separating `LogicalTrackChanged` from `StreamQualityUpgraded` so session tracking/scrobbling never fires on hot-swap promotions.
- `SlotId`, `SlotRole`, `AudioOutputLease`, and `SlotTargetSpec` defining the declarative slot reconciler boundary for `Media3SlotDriver` / `LibMpvSlotDriver`.

## Consequences

- **Positive:** Phase 1 engineers can work in parallel across disjoint modules (`playback-core`, S12 broker, `QueueOrchestrator`/`PlaybackSessionTracker`) with zero merge conflicts and zero edits to `core/`.
- **Negative:** Adds one lightweight KMP contract module to `settings.gradle.kts` (no new external dependencies).

## Compliance

- `ContentKey`, `EpochId`, `StreamPlanEvent`, `SlotTargetSpec`, and `PlaybackDomainEvent` invariants are pinned by `PlaybackContractTest` in `streamify-modules/playback-contract/src/commonTest/`.

<!-- doc-verified-against: cc857ec28ed3aea84202d300d1f80f923515436c -->
