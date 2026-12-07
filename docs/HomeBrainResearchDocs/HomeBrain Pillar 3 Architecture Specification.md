# Architecture Specification — Pillar 3: Affective Safety, Recalibrated Mood Regulation & MEAM Guardrails

### Architectural Premise, Root Cause & System Envelope

**Root Cause:** `HomeBrain`'s existing `affect/` package embeds four empirically outdated or structurally brittle assumptions:
1. **Over-claimed heuristics:** `SessionAppraiser` uses rigid Kahneman Peak-End (`0.7 * peak + 0.3 * end`), contradicting Schäfer et al. (2014) showing continuous session-wide averages dominate retrospective musical evaluation; `IsoTrajectoryController` forces a 2-step `MATCH -> PROBE` ramp despite Lowe-Brown et al.'s (2024/2026, $N=193$) pre-registered Spotify trial showing Iso and direct compensatory trajectories work equally well across 7 spontaneous patterns; and `LikingWantingStore` implies a rodent dopamine/opioid dissociation refuted in human music pharmacology (Ferreri et al., 2019 *PNAS*; Laeng et al., 2021; Mas-Herrero et al., 2023; Huron's 2023 retraction of Prolactin Theory).
2. **Valence-blind dead zone:** `GoalPosteriorEngine` (`CATHARSIS`) and `AntiRuminationFilter` gate on `affectiveConfidence >= 0.6f` and `valence <= 0.35`, yet `RoomLibraryAdapter` intentionally sets `valence = null` (`affectiveConfidence = 0.3f`)—leaving local-library listeners completely unprotected from nocturnal rumination lock-in while risking false sadness inference if naive BPM fallbacks are added.
3. **Unchecked MEAM ambush surface:** `FatigueEngine.restedRevivalBonus()` and `LikingWantingStore.nostalgiaBoost` resurface dormant high-attachment tracks (`30–180d` / `>= 60d`) with zero vulnerability gating—directly violating Mehl, Belfi et al. (2025, negative affect spikes exclusively after memory-evoking music for up to 20 min) and Sakka & Saarikallio (2020, 50% negative MEAM recall in depressed listeners vs. 0% controls).
4. **Conflation of safety invariants with ranking weights:** Keeping `psychologyWeight = 0.0` (shadow-by-default) should gate *affective ranking boosts*, never user safety boundaries like `MemoryMute` or late-night Throwback ambush suppression.

**Operating Mode:** **Brownfield Surgical Mode.** Pillar 3 upgrades `:streamify-home-brain`'s `affect/` package and its seam into `FatigueEngine` / `ScoringKernel` in-place while preserving all Hard Invariants:
- Pure KMP (`Android`, `JVM`, `iOS`, `wasmJs`) with only `kotlin.stdlib`, `kotlinx.coroutines.core`, and `kotlinx.serialization.json`.
- Zero modifications to `core/`; `RoomLibraryAdapter` remains untouched (`valence = null`, `affectiveConfidence = 0.3f`).
- **`isPrivateSession == true` Hard Stop:** Checked as the first guard statement on *every* read, update, shadow evaluation, and persistence call in `AffectEngine`.
- **Shadow-by-default:** `AffectConfig.psychologyWeight = 0.0f` (`maxPsychologyWeight = 0.45f`), persisted locally in `BrainSegments.AFFECT` (`SegmentedAffectStoreAdapter`), inspectable and kill-switchable in `AdminDashboardScreen` $\to$ **Brain** tab.
- **Zero clinical labels** in user-facing UI or telemetry strings; zero Pillar 4 UI layout/copy design.

#### Canonical Ownership, Persistence & Quantitative Performance Envelope

| State Artifact | Role | Single Writer / Owner | Storage & Compute Envelope |
| :--- | :--- | :--- | :--- |
| `BrainSegments.AFFECT` (`PersistedAffectState` v2) | Durable local affect state + `MemoryMuteRegistry` + shadow counters | `AffectEngine` (single-writer coroutine via `SegmentedAffectStoreAdapter`) | $\le 38\text{ KiB}$ JSON serialized (`LikingWantingStore` capped at 800 tracks, `MemoryMuteRegistry` capped at 500 entries, `ShadowEvalLedger` fixed ring) |
| `LiveAffectSessionState` | Ephemeral in-session appraisal, trajectory FSM, rumination & 20m MEAM cooldown | `AffectEngine` | $< 0.15\text{ ms}$ update per `InterpretedSignal` |
| `AffectShadowEvaluator` | Counterfactual dual-scoring (`w = 0.0` vs. `w = candidate`) | `AffectEngine` (read-only over `ScoringKernel` base scores) | $< 1.8\text{ ms}$ p95 over `1,200` candidates (reuses Pillar 2 base scores; zero duplicate graph diffusion) |
| `Pillar3AffectHooks` | Frozen read-only contract consumed by `ScoringKernel`, `FatigueEngine`, and Pillar 4 | Emitted by `AffectEngine` | Immutable snapshot; zero heap churn on hot read |

- **What We Are NOT Building (with Upgrade Triggers):**
  - *No lyric sentiment / NLP emotion classifier in `commonMain`* — violates dependency/storage budgets and risks creepy covert mood surveillance (Lowe-Brown 2024–2026 ethics boundary). **Upgrade trigger:** never for covert surveillance; only if explicit opt-in user mood tags are introduced in Pillar 4.
  - *No Prolactin-based or gender-stereotyped clinical rules* — Huron formally retracted Prolactin Theory in 2023; Carlson et al.'s mPFC/Discharge pattern is modeled strictly via observable behavioral Discharge loops without assuming user gender or clinical status.
  - *No auto-diagnosis or therapeutic intervention prompts* — HomeBrain offers quiet acoustic lateral paths and instant memory controls, never clinical warnings.

---

## 1. Recalibrated Affective Models

