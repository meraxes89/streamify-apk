---
id: S07
title: Desktop playback
tier: client
status: active
owner: playback-desktop
sources: [core/media/media-jvm/]
tests: [core/media/media-jvm/src/test/]
---

# S07 — Desktop playback

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- libmpv binding through JNA, single-thread player adapter, and the `af` filter graph builder.
- The Phase 2D slot driver: `LibMpvSlotDriver` — one `mpv_handle` per `SlotId` of the fixed pool, reconciled from `SlotTargetSpec` on the `SERVICE_SCOPE` single-thread adapter and reporting `SlotReady` / `SlotError` / `SlotPositionUpdate` back into the S06 engine inbox.

## Does not own

- Media3 engine (S06), DSP math (S08 settings are shared but kernels are ffmpeg filters).

## Current truth

- Same stored EQ/echo/reverb settings produce ffmpeg `lavfi` graphs on desktop and Kotlin processors on Android.
- The desktop slot driver (Phase 2D, #658, [RFC-009](../rfc/RFC-009-playback-core-and-stream-plan.md), [ADR-034](../adr/ADR-034-playback-contract-phase0-freeze.md), patch `0044-desktop-libmpv-slot-driver`) runs on the exact same pure-Kotlin `:streamify-playback-core` state machine as Android: `SlotTargetSpec` reconciliation (fresh-lease prepare, role-only retune, `IDLE` = release), `RampGain` on the per-handle software `volume`, DSP-sink ownership on the `af` tier, and `ActivePlaybackQuality` plus `StreamQualityUpgraded` / `LogicalTrackChanged` surfaced identically to the upcoming Android host. It is not yet wired into the live desktop app — that is the Phase 2 Shadow-Mode cutover; the legacy `MpvPlayerAdapter` remains the active backend.

- Libmpv driver hardening (#663, patch `0044`): timers and broker resolves are no longer silently dropped — `LibMpvSlotDriver.Callbacks` is a required constructor dependency (compile-forced host wiring); natural EOF forwards as `EngineIntent.SlotEnded`; pump-thread events capture (handle, generation) at prepare and fence-check on the adapter thread before any report; position telemetry is conflated per slot; seeks arriving mid-load defer to the first restart instead of racing `loadfile`; release silences the handle synchronously before destroy; DSP writes are diff-before-write; the clock is a required injected monotonic source; domain-event emission defers instead of dropping on a full buffer. Known remaining limits: no master-volume/mute/audio-device/looping surface on the handle seam (volume slider/sleep-fade stay legacy-only under FSM_V2), audio-only handles (no video), and no PRECACHE prepare watchdog (a load that never fires restart/error stalls that slot until re-task).

## Interfaces

- Adapter → mpv property/commands → libmpv → OS audio output.
- `LibMpvSlotDriver.onTransition(Transition)` ↔ `:streamify-playback-core` — effects in, `EngineIntent` reports out, `domainEvents` / `activePlaybackQuality` flows for observers.

## Decisions and specs

- Spec: [11_playback_ui.md](../architecture/engines/11_playback_ui.md)

## Known limits / debt

- Full `af` graph rebuild on EQ slider ticks and seeks; pump-death and hotplug handling have known gaps.
- The slot driver's DSP tier covers EQ/boost/echo/reverb; the 8D orbit and the DJ crossfade chains stay with the legacy adapter until the cutover, and nothing consumes the driver in the live app yet (Shadow-Mode wiring is the next phase).

## Refinement backlog

- Use per-band `af-command` updates and add output hotplug observation.
- Wire the slot driver behind `PlaybackEngineMode` (`LEGACY` vs `FSM_V2`) for the read-only Shadow-Mode verification, then cutover.

<!-- doc-verified-against: d5b75162d36103a2fd227e8d5abe60c51239c719 -->
