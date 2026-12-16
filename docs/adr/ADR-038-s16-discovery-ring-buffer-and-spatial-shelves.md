# ADR-038: S16 Logged-Out Discovery Ring-Buffer, Vibe Propagation & Spatial Shelf Contracts

* Status: Accepted
* Date: 2026-12-16
* Verified against: e75193e6284181f771b762c5927766e53b6a6dec

## Context

Most Streamify listeners are logged out of YouTube, so `fetchYtmHomeShelves` does not run. Previously, logged-out K2 harvesting relied on `artistTopTracks` (commercial top-8 hits) and generic regional mood pages cached for 12 hours, while K5 Quick Picks allocated 55% of slots to `FAMILIAR` tracks and allowed obsession bypasses and recent plays to resurface on Home. Unplayed YouTube candidates also arrived with null `AudioFeatures`, leaving K4 and `AffectEngine` without acoustic/mood vectors.

## Decision

1. **Pure-KMP 500-Track Discovery Ring-Buffer (`DiscoveryRingBuffer` in `SegmentedCandidateCacheAdapter`):**
   - Store up to 500 unplayed candidates with up to 6 `ProvenanceEdge`s (`RDAMVM_HOP1`, `RDAMVM_HOP2`, `CO_OCCURRENCE_PLAYLIST`, `RDEM_ARTIST`) in `CachedCandidatePool.discoveryRingBuffer` across Android, JVM, iOS, and WasmJS without modifying `core/` or duplicating Room schemas.
   - Harvest asynchronously on positive playback completions (`>= 85%`), rewinds, or likes (3m debounce, Hop 1 + 25% Hop 2 walk from index `#6..#12`), co-session distinct-artist pairs (community playlist co-occurrence), and 4-persona-seed starvation fill (`< 120` unplayed or `> 8h`).
2. **K3 Zero-Audio Vibe Propagation (`VibePropagationKernel`):**
   - Synthesize `AudioFeatures` (`bpm`, `loudnessDb`, `energy`, `valence`, `tempoBand`, `affectiveConfidence` in `0.25..0.75`) via multi-seed lineage weighted average ($0.68^{(d-1)} \cdot 0.96^r \cdot \beta$), deterministic lexical/duration rules, and 8×8 thumbnail colorimetry fallback (`ThumbnailColorimetry`).
   - Graduate `AffectConfig.psychologyWeight` default from `0.0` to `0.15` (keeping `0.0` as instant kill switch).
3. **K5 Spatial Shelf Contracts (`SpatialShelfPolicy`):**
   - Enforce a global 20-minute Active-Now veto (`nowPlayingTrackKey` + `< 20m` plays) across all Home shelves.
   - Isolate obsession bypass (`2+` plays / `72h`) and up to 2 Dormant Gem slots to **Speed Dial**.
   - Enforce hard 24h track play/skip vetoes, hard 2h canonical artist vetoes, `>= 2` unclicked impression vetoes, and `ACTIVE_ROTATION (< 21d)` exclusion on **Quick Picks** (`70% DISCOVERY / 30% DORMANT_GEMS`, banning `FAMILIAR` backfill of `DISCOVERY`), plus `0.82^n` unclicked viewport decay across re-opens (`> 10m` idle).
   - Surface `MicroVibeShelf` (seed-grouped unplayed tracks) and `JumpBackInShelf` (`20m..72h` Active Rotation).

## Consequences

- **Positive:** Logged-out discovery scales to deep item-to-item `RDAMVM` and human-curated playlist neighbors without `core/` patches; Quick Picks stops repeating recently played songs; unplayed YouTube tracks carry calibrated `AudioFeatures` before playback.
- **Negative:** Background harvesting issues incremental `getRelatedData` / playlist search calls on strong positive signals (bounded by 3m debounce and 1 co-occurrence search per session).

## Compliance

- Enforced by `Phase4SpatialShelfContractsTest`, `DiscoveryRingBufferAndSeedingTest`, and `VibePropagationKernelTest` in `streamify-modules/home-brain/src/commonTest/`.

<!-- doc-verified-against: e75193e6284181f771b762c5927766e53b6a6dec -->
