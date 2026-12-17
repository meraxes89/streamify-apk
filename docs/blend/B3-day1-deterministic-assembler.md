# Subsystem B3 — Day-1 Deterministic KMP Assembler (`:streamify-blend`)

Status: Implemented in `:streamify-blend` (`streamify-modules/blend`) and `composeApp` host orchestrator (`BlendAssemblyCoordinator`).

## 1. Zero-Knowledge Boundary & Module Wiring

- `:streamify-blend` depends on `api(projects.streamifyHomeBrain)` to share `TasteCapsuleV1` and `TrackSeedMeta` at compile time without duplicating wire DTOs.
- `:streamify-blend` has zero dependencies on `:streamify-supabase`, Room, Koin, or Ktor.
- Registered in `settings.gradle.kts` and exposed to `composeApp` via `api(projects.streamifyBlend)`.

## 2. Two-Phase Pure Architecture

1. **Phase 1 — `BlendBridgePlanner.plan(members, serverVetoedTrackIds)`:**
   - Pure synchronous pre-planner (`<1ms`). Computes preliminary entity overlap $\Omega_{\text{entity}} = \max_{(u,v)}(0.60 \cdot J_w(\text{Artists}_u, \text{Artists}_v) + 0.40 \cdot J_w(\text{Tracks}_u, \text{Tracks}_v))$.
   - Emits up to 3 `RDAMVM<videoId>` queries (limit 15) iff `activeMembers.size == 1`, $\Omega_{\text{entity}} < 0.22$, or non-vetoed union discovery `< 30` tracks.
2. **Phase 2 — `BlendAssembler.assemble(input)`:**
   - Pure synchronous, offline-testable state machine producing `BlendAssemblyResult.Success(BlendSlateV1)` or `BlendAssemblyResult.InsufficientSignal`.

## 3. Deterministic Math & Cold-Start Resilience

- **Pure Crypto (`Sha256Pure.kt`):** RFC 6234 pure-Kotlin SHA-256 + `SplitMix64` deriving `EpochSeed` from `SHA256("$playlistId|$utcDateIso|$memberSetHash")[0..7]`.
- **Canonical Ordering & Vetoes:** Members sorted by ASCII `userId`; global veto set merges `serverVetoedTrackIds`, `vetoedVideoIds`, and `vetoedArtistIds`.
- **Unified Affinity $S(u, i)$ & Co-Attribution ($\tau_{\text{co}} = 0.38$):** Combines direct track score (`+18%` `fastShare`, `+8%` `liked`, or `0.62 * bridgeScore`) and indirect artist/co-play score (`0.78 * A(u, i)`).
- **5-Modal Pairwise & Group `match_pct`:** Weighted Jaccard on artists (`0.36`), tracks + cross-satisfaction (`0.26`), genres (`0.14`, redistributed when `< 2` genres), 6-D trait cosine (`0.12`), and Gaussian BPM/energy overlap (`0.12`), calibrated to `12..99` and aggregated via power mean ($p = 0.5$) for `k = 3..5`.
- **3-Day Fatigue & 50-Track Quota (`QuotaAllocator.kt`):** Enforces max 2 tracks per artist across Consensus (`<= 14`), Discovery/Bridge (`8` or `10`), and credit-adjusted Sainte-Laguë Solo slots. Handles cold-start Case A (`>= 2` active + cold), Case B (`1` active -> `35 + 15`, `match_pct = 50`, `is_provisional = true`), and Case C (`0` active -> bridge or `InsufficientSignal`).
- **Sequencing (`AcousticSequencer.kt`):** Pins top Consensus track at slot 0 and greedily sequences slots `1..49` for rank front-loading, smooth BPM/energy transitions, avatar turn-taking, and `-1.50` same-artist anti-clumping with `quantize1e6` + ASCII `videoId` tie-breaking.

## 4. Host Orchestration (`BlendAssemblyCoordinator.kt`)

Located in `composeApp/src/commonMain/kotlin/com/streamify/sync/blend/BlendAssemblyCoordinator.kt`:
1. `CapsuleExportCoordinator.ensureFreshCapsuleForBlend()`
2. `PlaneHBlendClient.prepareBlendAssembly(playlistId)` + parallel peer capsule download (self capsule read in-memory via `getOrDistillLocalCapsule()`)
3. `BlendBridgePlanner.plan(...)` + parallel `BlendBridgeFetcher` (`withTimeoutOrNull(1_200L)`)
4. `BlendAssembler.assemble(...)`
5. `PlaneHBlendClient.commitBlendSlate(...)` with 1x `EPOCH_CONFLICT` retry, updating `BlendOverlayStore` and invoking `onSlateCommitted(playlistId)`.

<!-- doc-verified-against: b9d7ed89d46e6dec95afd4bf7dfab882106b98e3 -->
