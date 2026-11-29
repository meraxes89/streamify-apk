---
id: S16
title: Continuum radio
tier: feature
status: active
owner: recommendation
sources: [streamify-modules/home-brain, composeApp/src/commonMain/kotlin/com/streamify/brain, docs/architecture/engines/04_neural_continuum.md]
tests: [streamify-modules/home-brain/src/commonTest, composeApp/src/commonTest/kotlin/com/streamify/brain, composeApp/src/jvmTest/kotlin/com/streamify/brain, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/viewModel/TasteCalibrationSelectionTest.kt]
---

# S16 — Continuum radio & HomeBrain

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Pure-KMP on-device personalization engine (`streamify-modules/home-brain/`, `:streamify-home-brain`) powering Home feed ranking (`HomeBrain` / `HomeOrchestrator`) and exposing `TasteCore` for Continuum radio.
- Append-only behavioral fact model (`Signal` without persisted weights), 6-kernel pipeline (`K1` Reduce → `K2` Harvest → `K3` Resolve & Veto → `K4` Score → `K5` Compose → `K6` Reveal), and serializable `HomeBrainConfig`.
- Read-only `core/` repository adapters, DataStore persistence adapters (`SignalLogPort`, `ExposureStorePort`, `CandidateCachePort`, `TasteStorePort`), playback telemetry observer (`PlaybackBrainObserver`), and Koin `homeBrainModule` in `composeApp/src/commonMain/kotlin/com/streamify/brain/`.
- Spotify-style one-time `TasteCalibrationScreen` (`TasteCalibrationDestination`) and `NowPlayingBottomSheet` track/artist veto actions (`NotInterestedTrack`, `NotInterestedArtist`).
- Continuum radio embedding/sequencing specification ([04_neural_continuum.md](../architecture/engines/04_neural_continuum.md)).

## Does not own

- Upstream YouTube Music / Room repositories inside `core/` (consumed strictly read-only via Koin adapters; `core/` is never modified by S16).
- Playback queue execution itself (owned by S06/S07 via `SharedViewModel` and `MediaPlayerHandler`).

## Current truth

- **Active shipped foundation**: `:streamify-home-brain` compiles across Android, JVM Desktop, iOS, and WasmJS with pure `commonMain` dependencies (`kotlin.stdlib`, `kotlinx.coroutines.core`, `kotlinx.serialization.json`) and `Long` epoch-ms + `localHourOfDay` (`0..23`) timestamps in its public ABI.
- **K1 `TasteCore`**: Folds immutable `Signal`s incrementally by cursor into `TasteModel` using volume-shrunk anchors (`anchorPriorMass = 45.0`), integer-interned degree-normalized tripartite + co-play graph diffusion (`User ↔ Track ↔ Artist ↔ Genre`, `Artist ↔ RelatedArtist`, session `Track ↔ Track`), 4 circadian buckets (`05-11`, `12-17`, `18-21`, `22-04`), and per-bucket acoustic profiles (`bpm`, `loudnessDb`, `musicKey`, `keyScale`).
- **K2–K6 `HomeOrchestrator`**: Runs Phase 0 `LOCAL_READY` (`LibraryPort` + persisted 12h `CandidateCachePort`) followed by Phase 1 `HYDRATED` (`supervisorScope` + `withTimeoutOrNull` over `CatalogPort`), deduplicates cross-pool tracks via `IdentityResolver`, hard-filters vetoes and live broadcasts, applies 3-part `FatigueEngine` (`F_echo * F_overplay * F_impression` with 4x ignored impression 72h mute), composes largest-remainder `SlotRule` + MMR shelves, and preserves viewport-locked Quick Picks slots with staged refresh promotion.
- **Logged-in YTM respect**: When signed into YouTube, YTM personalized shelves receive dominant weight (`ytmLoggedInBoost = 2.4`) and render via `YtmPassthroughShelf` while vetoes, deduplication, and fatigue guards still govern.

## Interfaces

- **Ports (`com.streamify.brain.spi`)**: `SignalLogPort`, `LibraryPort`, `CatalogPort`, `IdentityResolver`, `ExposureStorePort`, `CandidateCachePort`, `TasteStorePort`, `BrainClock`.
- **Public API (`com.streamify.brain.api`)**: `HomeBrain` (`feed: StateFlow<HomeFeedSnapshot>`, `onEvent`, `refresh`, `applyStagedRefresh`, `saveCalibration`, `updateConfig`) and `TasteCore` (`snapshot: StateFlow<TasteSnapshot>`, `scoreArtist`, `scoreGenre`, `relatedArtists`, `circadianBoost`).

## Decisions and specs

- ADR: [ADR-012](../adr/ADR-012-home-brain-and-taste-core.md) — pure-KMP `:streamify-home-brain`, immutable `SignalLog`, 6-kernel pipeline, and read-only `core/` boundary.
- Spec: [04_neural_continuum.md](../architecture/engines/04_neural_continuum.md) *(historical native/CLAP blueprint; active taste modeling lives in `:streamify-home-brain`)*.

## Known limits / debt

- `TasteCore` exposes artist/genre/circadian/acoustic profiles for Continuum radio, while the dedicated endless radio queue synthesizer consuming `TasteCore` remains follow-up work.
- Local Gradle test execution for `:streamify-home-brain:jvmTest` and `:composeApp:jvmTest` is deferred until CI or explicit build verification.

## Refinement backlog

- Wire `TasteCore` circadian + acoustic profiles into S06 endless radio candidate re-ranking.
- Sync `Signal.Anchor` and active vetoes across devices via S11 Sync v5.

<!-- doc-verified-against: 9f7c5987bb3dbc041deaff9c63d00af0778075d1 -->