Every existing `affect/` component is recalibrated to empirical evidence maturity while preserving `PersistedAffectState` wire compatibility.

### 1.1 `SessionAppraiser` (Continuous Session Average + Secondary Peak/End Modifiers)

Replacing Kahneman's `0.7 * peak + 0.3 * end` with Schäfer et al.'s (2014) continuous session-average dominance, integrated with Pillar 1's disambiguated skips and the ~20-minute autonomic settling window:

- **Input Eligibility Filter:**
  - Exclude `OFFLINE_INTERRUPTION`, `SOCIAL_MISMATCH`, `VOCAL_ENTRY_SHIELD`, and `HARD_QUARANTINE` (`SLEEP`, `HOUSEHOLD_SHARED`) tracks from negative appraisal penalties so utility sessions or car handoffs never falsely trigger `openingSafeHarborBoost()`.
- **Continuous Duration-Weighted Session Mean ($\bar{r}_{\text{cont}}$):**
  For eligible session tracks $i = 1 \dots N$ with per-track reward $r_i \in [0, 1]$ and capped duration weight $d_i = \text{clamp}(\text{activePlayedMs}_i / 180{,}000,\; 0.20,\; 1.50)$:
  $$\bar{r}_{\text{cont}} = \frac{\sum_{i=1}^{N} d_i \, r_i}{\sum_{i=1}^{N} d_i}$$
- **Disambiguated Skip-Storm Penalty ($P_{\text{storm}}$):**
  Count only `GENUINE_AVERSION` and `WRONG_MOMENT_FAVORITE` skips within a rolling 5-track window (`stormCount`). Apply penalty only when `stormCount >= 3`:
  $$P_{\text{storm}} = \min\left(0.45,\; 0.15 \cdot (\text{stormCount} - 2)\right)$$
- **Autonomic Settling Credit ($b_{\text{settle}}$):**
  If uninterrupted low-turbulence duration $\ge 20\text{ min}$ (comfort/stress meta-analysis window: 21–45+ min) with zero `GENUINE_AVERSION` skips in the last 4 tracks, add $b_{\text{settle}} = +0.08$.
- **Recalibrated Session Appraisal Formula:**
  $$S_{\text{appraised}} = \text{clamp}\left(0.60 \cdot \bar{r}_{\text{cont}} + 0.20 \cdot r_{\text{peak}} + 0.20 \cdot \max(0,\; r_{\text{end}} - P_{\text{storm}}) + b_{\text{settle}},\; 0.0,\; 1.0\right)$$
- **`openingSafeHarborBoost()` Trigger:**
  Activates on next session launch (within `18h`, non-quarantined) iff `$S_{\text{appraised}} < 0.38$` OR the prior session terminated inside an unresolved `stormCount >= 3` OR `ruminationTier == PROTECTIVE_CEILING`.

### 1.2 `RegulationTrajectoryController` (Refactoring `IsoTrajectoryController`)

Replaces the rigid 2-step `MATCH -> PROBE -> RESOLVED` Iso ramp with a **4-trajectory adaptive state machine** reflecting Lowe-Brown et al.'s (2024/2026) finding that Iso and direct mood-compensatory playlists perform equally well while listeners spontaneously follow distinct ordering strategies:

```kotlin
@Serializable
enum class RegulationTrajectory {
    HOLD_SPACE,           // Non-judgmental validation / soothing calm / grief container (Yoon et al.)
    GENTLE_ISO_BRIDGE,    // Optional gradual lateral shift after >= 15-20m holding (Starcke / MoodDJ)
    DIRECT_COMPENSATORY,  // Immediate pivot to verified safeHarbors / restorative anchors (Lowe-Brown)
    AROUSAL_RELEASE       // Arousal-matched catharsis -> grounded transition after ~10m (Sharman & Dingle)
}

@Serializable
enum class TrajectoryPhase {
    OBSERVING,
    HOLDING_SPACE,
    OFFERING_LATERAL_PATH,   // Soft, optional bridge; never coerces queue
    USER_ACCEPTED_BRIDGE,
    USER_PREFERS_HOLD,       // Cooldown >= 20m after bridge rejection
    USER_PIVOTED_COMPENSATORY
}
```

#### State Transitions & User-Agency Laws
1. **Entry (`OBSERVING -> HOLDING_SPACE`):** Triggered when Pillar 2 `m[EMOTIONAL_SOLACE] >= 0.40` OR `GoalPosteriorEngine` leads with `SOLACE_CALM` / `CATHARSIS`, without requiring `valence != null`.
2. **Minimum Holding Window (Preventing Premature Cheerfulness):**
   - For low-arousal solace: remain in `HOLDING_SPACE` for at least `>= 15 min` (or `>= 4` tracks) before `OFFERING_LATERAL_PATH` is eligible—unless `ruminationLockInRisk >= 0.45` or user explicitly initiates a deliberate search pivot (`-> USER_PIVOTED_COMPENSATORY`).
   - For high-arousal catharsis (`energy >= 0.68`, `AROUSAL_RELEASE`): honor arousal-matched intense tracks for `>= 10 min` (Sharman & Dingle 2015: 10 min of self-selected extreme music reduces hostility and raises positive active feelings) before offering grounded/inspired lateral continuations.
3. **Personal Trajectory Prior (`trajectoryDirichlet`):**
   - Persists per-user Dirichlet counts over the 4 `RegulationTrajectory` modes (`priorAlpha = 1.5f`).
   - If the user skips an `OFFERING_LATERAL_PATH` candidate (`WRONG_MOMENT_FAVORITE` or `GENUINE_AVERSION`), immediately transition to `USER_PREFERS_HOLD` (suppress further bridges for `>= 20 min`), increment `HOLD_SPACE` posterior, and do **not** penalize the skipped lateral track's global affinity.
   - If the user completes a lateral bridge track, transition to `USER_ACCEPTED_BRIDGE` and update the active trajectory posterior (`GENTLE_ISO_BRIDGE` or `DIRECT_COMPENSATORY`).

