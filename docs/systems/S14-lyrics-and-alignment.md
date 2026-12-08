---
id: S14
title: Lyrics & alignment
tier: feature
status: active
owner: lyrics
sources: [core/service/lyricsService/, streamify-modules/lyrics-slyr/, server-rs/src/lyrics/]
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
- Fresh installs default `lyricsProvider` to `ytm_atv` (`YouTube Music (SLYR)`) via `StreamifyDefaultsInitializer` while preserving explicit user selections; both Classic/Apple `LyricsView` and `AppleMusicLyricStrip` read from `SharedViewModel.playheadChannel` (`WeftPlayheadChannel`, `AutoPark`), replacing `SweepPlayhead.kt` (`rememberSweepPlayhead`) and per-word `AnimatedWord`/`ShapedLyricsWord` Composables with `rememberWeftFrameHub` + `WeftTimestampIndex` + `WeftDiscreteIntEffect` / `rememberWeftDiscreteInt` + draw-phase `Modifier.weftTextSweep` (`WeftGlowPalette`, `WeftSweepSegments`) so Indic/Devanagari matras (`needsWholeWordShaping()`), combining marks, and RTL lines shape as whole paragraphs with zero 50 ms Snapshot recompositions, while `AnimatedLyricsGradientBackground` / `appleMusicGradientColorAt` clamp bright artwork seeds via `Color.ensureLyricsBackdropContrast()` (`UIExt.kt`) so white lyric text stays >= 5.5:1 WCAG contrast on bright-blue palettes.

## Interfaces

- Track position → SlyrClock → active line → Compose lyrics canvas.

## Decisions and specs

- Spec: [03_lyrics_alignment.md](../architecture/engines/03_lyrics_alignment.md)

## Known limits / debt

- Latency constants are presence-based rather than route-based in the current tracker.

## Refinement backlog

- Use the API 33+ active-route API and codec-aware constants.

<!-- doc-verified-against: fbefb4e1b6853ac25efaa082b585081e05bb4d48 -->
