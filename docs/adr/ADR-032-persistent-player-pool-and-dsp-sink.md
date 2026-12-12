---
id: ADR-032
title: Persistent 2-player pool, upstream DSP AudioSink, and 48 kHz Bluetooth output
status: Accepted
date: 2026-12-12
verified: 7794a3133705c9b62281982ee26e671d33883988
---

# ADR-032: Persistent 2-player pool, upstream DSP AudioSink, and 48 kHz Bluetooth output

## Context

On-device captures for issue #606 (`simpmusic-log-20261212-142737.txt`, `144034.txt`,
`144352.txt`, `205624.txt`) established:

1. Turning **Audio Normalization** (`LoudnessEnhancer`) OFF did **not** stop silent tracks
   on Bluetooth (`Ecs-foVS74Q` / *Kodak* and `u8GrQkzzJZ4` / *Misfit* still went silent).
   *Kodak* was a fresh load with `oldWasPlaying=false`, `oldSession=-1`, and `floatTrack=false`.
2. Turning **JioSaavn 320 kbps AAC** OFF completely eliminated the silence on Bluetooth.
3. `AnalyticsListener` diagnostics (`0034`) showed every silent track was
   `c2.android.aac.decoder` / `audio/mp4a-latm` / **`44100 Hz`** (`enc=2 sr=44100 buf=88200`),
   silent on its first `AudioTrack` and audible on its second identical `AudioTrack` after a
   user seek, with zero `audioUnderrun` and zero `audioSinkError`. YouTube Opus (`48000 Hz`,
   `buf=96000`) was always audible.
4. `preSeek=true` (`seekTo(0)`) on precached players never recreated the `AudioTrack`
   (no `audioTrackInit` / `audioTrackReleased` fired on promotion).

Comparing Streamify's `CrossfadeExoPlayerAdapter` against BitChord (`PlaybackService.kt` +
`PrecisionAudioSink.kt`) highlighted three structural differences:

- Streamify created a new `ExoPlayer` (with its own `DefaultAudioSink`, 12-processor chain,
  and `AudioTrack`) for every track and every precache, all setting
  `setHandleAudioBecomingNoisy(true)` and opening `AudioTrack`s on `sharedAudioSessionId`.
- Streamify injected 10 custom `AudioProcessor`s inside `DefaultAudioSink.DefaultAudioProcessorChain`
  via a custom `orderedProcessors` override, whereas BitChord keeps `DefaultAudioSink` stock
  (`emptyArray()` + `SilenceSkippingAudioProcessor` + `SonicAudioProcessor`) and runs custom DSP
  upstream in a `ForwardingAudioSink`.
- On Bluetooth A2DP, `44100 Hz` AAC opened `buf=88200` tracks while `48000 Hz` Opus opened
  `buf=96000` tracks matching Android's mixer rate.

## Decision

Adopt the three-phase architecture as append-only patches (`0035`, `0036`, `0037`) in
`patches/core/` without modifying `core/`:

1. **Phase 1 — Persistent 2-player pool (`0035`)**:
   - Introduce `PlayerPoolSlot` / pure `shouldEnableBecomingNoisy(isOwner)` and
     `shouldPreSeekOnTrackLoad(startPositionMs)` helpers.
   - Stop building new `ExoPlayer`s per precache slot for idle tracks: keep at most one
     idle `spare` player beside `currentPlayer` (2-player cap replacing unbounded
     `precachedPlayers` accumulation), with only the owning/active player holding
     `setHandleAudioBecomingNoisy(true)` and sharing `sharedAudioSessionId` across only
     the 2-player pool.
   - Remove the `startPositionMs == 0` `preSeek` that logs proved never recreated the
     `AudioTrack` on precached promotions.

2. **Phase 2 — Upstream DSP `ForwardingAudioSink` (`0036`)**:
   - Extract `StreamifyDspAudioSink` (wrapping `DefaultAudioSink` as a `ForwardingAudioSink`,
     mirroring BitChord's `PrecisionAudioSink`) to run the existing Float32 DSP chain before
     `DefaultAudioSink`, with partial-`handleBuffer` output buffer retention, PCM16 idle
     byte-identity, Float32 pass-through on float routes, and `isAudible` gating for
     telemetry.
   - Keep `DefaultAudioSink.DefaultAudioProcessorChain` stock (`emptyArray()` +
     `SilenceSkippingAudioProcessor` + `SonicAudioProcessor`).

3. **Phase 3 — 48 kHz Bluetooth resampling helper (`0037`)**:
   - Add pure `resolveBluetoothOutputSampleRateHz(routeKind, inputSampleRateHz)` and configure
     `SonicAudioProcessor.setOutputSampleRateHz(48_000)` when routing `44100 Hz` PCM over
     `AudioOutputKind.BLUETOOTH`, so JioSaavn AAC opens the exact `sr=48000 buf=96000`
     `AudioTrack` path that YouTube Opus already plays cleanly on BT A2DP.

## Consequences

- **Positive**: Eliminates per-precache `ExoPlayer`/`AudioTrack` churn on `sharedAudioSessionId`,
  keeps `DefaultAudioSink`'s internal chain stock across Media3 upgrades, and aligns Bluetooth
  output to `48000 Hz` without seek hacks or latency penalties.
- **Negative**: `CrossfadeExoPlayerAdapter` and `StreamifyDspAudioSink` require full CI Gradle
  compilation and on-device Bluetooth A2DP verification (builds are not run locally per
  `AGENTS.md`).
- **Follow-up**: Once verified on-device with JioSaavn ON, downgrade or remove `Switch#606`
  `Logger.i` diagnostics.

## Compliance

- Patch series `0001..0037` must apply cleanly in sequence to pristine `core/`.
- Unit tests cover the pure pool/pre-seek rules, `StreamifyDspAudioSink` buffer retention and
  PCM16/Float32 encoding contracts, and the Bluetooth 48 kHz output rate policy.
- `docs/systems/S06-playback-engine.md`, `patches/core/README.md`, and `CHANGELOG.md` stay
  updated alongside the patches.

<!-- doc-verified-against: 7794a3133705c9b62281982ee26e671d33883988 -->
