---
id: ADR-014
title: On-device HomeBrain personalization and TasteCore engine
status: Accepted
date: 2026-11-29
verified: 9f7c5987bb3dbc041deaff9c63d00af0778075d1
---

# ADR-014: On-device HomeBrain personalization and TasteCore engine

Relates to [S16 — Continuum radio & HomeBrain](../systems/S16-continuum-radio.md) and [ADR-004](ADR-004-ioc-streamify-modules.md).

## Context

Streamify's Home screen previously relied directly on YouTube Music's `HomeRepository.getHomeData` response:

- Signed-out or offline launches could show no personalized Quick Picks, artist recommendations, or cross-pool discovery shelves.
- Behavioral tuning (skips, repeated plays, ignored impressions, explicit track/artist vetoes, time-of-day affinity) had no local model or fatigue guard.
- Repository rules (`AGENTS.md` and [ADR-004](ADR-004-ioc-streamify-modules.md)) prohibit modifying the upstream `core/` submodule and require full multiplatform parity across Android, JVM Desktop, iOS, and WasmJS.

## Decision

1. **Pure-KMP engine module (`streamify-modules/home-brain/`, `:streamify-home-brain`)**:
   - Targets Android, JVM, iOS (`iosArm64`, `iosSimulatorArm64`), and WasmJS with only `kotlin.stdlib`, `kotlinx.coroutines.core`, and `kotlinx.serialization.json` in `commonMain` (zero Compose, Room, Ktor, Koin, or `kotlinx-datetime` in its public ABI; timestamps are `Long` epoch ms + `localHourOfDay: Int`).
2. **Facts vs. Interpretation (`SignalLog` + `TasteCore`)**:
   - All user actions are persisted as append-only immutable `Signal` facts (`Played`, `Skipped`, `Liked`, `Vetoed`, `PlaylistAdded`, `Anchor`, `Impressed`) with zero persisted weights.
   - `TasteCore` (`K1`) folds signals incrementally by cursor into `TasteModel` using volume-shrunk calibration anchors (`anchorPriorMass = 45.0`, immune to wall-clock idle gaps), an integer-interned degree-normalized tripartite + co-play graph (`User <-> Track <-> Artist <-> Genre`, `Artist <-> RelatedArtist`, session `Track <-> Track`), 4 circadian buckets (`05-11`, `12-17`, `18-21`, `22-04`), and per-bucket acoustic profiles (`bpm`, `loudnessDb`, `musicKey`, `keyScale`).
3. **Six pure kernels (`K1..K6`) parameterized by `HomeBrainConfig`**:
   - `Reduce (K1) -> Harvest (K2: Phase 0 LOCAL_READY + Phase 1 HYDRATED) -> Resolve & Veto (K3) -> Score (K4) -> Compose (K5: 3-part FatigueEngine + largest-remainder SlotRule + MMR) -> Reveal (K6: ViewportLockMerger)`.
   - All port boundaries return `ProviderOutcome<T>` without throwing exceptions across ports.
   - When signed into YouTube, YTM shelves carry dominant weight (`ytmLoggedInBoost = 2.4`) and render via `YtmPassthroughShelf`, while canonical deduplication, hard vetoes, and fatigue guards still govern.
4. **Read-only `core/` boundary**:
   - Concrete persistence (`DataStoreSignalLogAdapter` with one-time day-1 Room bootstrap, `DataStoreExposureAdapter`, `DataStoreCandidateCacheAdapter`, `DataStoreTasteStoreAdapter`, `DataStoreBrainConfigSource`), `RoomLibraryAdapter`, `HybridCatalogAdapter`, `PlaybackBrainObserver`, and `homeBrainModule` (Koin) live strictly inside `composeApp/`. `core/` remains completely unmodified.
5. **One-time Spotify-style Taste Calibration & Long-Press Veto UI**:
   - `TasteCalibrationScreen` (`TasteCalibrationDestination`) is gated once post-authentication in `App.kt` (enforcing `>= 5` artists with live search + related-artist chaining and `>= 5` genres) and remains re-accessible from Settings.
   - Track and artist vetoes live inside `NowPlayingBottomSheet` (`NotInterestedTrack`, `NotInterestedArtist`), keeping Home card surfaces uncluttered.

## Consequences

- **Positive**:
  - Instant offline/cold-start Home rendering (`LOCAL_READY`) backed by local Room history/favorites/analytics/playlists plus a 12-hour persisted `CandidateCachePort`.
  - Complete replay determinism (`Feed = f(SignalLog, Config, Clock, Seed)`) testable in pure `commonTest` without Android or Room.
  - `TasteCore` provides a clean shared foundation for future S16 Continuum endless radio sequencing.
- **Negative**:
  - Adds a new Gradle module (`:streamify-home-brain`) and segmented local persistence (`home-brain/` segments / `localStorage`, bounded by entry caps).
  - `HomeViewModel` now coordinates both legacy YTM continuation state and `HomeBrain` reactive `homeFeed`.
  - Radio / Up Next (`S06`/`S07`) intentionally remains on YouTube's server-side radio continuation (`RDAMVM`) rather than overriding queue sequencing with `TasteCore`.

## Alternatives rejected

- **Modifying `core/data` / `core/domain` directly**: Rejected because `core/` is an external upstream submodule and non-invasive extension via `streamify-modules/` + `composeApp/` adapters is required by `AGENTS.md`.
- **Persisting pre-computed weights or embedding `kotlinx-datetime` in public ports**: Rejected because weight tuning (`HomeBrainConfig`) would be unable to re-interpret historical events, and `kotlinx-datetime` in public ABI complicates WasmJS/iOS serialization compatibility.
- **Replacing YTM shelves when logged in**: Rejected so signed-in listeners keep YouTube's server-side personalization while benefiting from local vetoes, deduplication, and fatigue protection.

## Compliance

- Verified by pure `commonTest` suites in `streamify-modules/home-brain/src/commonTest/` (`TasteCoreGraphTest`, `FatigueAndVetoTest`, `HomeOrchestratorKernelTest`, `HomeBrainScenarioSimulationTest`), adapter/UI tests in `composeApp/src/{commonTest,jvmTest}/`, `ScreenPolicyTest` / `NavigationContractTest`, and `python3 scripts/verify_docs.py`.
