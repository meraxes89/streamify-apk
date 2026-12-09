---
id: S14
title: Lyrics & alignment
tier: feature
status: active
owner: lyrics
sources: [core/service/lyricsService/, streamify-modules/lyrics-slyr/, server-rs/src/lyrics/, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/data/lyrics/]
tests: [streamify-modules/lyrics-slyr/src/commonTest/kotlin/com/streamify/lyrics/slyr/, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/data/lyrics/]
---

# S14 — Lyrics & alignment

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- LRC fetching, bytecode compilation/playback, clock synchronization and Bluetooth latency offset.

## Does not own

- Playback position from S06/S07.

## Current truth

- Lyrics fetch runs the concurrent ladder in `composeApp/.../data/lyrics/` (#533 Phase 1): BiniLyrics ISRC identify (2.5 s cap, remembered per video) → all enabled sources raced in parallel but awaited in priority order (word-synced wins, line-synced held as fallback under syllable priority, plain text never shadows timed, Genius lazy and skipped once a fallback exists) → losing coroutines and shared downloads cancelled; documents dedup by URL per lookup; 6 s call / 3 s connect deadlines on every provider. Ladder-first: the Room-saved sheet is only consulted when the ladder finds nothing. Results map to domain `Lyrics` via `LyricsMapper` (syllable timings emitted as rich-sync tags, backing vocals as their own lines, SimpMusic record id/vote preserved), and per-provider state/results are generation-guarded in `SharedViewModel` (`lyricsProviderStates`, `selectLyricsProvider`) ahead of the provider sheet. Source order/enable/priority persist in a `BrainSegmentWriter` segment snapshot, no `core/` DataStore key. Any stored legacy `lyricsProvider` key (incl. `ytm_atv`) now maps to the ladder's default order, and `YtAtvSlyrLyricsPipeline` is no longer called by the player — slyr stays in the tree for `BluetoothLatencyTracker` only, unwired from the fetch path.
- `SlyrClock` and `LatencyModel` are shared across Android/desktop; the active-route latency model is only partly wired.
- SLYR (`SlyrBytecodeCompiler`, `LrcParser`, `TrackCadenceEstimator`, `SlyrWordTimingSynthesizer`, `GraphemeTokenizer`) implements a staged IR pipeline with `TimingProvenance` (`NONE`, `LINE_SYNCED`, `SYNTHESIZED_WORD`, `NATIVE_RICHSYNC`), `SYNTHESIS_ALGO_VERSION`, and provenance-gated ELRC export; `LyricsUiMapper` + `LyricsView` synthesize word-level richsync for `LINE_SYNCED` sheets with wider sweep feathering while leaving `RICH_SYNCED` sheets untouched.
- Fresh installs default `lyricsProvider` to `ytm_atv` (`YouTube Music (SLYR)`) via `StreamifyDefaultsInitializer` while preserving explicit user selections; both Classic (`LyricsView.RichSyncLyricsLineItem`) and Apple Music (`AppleMusicLyricStrip`) word-synced renderers share `rememberSweepPlayhead` (`SweepPlayhead.kt`) for continuous monotonic frame-clocked playhead tracking across irregular 50 ms player ticks, `LyricsView` routes RTL, Indic/Devanagari, and combining-mark words (`needsWholeWordShaping()`) through `ShapedLyricsWord` so matras and conjuncts shape in a single `Text` without `U+25CC` dotted-circle artifacts, and `AnimatedLyricsGradientBackground` / `appleMusicGradientColorAt` clamp bright artwork seeds via `Color.ensureLyricsBackdropContrast()` (`UIExt.kt`) so white lyric text stays >= 5.5:1 WCAG contrast on bright-blue palettes.

## Interfaces

- Track position → SlyrClock → active line → Compose lyrics canvas.

## Decisions and specs

- Spec: [03_lyrics_alignment.md](../architecture/engines/03_lyrics_alignment.md)

## Known limits / debt

- Latency constants are presence-based rather than route-based in the current tracker.

## Refinement backlog

- Use the API 33+ active-route API and codec-aware constants.

<!-- doc-verified-against: 31598db062cad5e7deb5b50388ce7986dff812f3 -->
