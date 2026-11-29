---
id: S16
title: Continuum radio
tier: feature
status: active
owner: recommendation
sources: [streamify-modules/home-brain, composeApp/src/commonMain/kotlin/com/streamify/brain, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/home/calibration, docs/architecture/engines/04_neural_continuum.md]
tests: [streamify-modules/home-brain/src/commonTest, composeApp/src/commonTest/kotlin/com/streamify/brain, composeApp/src/jvmTest/kotlin/com/streamify/brain, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/viewModel/TasteCalibrationSelectionTest.kt, composeApp/src/jvmTest/kotlin/com/maxrave/simpmusic/viewModel/TasteCalibrationViewModelTest.kt, composeApp/src/commonTest/kotlin/com/streamify/brain/RoomBrainBootstrapMinerTest.kt]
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
- Playback queue & Radio / Up Next execution (`S06`/`S07` via `SharedViewModel`, `MediaPlayerHandler`, and YouTube's server-side `RDAMVM` radio continuation — `TasteCore` is intentionally not wired to override YouTube radio sequencing).

## Current truth

- **Active shipped foundation**: `:streamify-home-brain` compiles across Android, JVM Desktop, iOS, and WasmJS with pure `commonMain` dependencies (`kotlin.stdlib`, `kotlinx.coroutines.core`, `kotlinx.serialization.json`) and `Long` epoch-ms + `localHourOfDay` (`0..23`) timestamps in its public ABI.
- **K1 `TasteCore`**: Folds immutable `Signal`s incrementally by cursor into `TasteModel` using volume-shrunk anchors (`anchorPriorMass = 45.0`), integer-interned degree-normalized tripartite + co-play graph diffusion (`User ↔ Track ↔ Artist ↔ Genre`, `Artist ↔ RelatedArtist`, session `Track ↔ Track`), 4 circadian buckets (`05-11`, `12-17`, `18-21`, `22-04`), and per-bucket acoustic profiles (`bpm`, `loudnessDb`, `musicKey`, `keyScale`).
- **K2–K6 `HomeOrchestrator`**: Runs Phase 0 `LOCAL_READY` (`LibraryPort` + persisted 12h `CandidateCachePort`) followed by Phase 1 `HYDRATED` (`supervisorScope` + `withTimeoutOrNull` over `CatalogPort`), deduplicates cross-pool tracks via `IdentityResolver`, hard-filters vetoes and live broadcasts, applies 3-part `FatigueEngine` (`F_echo * F_overplay * F_impression` with 4x ignored impression 72h mute), composes largest-remainder `SlotRule` + MMR shelves, and preserves viewport-locked Quick Picks slots with staged refresh promotion.
- **Logged-in YTM respect**: When signed into YouTube, YTM personalized shelves receive dominant weight (`ytmLoggedInBoost = 2.4`) and render via `YtmPassthroughShelf` while vetoes, deduplication, and fatigue guards still govern.
- **Canonical artist identity (hardening pass)**: `IdentityResolver` now exposes `normalizeArtist` (strips ` - Topic` / `Official` suffixes, featured collaborators, casing/whitespace) plus `canonicalArtistKey`/`canonicalArtistKeys` bridging artist IDs and normalized names. Hard vetoes & dismisses (`ResolveAndVetoKernel`), artist affinity / anchor-match fallback (`ScoringKernel` via `ArtistIdentityIndex`), artist cooldown (`FatigueEngine`), and the `maxPerArtist = 1` Quick Picks diversity constraint + artist carousel dedup (`ShelfComposer`) all match on canonical keys, so an artist under an official `UC…` id, an auto-generated Topic id, or a bare `artistNames` entry is treated as one human artist. `HomeEvent.ArtistVetoed` records the vetoed artist's normalized name as an `nm:` pseudo-id in its exposure record to power the bridge.
- **Fast local persistence (hardening pass)**: `composeApp` brain storage moved off monolithic DataStore JSON rewrites. `SegmentedBrainStore.kt` (common) implements `SignalLogPort`/`ExposureStorePort`/`TasteStorePort`/`CandidateCachePort` over a `BrainSegmentWriter` (append log of single-signal JSON lines + compacted snapshot, recompacted at most once per 200 appends): directory-backed files on Android (`filesDir/home-brain/`, installed via `AndroidBrainSegmentWriter.install`) and JVM (`~/.simpmusic/home-brain/`), Foundation-file based on iOS, and `localStorage` on wasmJs (DataStore fallback semantics preserved). Impression writes batch in memory (`BufferedExposureStoreAdapter`) and flush on a 2s debounce, at 64 buffered records, or on explicit lifecycle-stop `flush()` — no disk write per visible tile. Legacy DataStore state migrates once via `migrateLegacyDataStoreBrainState`.
- **Bounded `audioFeatures` (hardening pass)**: `RoomLibraryAdapter.audioFeatures` serves from a 512-entry in-memory copy-on-write LRU (negative entries cached) and fetches misses with up to 16 parallel Room reads instead of 120 sequential `getNewFormat` waits, so Phase 0 `LOCAL_READY` stays within its local budget.
- **Widened logged-out funnel (hardening pass)**: `CatalogPort` gains `fetchNewReleases` (personalized `HomeRepository.getNewRelease()` filtered to known/related/anchor artists by id or normalized name) and `fetchMixTracks` (real tracks behind mood/genre browse pages via `getGenreData`/`getMoodData`, hydrated for the top 2 mixes). `CandidateHarvester` feeds both into the FRESHNESS/DISCOVERY pools, and `ShelfComposer` renders a dedicated `NewReleasesShelf` ("New releases for you", `maxPerArtist = 1`) while logged-in YTM behavior is unchanged.
- **FAMILIAR score rebalance (hardening pass)**: `ScoringKernel` saturates the stacked familiar bonuses (`analyticsTop + favoriteBoost + playlistBoost`) sub-linearly past `familiarStackCap = 1.6` (component `familiarSaturation`) and adds a `freshArtistDiscovery = 0.85` lift for unplayed tracks from high-affinity artists, so fresh album cuts from favorite artists rotate into Quick Picks instead of losing to ~4.5-stacked old favorites.
- **Real-time signals, un-veto restore & neutral acoustic fit**: `PlaybackBrainObserver` caches track `genres` + `sourceOrigin` across Home shelf launches (`rememberTrackContexts`), resolves known `artistGenres` from `TasteCore`, and emits `HomeEvent.PlaylistAdded` from `NowPlayingBottomSheetViewModel` / `SongSelectionViewModel` (`Signal.PlaylistAdded`). `HomeEvent.UnvetoTrack` / `HomeEvent.UnvetoArtist` clear both `Signal.Unvetoed` and persisted `ExposureKind.DISMISSED` records (`ExposureStorePort.clearDismissed`), surfaced via **Settings → Content → "Hidden Tracks & Artists"** using stored human-readable labels (`vetoedTrackLabels` / `vetoedArtistLabels`). `ScoringKernel.acousticFit` is neutral-centered in `[-0.5, +0.5]` so unplayed discovery candidates without `NewFormatEntity` BPM/loudness metadata (`0.0`) are not penalized relative to played tracks.
- **Backup export, restore & large-library auto-alignment**: `backupNative` on Android and JVM flushes `ExposureStorePort` and archives exportable `home-brain/` segments (`signals`, `exposures`, `taste`, excluding `candidates`/`restore_pending`) alongside `DB_NAME` and `.preferences_pb`. On `.backup` import (`restoreNative`), archives carrying validated `home-brain/` entries (`isExportableHomeBrainEntry` + canonical path guard) retain restored brain history/anchors/vetoes while clearing `candidates`; legacy or DB-only `.backup` archives invoke `prepareHomeBrainAfterBackupRestore` to wipe stale brain segments and stage a `BrainSegments.RESTORE_PENDING` marker before process restart so `SegmentedSignalLogAdapter` re-aligns `TasteCore` directly from the restored Room DB via `RoomBrainBootstrapMiner` (paginated all-device `PlaybackEventEntity` mining + `song.totalPlayTime` legacy backfill, chunked `SONG_QUERY_CHUNK_SIZE = 400` Room lookups, balanced `500` likes / `300` round-robin playlist / `1,200` play caps) while bypassing any stale DataStore `SIGNAL_LOG_JSON` carried in the backup.
- **Taste Calibration Floating M3 Stage (`#403`)**: `TasteCalibrationScreen` (`composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/home/`) uses pure geometry/timing tokens (`CalibrationTokens`), `MaterialTheme.colorScheme` + `typo()` under `ForceDarkContent` on both first-run (`App.kt`) and Settings (`HomeScreenGraph.kt`) entry points, a smooth color-animated `AmbientThemeGlow` backdrop tinted via `rememberPaletteState()` from the latest selected artist's artwork, full-height bleeding content behind translucent top/bottom Liquid Glass overlays (floating glass search field, scrollable `CalibrationHeroIntro`, detached `ArtistStack` mix dock capsule with expandable selected-artist review tray), alternating-column staggered artist circles (`GridCells.Fixed` derived from `minTileWidth` + `artistStaggerOffsetDp`) with neutral hairline rims and spotlighted `"Similar to …"` neighbors, horizontally staggered `buildGenreSwimlanes` + `GenreCategoryFilterBar`, cross-platform `LocalHapticFeedback`, `strings.xml` + `<plurals>` localization, `>= 48.dp` targets / full semantics, `TasteCalibrationPreviews`, and deterministic unit + ViewModel coverage (`TasteCalibrationSelectionTest`, `TasteCalibrationViewModelTest`).

## Interfaces

- **Ports (`com.streamify.brain.spi`)**: `SignalLogPort`, `LibraryPort`, `CatalogPort` (incl. `fetchNewReleases`, `fetchMixTracks`), `IdentityResolver` (incl. `canonicalArtistKey`, `canonicalArtistKeys`), `ExposureStorePort` (incl. `clearDismissed`, `flush`), `CandidateCachePort`, `TasteStorePort`, `BrainClock`.
- **Public API (`com.streamify.brain.api`)**: `HomeBrain` (`feed: StateFlow<HomeFeedSnapshot>`, `onEvent`, `refresh`, `applyStagedRefresh`, `saveCalibration`, `updateConfig`) and `TasteCore` (`snapshot: StateFlow<TasteSnapshot>`, `scoreArtist`, `scoreGenre`, `relatedArtists`, `circadianBoost`). Shelves include `QuickPicksShelf`, `ArtistCarouselShelf`, `MixGridShelf`, `ChartShelf`, `PlaylistShelf`, `YtmPassthroughShelf`, and `NewReleasesShelf`; `OriginTag` includes `NEW_RELEASE`. Events include `PlaylistAdded`, `UnvetoTrack`, and `UnvetoArtist`.

## Decisions and specs

- ADR: [ADR-014](../adr/ADR-014-home-brain-and-taste-core.md) — pure-KMP `:streamify-home-brain`, immutable `SignalLog`, 6-kernel pipeline, and read-only `core/` boundary.
- Spec: [04_neural_continuum.md](../architecture/engines/04_neural_continuum.md) *(historical native/CLAP blueprint; active taste modeling lives in `:streamify-home-brain`)*.

## Known limits / debt

- `TasteCore` tracks artist/genre/circadian/acoustic profiles for HomeBrain; YouTube's server-side `RDAMVM` radio continuation remains the Up Next queue engine (`S06`/`S07`).
- Local Gradle test execution for `:streamify-home-brain:jvmTest` and `:composeApp:jvmTest` is deferred until CI or explicit build verification.
- The segmented brain store is directory/localStorage-based and local-only (not synced across devices or partitioned by account sign-out).
- New `calibration_*` string resources live in default `values/strings.xml`; non-English locales fall back to English until translated, and rendered TalkBack / RTL passes on device are pending.

## Refinement backlog

- Consider hydrating artist albums (beyond `fetchNewReleases`) into the logged-out funnel once `AlbumRepository` paging is exposed through `CatalogPort`.

<!-- doc-verified-against: fa156c448af13def35a3f8dcc4f9462eedeb0b58 -->