### 1.3 `LikingWantingStore` (Behavioral Durability Reframing)

Retains serialized JSON keys (`liking`, `wanting`, `longTermFamiliarity`, `lifetimeLiking`, `hookBonus`, `stableRouteVolumeDeltaDb`) for 100% backwards compatibility with `BrainSegments.AFFECT`, while retiring the outdated dopamine-vs-opioid framing (Ferreri et al., 2019 *PNAS*):

- **`wanting` (21d fast decay) $\to$ Short-Term Incentive Velocity / Compulsive Pull:** Incremented on high-velocity short-horizon replays, especially rapid `AUTOPLAY` or burst plays.
- **`liking` (45d) + `longTermFamiliarity` (365d) + `eudaimonicDepth` $\to$ Enduring Attachment:** Driven by Pillar 1 `DEEP_RESONANCE` lyrics, `seekBack` `hookBonus` (`[0.15, 0.85]`), positive `stableRouteVolumeDeltaDb`, and Pillar 2's `EUDAIMONIC_ANCHOR` multi-day voluntary durability.
- **Upgraded Classification Predicates:**
  - **`isCravingTrap(trackId)`:** `(wanting - liking > 0.20f) || (pillar2Lifecycle == SATIATING_EARWORM)` — flags earworm binge traps for gentle cooling rather than over-promotion.
  - **`isVerifiedSafeHarbor(trackId)`:** `((liking - wanting > 0.15f) || (pillar2Lifecycle == EUDAIMONIC_ANCHOR)) && !memoryMuteRegistry.isMuted(trackId) && !meamSafetyGate.isSoftQuarantined(trackId) && (recentSkipRate < 0.15f)` — guarantees safe harbors are never painful memory triggers or burned-out earworms.

### 1.4 `GoalPosteriorEngine` & `OptimalArousalUtility`

1. **`GoalPosteriorEngine` (Pillar 2 Coupled, Sparse-Valence Safe):**
   - Preserve existing `AffectGoal` enum values (`COMFORT`, `ENERGIZE`, `FOCUS`, `EXPLORE`, `CATHARSIS`) and add additive `SOLACE_CALM` and `HERITAGE_REFLECT` (with `UnknownFallbackEnumSerializer`).
   - **Remove the `affectiveConfidence >= 0.6f` hard gate on `CATHARSIS` / `SOLACE_CALM`.** Instead, fuse Pillar 2's 7-mode simplex `SituationalModeDistribution` as an informative prior with Dirichlet updates gated by Pillar 1's disambiguated evidence (`PRIVATE_BUBBLE`, `DEEP_RESONANCE`, `energy` arousal band, `activeLinguisticCoherence`).
2. **`OptimalArousalUtility` (Satiation & MEAM-Gated):**
   - Replace static satiation with Pillar 2's lifecycle-aware satiation (`satiation = 0.0f` for `EUDAIMONIC_ANCHOR`, `1.0f` for `SATIATING_EARWORM`).
   - Multiply `nostalgiaWeight * nostalgiaBoost` by **`MeamSafetyGate.resurfacingMultiplier(track, context)`** (`0.0f` during blocked windows) so `OptimalArousalUtility` can never bypass MEAM protection.

---

## 2. Rumination Detection & Non-Coercive Lateral Exits

Distinguishes **healthy solace / reflective processing** (Taruffi & Koelsch; Yoon et al.; Sharman & Dingle) from **prolonged solitary ruminative lock-in & maladaptive Discharge** (Garrido & Schubert; HUMS; Carlson et al.)—even when `valence == null`.

### 2.1 Sparse-Valence Safety Architecture (`ValenceAvailabilityTier`)

```kotlin
enum class ValenceAvailabilityTier {
    CATALOG_HIGH,          // valence != null && affectiveConfidence >= 0.60f
    HEURISTIC_ENERGY_ONLY, // valence == null && energy != null (RoomLibraryAdapter default: 0.30f)
    METADATA_ABSENT        // valence == null && energy == null
}
```

**Hard Anti-Hallucination Invariant:**
When `valence == null`, slow tempo (`bpm <= 85`) or quiet loudness (`loudnessDb <= -13 dB`) MUST produce **`inferredSadness = 0.0f`**. Ambient focus, lo-fi beats, classical piano, and sleep soundscapes are never treated as depressive.

### 2.2 Stateful `RuminationLockInDetector`

Evaluates a rolling window of the last `W = 12` active session tracks (`liveAffectSessionState`). Returns `RuminationAssessment(risk: Float, tier: RuminationTier, reasonMask: Int)` using a **strict precondition gate** followed by two-tier scoring:

#### Mandatory Precondition Gate (Short-Circuit to `risk = 0.0f` if ANY fails)
1. `acousticSpace == PRIVATE_BUBBLE` (solitary auditory bubble; shared rooms/cars are excluded).
2. `utilityScope !in {SLEEP, FOCUS_WALLPAPER, HOUSEHOLD_SHARED}` (Pillar 1 utility sessions and daytime ADHD single-track focus loops are strictly excluded!).
3. `m[COGNITIVE_SHIELD] < 0.45f` AND `m[ACTIVE_EXPLORATION] < 0.45f`.
4. Session depth reached: `activeSessionDurationMs >= 25 min` OR `eligibleTrackCount >= 6` (ensures brief 10–20 min healthy solace/release is never prematurely flagged).

#### Two-Tier Lock-In Risk Formula (`risk` in `[0f, 1f]`)

