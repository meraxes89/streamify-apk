# Subsystem B1: Taste Capsule & Feedback Quarantine

**Status:** Active (in implementation on `feat/plane-h-blend`)  
**Locations:**
- Pure KMP (`:streamify-home-brain`): `streamify-modules/home-brain/src/commonMain/kotlin/com/streamify/brain/`
- Host Adapter (`composeApp`): `composeApp/src/commonMain/kotlin/com/streamify/brain/adapter/`

---

## 1. Zero-Knowledge Boundary

B1 knows **nothing** about Supabase, friends, Plane G playlists, or group blending math. It only knows:
- `PlaybackOriginContext(playlistId, kind)` attached to playback sessions.
- How to quarantine `PlaybackOriginKind.BLEND` passive signals from mutating solo `TasteSnapshot` priors.
- How to distill `TasteSnapshot` + `DiscoveryRingBufferSnapshot` + offline `CapsuleMetadataPort` into a deterministic, byte-bounded `TasteCapsuleV1`.

---

## 2. Feedback-Loop Quarantine (`UtilityScope.SOCIAL_BLEND`)

1. `QuarantineTier` remains unchanged (`NONE`, `SOFT_ATTENUATE`, `HARD_QUARANTINE`).
2. `UtilityScope` gains `SOCIAL_BLEND`.
3. `PlaybackOriginKind` (`SOLO`, `STANDARD_PLAYLIST`, `COLLAB_PLAYLIST`, `BLEND`) and `PlaybackOriginContext` are carried on `HomeEvent.PlayFinished`, `HomeEvent.TrackSkipped`, `Signal.Played`, `Signal.Skipped`, and `PlaybackContextFact`.
4. `UtilityQuarantineClassifier.classify` short-circuits when `origin.kind == PlaybackOriginKind.BLEND` to `(QuarantineTier.HARD_QUARANTINE, UtilityScope.SOCIAL_BLEND)`.
5. **Quarantine effects:**
   - Passive `Signal.Played` and `Signal.Skipped` are dropped from `TasteReducer` (`trackPlayWeights`, `trackSkipWeights`, `circadian*`, `coPlayEdges`), while `DefaultHomeBrain`'s `exposureStore` still records exposure for 6-hour echo suppression.
   - Explicit high-agency mutations (`Signal.Liked`, `Signal.PlaylistAdded`, `Signal.Vetoed`, `Signal.Unvetoed`) **pierce** `SOCIAL_BLEND` quarantine and update `TasteReducer` normally.
   - `AcousticSpaceIsolator.buildContextReadContract` (`ContextReadContract`) **exempts** `UtilityScope.SOCIAL_BLEND` from `blockedTrackIdsForSpace` so Blend tracks are never hidden from solo Home shelves.

---

## 3. `TasteCapsuleV1` Wire Contract & Distillation

- **Version:** `v = 1`, `snake_case` JSON, `ignoreUnknownKeys = true`.
- **Locked Caps (`CapsuleCaps`):**
  - `MAX_FAMILIAR_TRACKS = 120`
  - `MAX_DISCOVERY_CANDIDATES = 80`
  - `MAX_TOP_ARTISTS = 50`
  - `MAX_TOP_GENRES = 20`
  - `MAX_CO_PLAY_EDGES = 60`
  - `MAX_VETOED_TRACKS = 200`
  - `MAX_VETOED_ARTISTS = 50`
- **Deduplicated Metadata (`track_catalog`):**
  - Every `videoId` in `familiar_tracks` and `discovery_candidates` must match `^[A-Za-z0-9_-]{11}$` and have a valid `TrackSeedMeta` (`title` non-blank, `title != "Synced Track"`, `durationSec > 0`) in `track_catalog`.
  - Familiar tracks resolve `TrackSeedMeta` offline via `CapsuleMetadataPort.resolveTrackSeeds(keys)` (`RoomCapsuleMetadataAdapter`, chunked Room `song` query + `AcousticFeatureCache` IO-backed sidecar avoiding repeated `Dispatchers.Main` `new_format` Flow queries, capped at 24 cold probes per sync). Unhydrated/placeholder keys are dropped and backfilled from ranks `121..180`.
- **Determinism & Pareto Normalization:**
  - All floating-point scores are quantized to `1e-6` (`round(x * 1_000_000) / 1_000_000.0`) and ties are broken by ASCII `videoId` / `artistId` / `genreKey` ascending.
  - `norm_score = quantize1e6(ln(1 + w) / ln(1 + w_max))` puts heavy and casual listeners on `(0.0, 1.0]`.
  - `fast_share = quantize1e6(w_fast / (w_fast + w_slow + 1e-9))` exposes fresh 4-day binges.

---

## 4. Host Adapter & Export Coordination

- `BlendPlaylistRegistry` maintains `blendLocalIds` and `blendSyncUuids` and resolves `PlaybackOriginContext` for `SharedViewModel -> PlaybackBrainObserver.onTrackChanged(...)`.
- `PlaybackBrainObserver` captures `origin` on `ActiveSession` at track-start time so queue switches never misattribute finishing tracks.
- `CapsuleExportCoordinator` observes `HomeBrain.tasteCore.snapshot` and exposes:
  - `maybeUploadPassive(nowEpochMs)`: `12h` cooldown, `cursor` delta `>= 8` or veto change, SHA-256 idempotency short-circuit, GZIP compression, and upload via `TasteCapsuleUploadPort` (wired to `PlaneHBlendClient` in B5).
  - `triggerCapsuleSyncAsync(forceFresh)`: app-scoped coalesced single-flight `Deferred<Result<Boolean>>` so concurrent passive/eager triggers share one pipeline and survive ViewModel/sheet dismissal.
  - `ensureFreshCapsuleForBlend()`: `suspend` wrapper awaiting `triggerCapsuleSyncAsync()` (bootstrapping via `RoomBrainBootstrapMiner` if `cursor == 0`).

<!-- doc-verified-against: f775e078d69e0371e691a15b9c16632b3215e949 -->
