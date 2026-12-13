---
id: S08
title: DSP & acoustics
tier: client
status: active
owner: audio
sources: [core/media/media3/src/main/java/com/maxrave/media3/audio/, core/domain/src/commonMain/kotlin/com/maxrave/domain/data/player/, core/service/autoEqService/]
tests: [core/media/media3/src/test/java/com/maxrave/media3/audio/, core/domain/src/commonTest/kotlin/com/maxrave/domain/data/player/, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/ui/screen/home/EqualizerPresetsTest.kt, composeApp/src/jvmTest/kotlin/com/maxrave/simpmusic/viewModel/AutoEqViewModelTest.kt]
---

# S08 — DSP & acoustics

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Ten-band peaking EQ (RBJ cookbook, Q 1.41), DJ LPF/HPF crossfade filters, delay taps matching ffmpeg `aecho`, four synthesized convolution-reverb presets, sleep fade, and the 8D spherical-head binaural orbit.

## Does not own

- Dynamics compression, multiband, de-essing, saturation, true-peak limiting, LUFS measurement and sample-rate conversion — none ship here.

## Current truth

- > **HISTORICAL:** the Rust/C++ DSP core (BS.1770-4 LUFS, 4x-oversampled true-peak limiter, master chain) was removed at commit `50b937f7`. It is described in engine spec 02 and ADR-001/002 as lineage, not current state.
- Android kernels are custom Kotlin over PCM 16-bit (8D also accepts PCM_FLOAT); desktop uses equivalent ffmpeg filters generated in `MpvEffectGraphs.kt`.
- Float32 internal DSP (#547 Phase 1, `0004-float32-precision-dsp.patch`): the crossfade chain now runs Float32 between two bridge processors — `Float32HeadBridgeAudioProcessor` (exact PCM16→Float32 decode) and `Float32TailBridgeAudioProcessor` (single re-quantization; TPDF dither only while any stage is altering samples, so idle PCM16 playback round-trips byte-identical). This in-chain route is forced by media3 1.11.1 `DefaultAudioSink.configure()`, which drops custom processors on its float branch, so the sink deliberately stays PCM16 and float lives inside the chain. Phase 3 (`0005` below) puts a real Float32 track under external routes without a custom sink: `DefaultAudioSink` only takes its chain-dropping float branch for hi-res/float *decoder* input, and our decoders hand it PCM16, so the chain always runs — when the pure `AudioOutputPolicy` selects float for this player (built-in speaker never; Bluetooth >16-bit codec always; other external routes only when the device advertises PCM_FLOAT), the tail bridge emits Float32 identity and the output provider opens the track at the pipeline's output encoding. Evaluated per player build (route changes apply from the next player; a pre-connected headset whose codec broadcast has not fired may stay PCM16 for that player — the safe direction). No float decoder output is ever requested, so BitChord's Samsung FLAC float-decoder guard does not apply on this path. EQ, Echo, Reverb, CrossfadeFilter and SleepFade are dual-mode (float mode unclamped, PCM16 behavior preserved); `EchoKernel` runs a normalized-float core whose PCM16 entry point stays bit-identical to the old integer kernel by power-of-two scaling (existing ffmpeg parity test unchanged); EQ curve changes glide coefficients/preamp over 2048 frames in 256-frame sub-blocks with settled coefficients identical to before. EightD and VolumeBoost already accepted float and are untouched; VolumeBoost's TPDF now only fires on its PCM16 branch, matching the tail bridge's single dither point. The end-of-chain `LimiterAudioProcessor` is now a BitChord-style envelope limiter (0.985 ceiling, instant attack, 80 ms release, parked byte-identical bypass while no upstream stage is shaping) inserted after VolumeBoost and before the tail bridge, replacing the old stateless tanh waveshaper in both chains — its ceiling sits above `DynamicLoudnessEngine`'s −1 dBTP lookahead limiter, so the two do not double-limit in practice. Session `LoudnessEnhancer` remains downstream of the sink as before (its gain is outside the limiter's view, unchanged from pre-#547).

## Interfaces

- Settings snapshot → per-buffer sampling → Android `AudioProcessor` or desktop ffmpeg filter; IR generated once and shared with desktop `afir`.

## Decisions and specs

- Spec: [02_dsp_acoustic.md](../architecture/engines/02_dsp_acoustic.md)
- Decision: [ADR-009-kotlin-only-audio-pipeline](../adr/ADR-009-kotlin-only-audio-pipeline.md)

## Known limits / debt

- Hard clip at PCM16 bounds with no true-peak ceiling; 85 ms first-block reverb latency; no oversampling or anti-aliasing; no EQ golden-vector test.

## Refinement backlog

- Add a lookahead limiter, an EQ frequency-response test, and an oversampled quality path if a native core is reconsidered.

<!-- doc-verified-against: 68f4e5842646c6e1bbc8a883f4e216945f1fedc7 -->