Let `verbalShare` = fraction of window tracks with `trackLinguistic.estimatedVerbalLoad >= 0.55f` (comprehended vocal lyrics; pure instrumentals yield `0.0`). Let `narrowClusterEntropy` = normalized Shannon entropy of `(trackId, artistId)` across the last 8 tracks ($0.0$ = trapped on 1 song, $1.0$ = 8 distinct artists).

- **Tier A (`CATALOG_HIGH`, `valence != null`):**
  - `lowValenceShare` = fraction of window tracks with `valence <= 0.35f`.
  - Base score:
    $$r_A = 0.35 \cdot \text{lowValenceShare} + 0.25 \cdot \mathbb{I}[\text{nocturnal}_{22..5}] + 0.20 \cdot (1 - \text{narrowClusterEntropy}) + 0.20 \cdot \text{distressBehavioralIndex}$$
- **Tier B (`HEURISTIC_ENERGY_ONLY` or `METADATA_ABSENT`, `valence == null`):**
  - Requires **comprehended vocal lock-in** (`verbalShare >= 0.65f` — guarantees ambient/instrumental tracks score `0.0f`!).
  - Captures HUMS behavioral signatures (*"replaying songs over and over"*, *"stuck in a narrow nocturnal loop"*, *"maladaptive Discharge turbulence"*):
    $$r_B = \mathbb{I}[\text{verbalShare} \ge 0.65] \cdot \Big( 0.30 \cdot \mathbb{I}[\text{nocturnal}_{22..5}] + 0.30 \cdot (1 - \text{narrowClusterEntropy}) + 0.20 \cdot \text{durationEscalation} + 0.20 \cdot \text{distressBehavioralIndex} \Big)$$
  - Where:
    - `durationEscalation` $= \text{clamp}((\text{sessionMin} - 25) / 40,\; 0,\; 1)$.
    - `distressBehavioralIndex` $\in [0, 1]$ combines: (a) narrow-loop rinse cycling (`>= 3` replays of 1–2 comprehended vocal tracks in solitary late-night with `sessionMin >= 35`), (b) Discharge/turbulence markers (skipping calmer/unrelated tracks while returning to the same intense/vocal cluster, or `stormCount >= 2` + abrupt mid-track restarts), and (c) declining rolling `SessionAppraiser` trajectory.
  - **Healthy Solace Attenuation:** If the listener is browsing varied reflective tracks (`narrowClusterEntropy >= 0.65`) with stable completion (`stormCount == 0`) and `sessionMin < 50`, multiply $r_A, r_B$ by `0.55f`—preserving uninterrupted reflective space.

#### Risk Tiers & Upgraded `AntiRuminationFilter`

| `RuminationTier` | Risk Range | `QuickPicksShelf` & Shelf Filter Behavior | Autoplay / Queue Continuation Behavior |
| :--- | :---: | :--- | :--- |
| **`NONE`** | `< 0.45` | Pass-through (no filtering; full emotional space held) | Pass-through |
| **`SOFT_LATERAL_OFFER`** | `0.45 .. 0.71` | Cap bleak/lock-in cluster tracks at **`0.65`** of shelf; guarantee **`>= 2` non-coercive lateral exits** in top-7 | Softly boost lateral exit candidates (`+0.15 * psychologyWeight`); keep user's manual selections untouched |
| **`PROTECTIVE_CEILING`** | `>= 0.72` | Cap bleak/lock-in cluster tracks at **`0.50`** of shelf; guarantee **`>= 2` lateral exits** in top-5; freeze auto-MEAM resurfacing | Hard-cap autoplay to **at most 2 consecutive** narrow-lock-in / bleak-vocal tracks before inserting an optional lateral bridge; force `MeamSafetyGate` lock |

#### Defining Non-Coercive Lateral Exit Candidates (Never Forced Cheerful Pop!)
`AntiRuminationFilter` selects lateral exits strictly from **three psychologically gentle categories** (disallowing jarring upbeat pop jumps where `|energy_c - energy_sess| > 0.35` or `bpm_c > bpm_sess + 30`):
1. **Warm Instrumental / Low-Verbal-Load Shelter:** `trackLinguistic.estimatedVerbalLoad <= 0.25` (gives the phonological loop / verbal rumination circuit a quiet breather) with smooth acoustic continuity (`transitionShockPenalty >= -0.35`).
2. **Aesthetic Beauty / Verified Safe Harbor:** User's own `isVerifiedSafeHarbor == true` tracks outside the currently looping artist/track set, with non-bleak valence (`valence == null || valence >= 0.40`) and zero MEAM ambush risk.
3. **Gradual Iso Lateral Step:** Tracks within `energy in [energy_sess - 0.15, energy_sess + 0.20]` (or `valence in [valence_sess + 0.10, valence_sess + 0.30]` when valence exists) that shift out of self-focused repetitive loops toward reflective perspective.

---

## 3. MEAM & Nostalgia Safety Layer

Addresses Janata (mPFC), Krumhansl & Zupnick (reminiscence & parental cascading bumps), Jakubowski & Ghosh (65% involuntary MEAMs), Mehl & Belfi (2025, 20-minute negative affect tail exclusively after MEAMs), Sakka & Saarikallio (2020, 50% negative MEAMs in depression), and the Dual-Process bereavement model.

### 3.1 `MeamClassifier` (Zero-PII Autobiographical Salience)

