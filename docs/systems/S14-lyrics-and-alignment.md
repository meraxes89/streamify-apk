---
id: S14
title: Lyrics & alignment
tier: feature
status: active
owner: lyrics
sources: [core/service/lyricsService/, streamify-modules/lyrics-slyr/, server-rs/src/lyrics/, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/data/lyrics/]
tests: [streamify-modules/lyrics-slyr/src/commonTest/kotlin/com/streamify/lyrics/slyr/, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/data/lyrics/, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/ui/component/]
---

# S14 — Lyrics & alignment

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- LRC fetching, bytecode compilation/playback, clock synchronization and Bluetooth latency offset.

## Does not own

- Playback position from S06/S07.

## Current truth

- Lyrics fetch runs the concurrent ladder in `composeApp/.../data/lyrics/` (#533 Phase 1): BiniLyrics ISRC identify (2.5 s cap, remembered per video) → all enabled sources raced in parallel but awaited in priority order (word-synced wins, line-synced held as fallback under syllable priority, plain text never shadows timed, Genius lazy and skipped once a fallback exists) → losing coroutines and shared downloads cancelled; documents dedup by URL per lookup; 6 s call / 3 s connect deadlines on every provider. Ladder-first: the Room-saved sheet is only consulted when the ladder finds nothing. Results map to domain `Lyrics` via `LyricsMapper` (syllable timings emitted as rich-sync tags, backing vocals as their own lines, SimpMusic record id/vote preserved), and per-provider state/results are generation-guarded in `SharedViewModel` (`lyricsProviderStates`, `selectLyricsProvider`) ahead of the provider sheet. Source order/enable/priority persist in a `BrainSegmentWriter` segment snapshot, no `core/` DataStore key. Any stored legacy `lyricsProvider` key (incl. `ytm_atv`) now maps to the ladder's default order, and `YtAtvSlyrLyricsPipeline` is no longer called by the player — slyr stays in the tree, unwired from the fetch path (#533 Phase 4): retained only for `BluetoothLatencyTracker` (init + lyrics-offset reads) and `LyricsUiMapper`'s line-sync word synthesis. The legacy single-provider fetch chain is removed — `YtAtvSlyrLyricsPipeline` and its test, the per-provider `get*` fetchers and saved-lyrics helper in `SharedViewModel`, the song-sheet provider picker and its ViewModel state/event/collector, the legacy `lyricsProvider` change collector, and the fresh-install default write of the now-inert key. Zero references to the pipeline remain in composeApp sources; provider selection lives solely in the ladder sheet/configurator.
- Every player style (and the fullscreen lyrics page) carries a "Lyrics by \<provider\>" caption naming the showing ladder source (falling back to the legacy provider label for saved/offline sheets), underlined where tappable. Tapping opens `LyricsProviderSheet` (#533 Phase 3): the full offered ladder in saved order with live NOT_FETCHED/FETCHING/FOUND/NOT_FOUND state — FOUND rows switch instantly from the ViewModel's in-memory results cache, FETCHING rows select-and-wait, NOT_FETCHED rows fetch on their own, NOT_FOUND and the current row are inert, and a tapped provider whose race loses relaunches as a targeted fetch. The Apple lyrics page's existing provider caption line is tappable the same way. Settings replaces the legacy single-provider picker with a sources configurator (enable/disable with a last-enabled guard, drag reorder, syllable-priority switch) persisted into the same ladder settings snapshot.
- `SlyrClock` and `LatencyModel` are shared across Android/desktop; the active-route latency model is only partly wired.
- SLYR (`SlyrBytecodeCompiler`, `LrcParser`, `TrackCadenceEstimator`, `SlyrWordTimingSynthesizer`, `GraphemeTokenizer`) implements a staged IR pipeline with `TimingProvenance` (`NONE`, `LINE_SYNCED`, `SYNTHESIZED_WORD`, `NATIVE_RICHSYNC`), `SYNTHESIS_ALGO_VERSION`, and provenance-gated ELRC export; `LyricsUiMapper` + `LyricsView` synthesize word-level richsync for `LINE_SYNCED` sheets with wider sweep feathering while leaving `RICH_SYNCED` sheets untouched.
- Fresh installs default `lyricsProvider` to `ytm_atv` (`YouTube Music (SLYR)`) via `StreamifyDefaultsInitializer` while preserving explicit user selections; both Classic (`LyricsView.RichSyncLyricsLineItem`, fed by every player style's lyrics tab and the fullscreen page) and Apple Music (`AppleMusicLyricStrip`, also borrowed by the SoundCloud style) word-synced renderers share `rememberSweepPlayhead` (`SweepPlayhead.kt`), now driven by the steered `LyricClock` (#533 Phase 2): player reports only steer a frame clock that extrapolates at the learned playback rate (clamped 0.25–4.0), closes gaps by slew/glide, and never moves backwards except on an inferred announced jump (raw-position discontinuity tracker, since core `TimeLine` carries no seek stamp); the frame loop runs only while playing, active, and foreground (lifecycle RESUMED), pause holds the display, and reads happen in derived/draw contexts rather than composition, `LyricsView` routes RTL, Indic/Devanagari, and combining-mark words (`needsWholeWordShaping()`) through `ShapedLyricsWord` so matras and conjuncts shape in a single `Text` without `U+25CC` dotted-circle artifacts, and `AnimatedLyricsGradientBackground` / `appleMusicGradientColorAt` clamp bright artwork seeds via `Color.ensureLyricsBackdropContrast()` (`UIExt.kt`) so white lyric text stays >= 5.5:1 WCAG contrast on bright-blue palettes.

## Interfaces

- Track position → steered `LyricClock` (via `rememberSweepPlayhead`) → active line → Compose lyrics canvas. Lyrics fetch: ladder (`data/lyrics`) → domain `Lyrics` → Room cache (fallback only, when the ladder finds nothing).

## Decisions and specs

- Spec: [03_lyrics_alignment.md](../architecture/engines/03_lyrics_alignment.md)

## Known limits / debt

- Latency constants are presence-based rather than route-based in the current tracker.

## Refinement backlog

- Use the API 33+ active-route API and codec-aware constants.

<!-- doc-verified-against: 0e678e23d9332b1c930a5359382f5e3d8dcde3b9 -->
