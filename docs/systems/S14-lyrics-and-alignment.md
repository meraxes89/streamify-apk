---
id: S14
title: Lyrics & alignment
tier: feature
status: active
owner: lyrics
sources: [core/service/lyricsService/, streamify-modules/lyrics-slyr/, server/src/slices/lyrics/]
tests: [streamify-modules/lyrics-slyr/src/commonTest/kotlin/com/streamify/lyrics/slyr/]
---

# S14 — Lyrics & alignment

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- LRC fetching, bytecode compilation/playback, clock synchronization and Bluetooth latency offset.

## Does not own

- Playback position from S06/S07.

## Current truth

- `SlyrClock` and `LatencyModel` are shared across Android/desktop; the active-route latency model is only partly wired.
- SLYR (`SlyrBytecodeCompiler`, `LrcParser`, `TrackCadenceEstimator`, `SlyrWordTimingSynthesizer`, `GraphemeTokenizer`) implements a staged IR pipeline with `TimingProvenance` (`NONE`, `LINE_SYNCED`, `SYNTHESIZED_WORD`, `NATIVE_RICHSYNC`), `SYNTHESIS_ALGO_VERSION`, and provenance-gated ELRC export; `LyricsUiMapper` + `LyricsView` synthesize word-level richsync for `LINE_SYNCED` sheets with wider sweep feathering while leaving `RICH_SYNCED` sheets untouched.
- Fresh installs default `lyricsProvider` to `ytm_atv` (`YouTube Music (SLYR)`) via `StreamifyDefaultsInitializer` while preserving explicit user selections; both Classic (`LyricsView.RichSyncLyricsLineItem`) and Apple Music (`AppleMusicLyricStrip`) word-synced renderers share `rememberSweepPlayhead` (`SweepPlayhead.kt`) for continuous monotonic frame-clocked playhead tracking across irregular 50 ms player ticks, and `LyricsView` routes RTL, Indic/Devanagari, and combining-mark words (`needsWholeWordShaping()`) through `ShapedLyricsWord` so matras and conjuncts shape in a single `Text` without `U+25CC` dotted-circle artifacts.

## Interfaces

- Track position → SlyrClock → active line → Compose lyrics canvas.

## Decisions and specs

- Spec: [03_lyrics_alignment.md](../architecture/engines/03_lyrics_alignment.md)

## Known limits / debt

- Latency constants are presence-based rather than route-based in the current tracker.

## Refinement backlog

- Use the API 33+ active-route API and codec-aware constants.

<!-- doc-verified-against: f525243ac0eb979e5e31e80b795c22204da5a0a0 -->