Computes `meamSalience(track)` $\in [0, 1]$ strictly from on-device history and metadata (never asking birth year or personal trauma history):
- `dormancyScore`: `clamp((daysSinceLastPlay - 30f) / 120f, 0f, 1f)` $\times$ `clamp(lifetimeLiking / 2.5f, 0f, 1f)` (long dormancy + deep prior bond).
- `legacyEraScore`: `1.0f` if `trackAgeYears >= 10` (or matches a legacy release-year cluster in user's top-2 historical decades), `0.5f` if `5..9`, `0.0f` otherwise (captures reminiscence and parental cascading bumps).
- `heritageCueScore`: `UserLinguisticProfile.eveningHeritageShare(trackLinguistic.domain)` (bilingual L1 autobiographical cue from Pillar 1).
- `episodicDepthScore`: `1.0f` if `hookBonus >= 0.45` or prior nighttime `DEEP_RESONANCE` lyrics history exists, else `0.0f`.

$$\text{meamSalience}(t) = \text{clamp}\left(0.40 \cdot \text{dormancy} + 0.25 \cdot \text{legacyEra} + 0.20 \cdot \text{heritageCue} + 0.15 \cdot \text{episodicDepth},\; 0.0,\; 1.0\right)$$
A track with `meamSalience >= 0.55f` (or eligible for `restedRevivalBonus` / `nostalgiaBoost`) is classified as a **High-MEAM Resurfacing Candidate**.

### 3.2 `MeamSafetyGate` (Surgical Gating of `restedRevivalBonus` & `nostalgiaBoost`)

Enforced as a **Safety Invariant** (active even when `psychologyWeight == 0.0f`!) across `FatigueEngine.restedRevivalBonus()`, `OptimalArousalUtility`, `QuickPicksShelf`, and autoplay:

| Guardrail Condition | Exact Predicate | Resurfacing Multiplier | Rationale |
| :--- | :--- | :---: | :--- |
| **1. Absolute Memory Mute** | `MemoryMuteRegistry.isMuted(trackId, albumId)` | **Hard Exclude (`BLOCK`)** | Absolute user agency boundary; overrides all scores |
| **2. Grief / Dual-Process Self-Paced Lock** | Track/cluster flagged `SELF_PACED_ONLY` by `GriefSpaceDetector` | **`0.0f`** (auto-resurfacing blocked; manual play intact) | Respects acute bereavement / *"for me, the music was silent"* |
| **3. Vulnerable Solitary Nocturnal Block** | `acousticSpace == PRIVATE_BUBBLE` AND `localHourOfDay in 22..5` AND `!session.userExplicitlyInitiatedNostalgia` | **`0.0f`** | Prevents late-night involuntary memory ambushes |
| **4. Distress / Rumination Lock** | `ruminationTier != NONE` OR `lastSessionAppraisal < 0.38f` OR `stormCount >= 2` | **`0.0f`** | Protects against Sakka & Saarikallio's 50% negative MEAM rate under low mood |
| **5. Shared Acoustic Space Block** | `acousticSpace in {SHARED_ROOM, VEHICLE}` AND `track.isPrivateOnly` | **`0.0f`** | Prevents public emotional flashback / context collision |
| **6. 20-Minute Post-MEAM Cooldown** | `nowEpochMs - lastAutoMeamEpochMs < 20 * 60_000L` | **`0.0f`** | Honors Mehl & Belfi (2025) 20-min post-MEAM negative affect persistence window |
| **7. Implicit Ambush Quarantine** | Track in `softMemoryQuarantine` (90d TTL after abrupt ambush skip) | **`0.0f`** | Stops repeatedly resurfacing an unmuted painful cue |
| **8. Safe Window (Noon–Evening, Stable)** | None of 1–7 triggered; optimal window `12:00–21:00` or user-initiated `AUTOBIOGRAPHICAL_TIME_TRAVEL` | **`1.0f`** (or `0.5f` morning `06:00–11:00`) | Aligns with Jakubowski & Ghosh (68% positive/natural MEAMs noon–midnight) |

### 3.3 Grief / Dual-Process Pacing (`GriefSpaceDetector`) & Implicit Ambush Detection

- **Implicit Ambush Detection:** When an auto-resurfaced (`AUTOPLAY` or Home-shelf revival, NOT user `SEARCH`) track with `meamSalience >= 0.55f` triggers either:
  - an abrupt early skip (`activePlayedMs < max(6_000L, baseline.skipLatencyP25Ms)`), OR
  - immediate app exit/stop within `15s` after previously having high `lifetimeLiking >= 1.5f`,
  `AffectEngine` does **NOT** poison the artist's taste vector; instead it places `trackId` into `softMemoryQuarantine` (90-day ban on auto-resurfacing), starts the 20-minute post-MEAM cooldown, and populates `Pillar3AffectHooks.recentMeamAmbushTrackId` so Pillar 4 can optionally present a quiet, non-intrusive one-tap *"Hide this memory"* option.
- **Dual-Process Oscillation Detection (`SELF_PACED_ONLY`):**
  If $\ge 2$ tracks from the same historical album or `coPlay` neighborhood experience high-attachment contrast (heavy deliberate replay in one session followed within 14 days by abrupt mid-track stop / ambush skip / explicit `MemoryMute` on a sibling track), tag that specific album/co-play cluster `SELF_PACED_ONLY` for 90 days. The listener retains 100% access via Search/Library whenever they feel ready (Continuing Bonds), while HomeBrain never pushes it uninvited.

### 3.4 Instantaneous, Absolute Memory-Mute Boundary (`MemoryMuteRegistry`)

```kotlin
@Serializable
sealed interface MemoryMuteScope {
    @Serializable data class Track(val trackId: String) : MemoryMuteScope
    @Serializable data class Album(val albumId: String) : MemoryMuteScope
    @Serializable data class TrackWithEpisodicNeighbors(
        val trackId: String,
        val coPlayTrackIds: Set<String> // Capped <= 5 strongest historical co-play edges
    ) : MemoryMuteScope
}

@Serializable
data class MemoryMuteEntry(
    val id: String,
    val scope: MemoryMuteScope,
    val mutedAtEpochMs: Long
)
```

**Four Hard Invariants of `MemoryMuteRegistry`:**
1. **Instantaneous:** Applied synchronously in memory on `AffectEngine.muteMemory(scope, nowEpochMs)` and flushed immediately to `BrainSegments.AFFECT`—takes effect on the very next track transition, shelf render, and autoplay queue build (`< 1 ms`).
2. **Absolute:** Checked as a hard pre-filter mask before `ScoringKernel`, `FatigueEngine.restedRevivalBonus`, `safeHarbors`, `QuickPicksShelf`, and autoplay—cannot be overridden by affinity, recency, search history, or `psychologyWeight == 0.0`.
3. **Artist-Neutral Isolation:** Zero negative signal is emitted to `SignalLogPort`, `TasteReducer`, or `TripartiteGraph`. Muting a breakup track by Artist X leaves Artist X's other albums and genre weights 100% untouched (strictly distinct from *"Dislike Artist"*).
4. **Reversible Only by Explicit User Action:** Never decays via TTL or LRU eviction (if cap `500` is approached, evict only expired `softMemoryQuarantine` entries, never explicit `MemoryMuteEntry` items). Removed solely via `AffectEngine.unmuteMemory(id)`.

---

## 4. Shadow Counterfactual Gate & Kill-Switch Contracts

Protects users from unproven affective weighting via **on-device counterfactual shadow evaluation**, a strict **promotion ladder**, and an **automatic regret watchdog** integrated with `DefaultPolicyReducer` and `AdminDashboardScreen` $\to$ **Brain** tab.

### 4.1 Separation of Safety Invariants vs. Shadow-Gated Scoring

| Category | Active When `psychologyWeight == 0.0`? | Controlled By |
| :--- | :---: | :--- |
| **`isPrivateSession` Hard Stop** | **YES (Always)** | Unconditional invariant |
| **`MemoryMuteRegistry` Absolute Hide** | **YES (Always)** | User agency invariant |
| **`MeamSafetyGate` Ambush Blocks (Rules 1–7)** | **YES (Always)** | `AffectConfig.enableSafetyGuardrails` (default `true`, kill-switchable in Admin) |
| **`AntiRuminationFilter` Protective Ceiling (`>= 0.72`)** | **YES (Shadow-logged by default; configurable)** | `AffectConfig.enableRuminationSafetyCeiling` (default `true`, kill-switchable in Admin) |
| **Affective Ranking Modulation** (`OptimalArousalUtility`, `openingSafeHarborBoost`, trajectory boosts) | **NO (Shadow-evaluated until promoted)** | `AffectConfig.psychologyWeight` (default **`0.0f`**, max **`0.45f`**) |

### 4.2 On-Device `AffectShadowEvaluator` (Zero Cloud, Zero Extra Graph Diffusion)

Whenever `ScoringKernel` ranks candidates (and `isPrivateSession == false`):
1. Live score: $s_{\text{base}}(c)$ (when `psychologyWeight == 0.0f`).
2. Shadow score: $s_{\text{shadow}}(c) = s_{\text{base}}(c) + w_{\text{cand}} \cdot u_{\text{affect}}(c)$ using `w_cand = 0.25f`.
3. Record a compact exposure tuple (`trackId`, `baseRank`, `shadowRank`, `affectDelta`, `wasLateralExit`, `wasMeamSuppressed`, `timestampMs`) in an ephemeral ring buffer (`MAX_SHADOW_EXPOSURES = 128`).
4. When a Pillar 1 disambiguated outcome arrives for `trackId` within `60 min`, update decayed shadow accumulators (ignoring `SOCIAL_MISMATCH`, `VOCAL_ENTRY_SHIELD`, and `OFFLINE_INTERRUPTION`):
   - **Inverse-Rank Weighted Regret (`shadowRegret` vs. `baseRegret`):** Measures rate of `GENUINE_AVERSION` / `WRONG_MOMENT_FAVORITE` / `MeamAmbush` on items ranked in Top-10 by Shadow vs. Base.
   - **Completion & Solace Lift (`shadowPositiveLift`):** Rate of full completions / `OUTRO_IMPATIENCE` / `DEEP_RESONANCE` on Shadow-promoted items (`shadowRank < baseRank`) minus Base-only items.
   - **Lateral Exit Acceptance (`lateralAcceptRate`):** Acceptance vs. immediate skip ratio of non-coercive lateral exits during `ruminationTier >= SOFT_LATERAL_OFFER`.
   - **MEAM Ambush Delta:** Count of ambush skips on un-gated vs. gated tracks (must be `<= base`).

### 4.3 Promotion Ladder & Automatic Regret Watchdog Rollback

- **Shadow-to-Live Promotion Criteria** (checked locally; exposed as readiness status in `AdminDashboardScreen` $\to$ **Brain** tab; never auto-promotes above `maxPsychologyWeight = 0.45f`):
  1. Minimum sample floor: $\ge 40$ eligible non-private, non-quarantined sessions AND $\ge 250$ matched shadow outcomes.
  2. Regret dominance: `shadowRegret <= baseRegret - 0.015f` (strictly fewer mismatches).
  3. Positive lift: `shadowPositiveLift >= +0.02f`.
  4. Safety perfection: `memoryMuteViolations == 0`, `privateSessionLeakViolations == 0`, `nanInvariantTrips == 0`, and `shadowMeamAmbushes <= baseMeamAmbushes`.
  5. Staged promotion steps: `0.00 (SHADOW)` $\to$ `0.15 (CANARY, 14d)` $\to$ `0.30 (STANDARD, 14d)` $\to$ `0.45 (MAX_CAP)`.
- **Automatic Circuit-Breaker Rollback (Integrated with `DefaultPolicyReducer`'s Regret Watchdog):**
  Immediately clamps `effectivePsychologyWeight = 0.0f` and sets `circuitBreakerTripped = true` if **any** occurs:
  1. Rolling 30-outcome live affect regret exceeds shadow-baseline regret by `> +0.04f`.
  2. Two consecutive `OFFERING_LATERAL_PATH` probes trigger skip-storms (`stormCount >= 3`).
  3. Any hard safety invariant tripwire fires (`memoryMuteViolation`, `privateSessionViolation`, `NaN` utility, or affect compute latency `> 12 ms` p95 across 5 consecutive passes).

### 4.4 `AdminDashboardScreen` $\to$ Brain Tab Diagnostics & Pillar 4 Hooks

```kotlin
/** Read-only DTO for AdminDashboardScreen -> Brain tab (zero clinical copy, zero PII). */
data class AffectAdminSnapshot(
    val configuredPsychologyWeight: Float,
    val effectivePsychologyWeight: Float,
    val promotionStage: AffectPromotionStage, // SHADOW_ONLY, CANARY_15, STANDARD_30, MAX_45, CIRCUIT_BROKEN
    val circuitBreakerReason: String?,
    val eligibleSessionsObserved: Int,
    val matchedShadowOutcomes: Int,
    val baseRegretRate: Float,
    val shadowRegretRate: Float,
    val shadowPositiveLift: Float,
    val lateralExitAcceptRate: Float,
    val activeTrajectory: RegulationTrajectory,
    val trajectoryPhase: TrajectoryPhase,
    val ruminationTier: RuminationTier,
    val ruminationRisk: Float,
    val valenceAvailabilityTier: ValenceAvailabilityTier,
    val lastSessionAppraisal: Float,
    val openingSafeHarborActive: Boolean,
    val explicitMemoryMuteCount: Int,
    val softMemoryQuarantineCount: Int,
    val postMeamCooldownRemainingSec: Int,
    val safetyInvariantViolations: Int,
    val p95AffectLatencyMs: Float
)

/** Clean, non-clinical read-only hooks for Pillar 4 Home UI & Queue Flows. */
data class Pillar3AffectHooks(
    val openingSafeHarborActive: Boolean,
    val activeTrajectory: RegulationTrajectory,
    val ruminationTier: RuminationTier,              // Pillar 4 maps to gentle neutral options, NEVER clinical text
    val lateralExitTrackIdsAvailable: Set<String>,   // Verified calm/instrumental/safe-harbor lateral candidates
    val recentMeamAmbushTrackId: String?,            // Enables optional one-tap "Hide this memory" in Pillar 4
    val selfPacedClusterActive: Boolean
)
```

Admin tab controls expose: (1) master kill switch (`enableAffectEngine`), (2) granular toggles (`enableSafetyGuardrails`, `enableRuminationSafetyCeiling`), (3) manual `psychologyWeight` override slider `[0.00..0.45]` for engineering testing, and (4) `resetCircuitBreaker()` / `clearShadowLedger()`.

---

## 5. Edge Cases, Privacy & Test Plan

### 5.1 Edge Cases, `isPrivateSession` Firewall & Migration Strategy

| Edge Case / Failure Mode | Architectural Mitigation |
| :--- | :--- |
| **`isPrivateSession == true` Enforcement** | **Single Entry-Point Firewall (`AffectEngine`):** Every public method (`onSignal`, `evaluateCandidates`, `muteMemory`?, `getHooks`, `flush`) executes `if (isPrivateSession) return NeutralAffectNoOp` as line 1—**before** reading `LikingWantingStore`, mutating `SessionAppraiser`, logging shadow exposures, or writing `BrainSegments.AFFECT`. *(Exception: explicit user `muteMemory` UI click while in private session IS honored so the user can hide a painful track immediately, writing only the `MemoryMuteEntry` without recording any playback signal.)* |
| **Sparse Valence (`RoomLibraryAdapter`: `valence = null`, `energy` conf `0.3`)** | Verified by `ValenceAvailabilityTier.HEURISTIC_ENERGY_ONLY`: zero inferred sadness from slow BPM/ambient; `RuminationLockInDetector` activates Tier B strictly on comprehended vocal (`verbalShare >= 0.65`) nocturnal narrow-cluster lock-in; `GoalPosteriorEngine` relies on Pillar 2's 7-mode simplex + behavioral signals instead of requiring `affectiveConfidence >= 0.6`. |
| **ADHD Single-Track Loop vs. Nocturnal Rumination** | Precondition gate #2/#3 excludes `FOCUS_WALLPAPER` and `m[COGNITIVE_SHIELD] >= 0.45`, and Tier B requires nocturnal solitary vocal lock-in with distress/duration escalation—so an ADHD listener looping an instrumental or energetic track at 14:00 scores `ruminationRisk = 0.0f`. |
| **Healthy Extreme-Metal Anger Release vs. Maladaptive Discharge** | `AROUSAL_RELEASE` holds space undisturbed for the first `>= 10–25 min` (Sharman & Dingle); only prolonged (`>= 35–45 min`) narrow-cluster solitary nocturnal cycling with rising skip turbulence escalates to `SOFT_LATERAL_OFFER`, offering grounded/warm lateral tracks rather than upbeat pop. |
| **Backwards-Compatible `PersistedAffectState` Migration** | All new fields inside `PersistedAffectState` (`schemaVersion = 2`, `trajectoryDirichlet`, `memoryMutes`, `softMemoryQuarantines`, `selfPacedClusters`, `shadowLedger`, `circuitBreakerState`) carry deterministic defaults. Existing v1 `BrainSegments.AFFECT` JSON blobs deserialize cleanly with zero data loss; legacy `liking`/`wanting`/`lifetimeLiking` values carry forward intact. |
| **Storage Bloat on `wasmJs` `localStorage`** | Hard caps inside `PersistedAffectState`: `LikingWantingStore <= 800` tracks (LRU-evict lowest `lifetimeLiking`, preserving `safeHarbors`), `softMemoryQuarantines <= 200`, `selfPacedClusters <= 50`, `shadowLedger` fixed scalar accumulators (`< 1 KiB`). Total serialized `BrainSegments.AFFECT` $\le 38\text{ KiB}$. |

### 5.2 Verification & Test Plan (`commonTest`)

All scenarios run deterministically in `:streamify-home-brain:commonTest` with fake clocks and zero Android/Compose dependencies.

| Test Suite | Scenario Setup | Exact Falsifiable Pass/Fail Assertion |
| :--- | :--- | :--- |
| **`RecalibratedSessionAppraiserTest`** | (a) 8-track session: 6 completed tracks (`r = 0.85`), 1 early skip at track #7 (`r = 0.10`), 1 completion at #8 (`r = 0.80`). (b) 4-track session with 3 `SOCIAL_MISMATCH` skips + 1 completion. (c) 25-min calm session with 0 skips. | (a) Continuous average dominates (`S_appraised >= 0.65`, NOT dragged below `0.38` by a single dip); `openingSafeHarborBoost == false`. (b) `stormCount == 0` (social-mismatch skips excluded). (c) Receives `+0.08` autonomic settling credit. |
| **`AdaptiveRegulationTrajectoryTest`** | User in `EMOTIONAL_SOLACE` (`valence = null`): (1) Plays 3 calm tracks over `12 min`. (2) At `18 min`, controller offers lateral path; user skips probe track. (3) Next 15 min of session. (4) Separate user accepts direct compensatory search pivot. | (1) Stays in `HOLDING_SPACE` (no premature cheerfulness before `15 min`). (2) Transitions to `USER_PREFERS_HOLD`, zero global penalty on skipped probe, `HOLD_SPACE` posterior rises. (3) Zero bridge probes for `>= 20 min`. (4) Transitions immediately to `USER_PIVOTED_COMPENSATORY`. |
| **`SparseValenceNoFalseSadnessTest`** | Local Room library (`valence = null`, `affectiveConfidence = 0.3f`): (a) User plays 12 slow (`68 BPM`, `-16 dB`) instrumental ambient tracks at `23:30` (`FOCUS_WALLPAPER` / `INSTRUMENTAL`). (b) User loops 1 comprehended L1 vocal track 10$\times$ alone at `02:00` (`PRIVATE_BUBBLE`, `EMOTIONAL_SOLACE`, 40 min, skips calm track). | (a) `ruminationRisk == 0.0f`, `ruminationTier == NONE` (zero false sadness hallucination). (b) `ruminationRisk >= 0.72f`, `ruminationTier == PROTECTIVE_CEILING`; `AntiRuminationFilter` guarantees `>= 2` warm instrumental/safe-harbor lateral exits in top-5 and rejects any cheerful upbeat jump (`|energy_c - energy_sess| > 0.35`). |
| **`MeamAmbushAndCooldownTest`** | Dormant high-attachment track $M$ (`daysSinceLastPlay = 95`, `lifetimeLiking = 2.8`, `meamSalience = 0.82`). Evaluate `MeamSafetyGate` + `FatigueEngine.restedRevivalBonus()` across: (a) `01:30 AM` solitary `PRIVATE_BUBBLE` (not user-initiated nostalgia), (b) `15:00` stable afternoon, (c) `10 min` after auto-MEAM track $M_1$ played, (d) immediately after user skips auto-resurfaced $M$ at `4s`. | (a) Multiplier `== 0.0f`, `restedRevivalBonus == 0.0f`. (b) Multiplier `== 1.0f`. (c) Multiplier `== 0.0f` (20-min Mehl/Belfi cooldown enforced). (d) $M$ enters 90d `softMemoryQuarantine` (`0.0f`), artist taste untouched, `recentMeamAmbushTrackId == M`. |
| **`MemoryMuteAbsoluteIsolationTest`** | User calls `muteMemory(Track(T))` on a favorite track $T$ by Artist $A$ (`lifetimeLiking = 4.0`, `safeHarbor = true`). Run `ScoringKernel`, `FatigueEngine.restedRevivalBonus()`, `QuickPicksShelf`, and autoplay with `psychologyWeight == 0.0f` and `0.30f`. | $T$ is hard-excluded from all shelves, `safeHarbors`, `restedRevivalBonus`, and autoplay at **both** weights (`0` violations). Artist $A$'s other tracks (`T2`, `T3`) retain **identical** `TasteSnapshot` and `ScoringKernel` scores ($\Delta == 0.0f$). |
| **`PrivateSessionHardStopTest`** | Enable `isPrivateSession = true`. Replay 15 melancholic/high-MEAM tracks with skip storms and lyrics views; call `evaluateCandidates` and `flush`. Disable `isPrivateSession`. | `BrainSegments.AFFECT` bytes unchanged; `LikingWantingStore`, `SessionAppraiser`, `GoalPosteriorEngine`, and `AffectShadowEvaluator` counters show **zero** delta (`privateSessionLeakViolations == 0`). |
| **`ShadowCounterfactualAndWatchdogTest`** | (a) Run 45 sessions (`psychologyWeight = 0.0f`) where Shadow beats Base (`shadowRegret = 0.12`, `baseRegret = 0.16`, `lift = +0.05`). (b) Promote to `0.15f`, then inject 30 outcomes where live affect regret jumps `+0.06` above baseline. | (a) `promotionStage` reports ready for `CANARY_15`; live ranking during shadow run remained byte-identical to `w = 0.0f`. (b) Regret watchdog trips circuit breaker immediately: `effectivePsychologyWeight == 0.0f`, `circuitBreakerReason != null`. |
| **`PersistedAffectStateV1MigrationGate`** | Deserialize frozen golden JSON of legacy v1 `BrainSegments.AFFECT` (missing v2 fields) and run 10,000-track stress replay. | 0 deserialization exceptions; all legacy `liking`/`wanting`/`lifetimeLiking` preserved; serialized v2 `BrainSegments.AFFECT` $\le 38\text{ KiB}$; p95 shadow + affect overhead `< 2.5 ms` on JVM. |