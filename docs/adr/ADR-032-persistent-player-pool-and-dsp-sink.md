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

1. **Phase 1 — Precache pool cap & promotion-time session ownership (`0035`)**:
   - Cap idle precached players to `MAX_IDLE_PRECACHE_PLAYERS = 1` (replacing `maxPrecacheCount = 2`).
     Precache, crossfade-incoming, and Saavn hot-swap secondary players are still built fresh
     per operation, but with `ownsSession = false` so they neither register for becoming-noisy
     events nor bind `sharedAudioSessionId` until promotion.
   - At every promotion site (load precache promotion, crossfade promotion, and Saavn hot-swap
     promotion), bind `sharedAudioSessionId` (if unset/different) and call
     `player.setHandleAudioBecomingNoisy(true)`.
   - Replace `shouldSeekOnTrackLoad` at load time with `shouldPreSeekOnTrackLoad(startPositionMs)`
     (only non-zero resume offsets), and update the `Switch#606 load: preSeek=` log to match.

2. **Phase 2 — Upstream DSP `ForwardingAudioSink` (`0036`)**:
   - Extract `StreamifyDspAudioSink` (wrapping `DefaultAudioSink` as a `ForwardingAudioSink`,
     mirroring BitChord's `PrecisionAudioSink`) overriding Media3 1.11.1's
     `configure(AudioSink.AudioSinkConfig)` to run the existing Float32 DSP chain before
     `DefaultAudioSink`.
   - Retain partially consumed buffers in `PendingSinkBuffer` until `delegate` accepts all
     remaining bytes, drain every active processor's end-of-stream tail (e.g. reverb/boost
     lookahead) in `playToEndOfStream()`, and report retained/un-drained data from
     `hasPendingData()`.
   - Gate `onOutputFormatConfigured` telemetry dynamically via `{ p != null && p === currentPlayer }`
     (logging `Switch#606 dspSinkFormat`).
   - Keep `DefaultAudioSink.DefaultAudioProcessorChain` stock (`emptyArray()` +
     `SilenceSkippingAudioProcessor` + `SonicAudioProcessor`) with `outputFloat = false`:
     all internal DSP runs in Float32, and the tail bridge re-quantizes once to PCM16 before
     `DefaultAudioSink` (Media3's default sink has `enableFloatOutput = false` and would
     otherwise prepend `ToInt16PcmAudioProcessor` silently). Re-enabling float-track output
     is deferred to a follow-up with a float-capable sink.
   - Because `SilenceSkippingAudioProcessor` stays inside `DefaultAudioSink`, silence detection
     now runs after DSP and quantization (documented in S06).

3. **Phase 3 — 48 kHz Bluetooth resampling helper (`0037`)**:
   - Add pure `AudioOutputPolicy.preferredBluetoothSampleRateHz(routeKind)` and configure
     `SonicAudioProcessor.setOutputSampleRateHz(48_000)` when routing over
     `AudioOutputKind.BLUETOOTH`, so JioSaavn `44100 Hz` AAC opens the `sr=48000 buf=96000`
     `AudioTrack` path that YouTube Opus already plays cleanly on BT A2DP.
   - **Snapshot limitation**: like `AudioOutputPolicy.shouldUseFloatTrack`, the sample-rate
     target is evaluated once when a player is built. Connecting or disconnecting Bluetooth
     between precache build and promotion takes effect on the next built player.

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
- Unit tests cover the precache cap and pre-seek rule (`PlayerPoolPolicyTest`),
  `StreamifyDspAudioSink` `configure(AudioSinkConfig)` propagation, dynamic `isAudible`
  telemetry gating, partial-write retention, and EOS tail drain (`StreamifyDspAudioSinkTest`),
  and the Bluetooth 48 kHz output rate policy (`BluetoothOutputSampleRateTest`).
- `docs/systems/S06-playback-engine.md`, `patches/core/README.md`, and `CHANGELOG.md` stay
  updated alongside the patches.

<!-- doc-verified-against: 3f7d99b593bd1164e92fafad5c819d5711e037a9 -->
