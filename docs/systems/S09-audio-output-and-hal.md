---
id: S09
title: Audio output & HAL
tier: client
status: active
owner: audio-platform
sources: [streamify-modules/media-hal/, cast/, core/media/media3/src/main/java/com/maxrave/media3/exoplayer/AudioOutputRouter.kt]
tests: []
---

# S09 — Audio output & HAL

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Device route observation, cast capability detection, spatial/Dolby capability probes and latency reporting.

## Does not own

- DSP signal math (S08), player state (S06).

## Current truth

- Some header claims in this module were historically stronger than the implementation; trust the code, not the docstring.
- Audio pipeline telemetry (#543 Phase 1, `0003-audio-pipeline-telemetry.patch`): `AudioOutputRouter` publishes the active `AudioDeviceInfo` plus its advertised sample rates/encodings (platform "any" marker dropped) on `AudioOutput`, and the system mixer rate (`PROPERTY_OUTPUT_SAMPLE_RATE`); `BluetoothCodecTracker` (media3, API 33+ only) reports the negotiated A2DP codec from typed `BluetoothCodecStatus` broadcasts (the only public surface for it — a live profile query is not exposed to apps), degrading to system-managed (null) on any failure and never requesting `BLUETOOTH_CONNECT` itself. The merged snapshot reaches UI via `MediaPlayerInterface.audioPipeline`; the Audio Pipeline dialog that renders it (sheet row + five-stage card, #543 Phase 2) lives in composeApp's `applemusic` package and collapses to the receiver while casting. The pipeline carries the elementary sample MIME and container MIME separately (ExoPlayer reports `audio/mp4a-latm`/`audio/opus` as the sample MIME), and the Bluetooth profile (A2DP vs LE Audio) is resolved in the adapter from the `AudioDeviceInfo` type rather than guessed from the route kind; the A2DP codec itself remains broadcast-fed, so a headset already connected before the tracker starts reads system-managed until the next codec-change broadcast.
- Pipeline dialog stacking (`AudioPopupCard`): the card is a `Dialog`, not a `Popup` — the output sheet's `ModalBottomSheet` hosts its card in a Dialog window and a Popup lives in the activity window hierarchy below Dialog windows, so the Popup-based card rendered behind the sheet and was disposed with it. Visibility is hoisted above the sheet gate (`AudioOutputSheetHost` is always composed by its call sites; the Apple Music content owns its own flag the same way), so closing the sheet never disposes the dialog and back-press dismisses the dialog first. The inner full-size scrim remains the tap-outside surface; the Dialog window's own dim over the sheet scrim is accepted.

## Interfaces

- OS route events → output selected by player; capability flags → UI.

## Decisions and specs

- None recorded.

## Known limits / debt

- Opt-in software volume boost (`100%–300%`, OFF by default, `#443`) uses `VolumeBoostAudioProcessor` → `DynamicLoudnessEngine` (Float32 30 Hz HPF + 220 Hz LR4 2-band split compressor + 5 ms lookahead true-peak limiter at `-1.0 dBFS` + TPDF dither at the final ExoPlayer `AudioProcessor` slot) on Android Media3 and `lavfi=[volume=...,alimiter=limit=0.98]` on Desktop mpv.
- Bluetooth latency model is only partially wired; capability detection conflates AOSP Spatializer with Dolby Atmos.

## Refinement backlog

- Rewrite module docstrings to match reality and wire the latency model or delete it.

<!-- doc-verified-against: c6952b2dafc288b2f74650625ec1c9679aabde16 -->
