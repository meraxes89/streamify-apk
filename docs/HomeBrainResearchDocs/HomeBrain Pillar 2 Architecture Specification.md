# Architecture Specification — Pillar 2: Two-Layer Listener Modeling (Archetypes $\times$ Modes) & Predictive Novelty

### Architectural Premise, Root Cause & System Envelope

**Root Cause:** `HomeBrain`'s existing modeling and scoring stack (`SessionContextAnalyzer`, `CircadianProfile`, `ScoringKernel`, `FatigueEngine`, `DefaultPolicyResolver`) encodes four implicit **one-brain-fits-all** assumptions:
1. Situational intent collapses into 4 coarse modes (`focus`, `discovery`, `leanBack`, `surfing`) with uniform novelty and acoustic tolerances (`bpm` $\sigma = 24$, `loudness` $\sigma = 5\text{ dB}$).
2. Unfamiliar tracks face a flat 72-hour impression mute (`>= 4` ignored impressions) and weak partial-listen scoring, burying structurally rich **slow burns** (Deezer 9M-trace study: $\approx 12$-exposure peak) on exposure 1.
3. Repeat plays past `>= 4` in `72h` face uniform `fOverplay` decay (with only a coarse `obsessionProtectedTracks` bypass), conflating **earworm sensitization-to-burnout** (Kapoor/Benson), **ADHD hyperfocus looping**, and **enduring eudaimonic favorites** (Conrad et al., 300–790+ plays).
4. Relevance-maximizing exploitation narrows catalog diversity over time (Anderson et al., 2020: generalist breadth yields $+25\text{ pp}$ retention), yet blindly injecting diversity during fatigued or anxious moments causes uncertainty distress and trust rupture.

**Operating Mode:** **Brownfield Surgical Mode.** Pillar 2 consumes **Pillar 1's** read-only contracts (`InterpretedSignal`, `ContextReadContract`, `PersonalBaselineTracker`, `UtilityScope`, `AcousticSpace`, `TrackLinguisticDescriptor`, `UserLinguisticProfile`) and upgrades `TasteReducer`, `CircadianProfile`, `SessionContextAnalyzer`, `ScoringKernel`, `FatigueEngine`, and `DefaultPolicyResolver` in-place while preserving all Hard Invariants:
- Pure KMP `:streamify-home-brain` (`kotlin.stdlib`, `kotlinx.coroutines.core`, `kotlinx.serialization.json` only).
- Zero modifications to `core/`; zero persisted weights in `SignalLogPort`; 100% on-device with **zero surveys and zero clinical/diagnostic labels**.
- Strictly additive backwards-compatible serialization on `PersistedTasteState` and `HomeBrainConfig`.

#### Canonical Ownership & Quantitative Performance Envelope

| State Artifact | Role | Single Writer / Owner | Serialization & Compute Budget |
| :--- | :--- | :--- | :--- |
| `PersistedTasteState.pillar2State` | Derived materialized view (co-located under `lastSignalCursor`) | `TasteReducer` (session-commit boundary updates only) | $\le 42\text{ KiB}$ JSON (Pillar 1 + Pillar 2 combined $\le 90\text{ KiB}$); safe on `wasmJs` `localStorage` |
| `SituationalModeDistribution` (7-mode simplex) | Ephemeral live session state | `SessionContextAnalyzer` | $< 0.05\text{ ms}$ update per `InterpretedSignal` |
| `SessionPolicyVector` (Trait $\times$ Mode bilinear output) | Ephemeral per-request scoring contract | `DefaultPolicyResolver` | 42 multiply-adds ($< 0.01\text{ ms}$ per scoring pass) |
| `ScoringKernel` + `FatigueEngine` | Pure deterministic candidate ranker | Read-only consumer of `TasteSnapshot` + `Pillar2State` | `LOCAL_READY` ($\le 400$ candidates): **$< 8\text{ ms}$**; `HYDRATED` ($\le 1{,}200$ candidates): **$< 18\text{ ms}$** |

- **What We Are NOT Building (with Upgrade Triggers):**
  - *No genre-to-personality lookup tables* — Cross-cultural replications (Chee et al., 2023) refuted rigid Big Five/autistic-trait genre stereotypes. Traits strictly modulate **behavioral response slopes** (novelty, transition shock, repetition, focus arousal), never fixed genres.
  - *No on-device audio DSP / spectral entropy analyzer* — Predictive complexity $H(t)$ uses zero-DSP graph, acoustic-centroid, structural-duration/LRC, and linguistic proxies. **Upgrade trigger:** if local audio feature extraction (tempo/energy/spectral-flux) becomes available in `composeApp/` for offline files.
  - *No clinical or mood-surveillance labels* — All trait dimensions are neutral behavioral interaction parameters (`arousalDivergence`, `predictabilityNeed`, etc.); emotional rumination & MEAM guardrails remain cleanly deferred to **Pillar 3**, and choice-load UI / trust-repair controls remain deferred to **Pillar 4**.

---

## 1. Trait Tendency & 7-Mode State Models

### 1.1 Enduring Trait Tendency Layer (`TraitTendencyProfile`)

Following Greb et al.'s random-slopes architecture, `HomeBrain` models enduring individual differences not as discrete mutually exclusive "personality buckets," but as a **6-dimensional continuous behavioral tendency vector** $\mathbf{z} \in [0, 1]^6$ with per-dimension observation confidence $\mathbf{c} \in [0, 1]^6$. Any human can score high on multiple dimensions simultaneously (e.g., high *Structural Analyst* + high *Predictability & Anchor Seeker*).

```kotlin
@Serializable
data class TraitDimensionState(
    val observedMean: Float = 0.50f,     // Slow EWMA of session-level behavioral evidence [0f..1f]
    val effectiveSessions: Float = 0.0f  // Decayed session count driving Empirical-Bayes shrinkage
) {
    /** Empirical-Bayes shrunk estimate toward neutral prior 0.50f. */
    fun estimate(priorStrengthKappa: Float): Float =
        (effectiveSessions * observedMean + priorStrengthKappa * 0.50f) /
            (effectiveSessions + priorStrengthKappa)

    /** Confidence weight in [0f..1f], saturating smoothly over ~25-40 sessions. */
    fun confidence(priorStrengthKappa: Float): Float =
        effectiveSessions / (effectiveSessions + priorStrengthKappa)
}

@Serializable
data class TraitTendencyProfile(
    val absorptionDepth: TraitDimensionState = TraitDimensionState(),        // Hyperhedonic Absorber
    val structuralAffinity: TraitDimensionState = TraitDimensionState(),     // Structural Analyst (Systemizer)
    val noveltyAppetite: TraitDimensionState = TraitDimensionState(),        // Novelty-Hungry Explorer (Generalist)
    val predictabilityNeed: TraitDimensionState = TraitDimensionState(),     // Predictability & Anchor Seeker (HIPPEA/High-IU)
    val arousalDivergence: TraitDimensionState = TraitDimensionState(),      // Arousal-Regulating Divergent (ADHD-aligned)
    val functionalUtility: TraitDimensionState = TraitDimensionState()       // Functional Utility / Low-Reward (~10% anhedonia)
)
```

#### Behavioral Evidence Mapping (Zero Surveys, Zero Genre Bias)

Each dimension receives a normalized session observation $y_d \in [0, 1]$ computed strictly from **Pillar 1 disambiguated facts** and graph/session structure at **session-commit boundaries**:

| Trait Dimension | Shrinkage $\kappa_d$ | Observable Behavioral Evidence $y_d$ (Strictly Non-Clinical, Genre-Agnostic) | Primary Functional Role (Slope Governed) |
| :--- | :---: | :--- | :--- |
| **`absorptionDepth`** (*Hyperhedonic Absorber*) | `16.0` | Rate of `LyricsSemanticClass.DEEP_RESONANCE` in `PRIVATE_BUBBLE`, `seekBackCount` to mid-track peaks, uninterrupted private leisure sessions $> 20\text{ min}$, and multi-day `EUDAIMONIC_ANCHOR` durability. | Amplifies eudaimonic durability, protects deep private immersion from generic filler, raises lyrics/anchor weight. |
| **`structuralAffinity`** (*Structural Analyst / Systemizer*) | `18.0` | Album/deep-cut traversal ratio, completion of long/complex tracks ($> 260\text{ s}$ or high $H_{\text{struct}}$), `seekBackCount` on `INSTRUMENTAL`/`SPARSE_VOCAL` tracks, and slow-burn conversion rate. | Extends slow-burn patience window, raises complex-track reward peak $H^*$, accelerates satiation on simplistic hooks. |
| **`noveltyAppetite`** (*Novelty-Hungry Explorer*) | `14.0` | 30-day normalized artist/cluster Shannon entropy in `privateLeisure`, low `discoverySkipTemperature`, high unfamiliar-artist dwell ($> 30\text{ s}$), and multi-week artist turnover rate. | Widens `DISCOVERY` & cross-cluster bridge quotas when rested; speeds up satiation decay on overplayed hooks. |
| **`predictabilityNeed`** (*Predictability & Anchor Seeker*) | `14.0` | Sharp skip asymmetry (`discoverySkipTemperature - familiarSkipTemperature`), empirical skip spike immediately after large $|\Delta\text{bpm}|$ or $|\Delta\text{loudnessDb}|$ transitions, tight `CircadianProfile` centroid variance, and high safe-anchor concentration. | Tightens acoustic transition tolerances ($\sigma_{\text{bpm}}, \sigma_{\text{db}}$), suppresses uninvited discovery under fatigue, preserves complexity while enforcing smoothness. |
| **`arousalDivergence`** (*Arousal-Regulating Divergent*) | `18.0` | Elevated personal tempo/loudness in `FOCUS_WALLPAPER`/`COGNITIVE_SHIELD` relative to calm baseline ($\text{bpm} \ge 115$ or $\text{loudness} \ge -9\text{ dB}$), legitimate single-track hyperfocus looping (`consecutiveSameTrackLoopIndex >= 4`), and bifurcated burst-skip vs. deep-lock sessions. | Shifts focus arousal centroid upward (abandoning "focus = sleepy ambient"), maximizes single-track loop protection. |
| **`functionalUtility`** (*Functional Utility / Low-Reward*) | `20.0` | High ratio of quarantined utility time (`SLEEP` + `FOCUS_WALLPAPER` + `HOUSEHOLD_SHARED`) to active leisure time, low active emotional/curation density (`SAVE`/`DEEP_RESONANCE`/`seekBack` near zero), and passive low-skip acceptance of unobtrusive `AUTOPLAY`. | Lowers novelty/curation friction, favors steady low-effort unobtrusive continuity over dramatic aesthetic swings. |

#### Update, Decay & Stability Invariants
- **Session-Boundary Slow EWMA:** At each committed session (excluding `isPrivateSession` and zero-track exits), if dimension $d$ has valid evidence in that session:
  $$\text{observedMean}'_d = \text{observedMean}_d + \text{clamp}\left(\alpha_{\text{trait}} \cdot (y_d - \text{observedMean}_d),\; -0.04,\; +0.04\right), \quad \alpha_{\text{trait}} = 0.035$$
  $$\text{effectiveSessions}'_d = \min\left(120.0,\; 0.992 \cdot \text{effectiveSessions}_d + 1.0\right)$$
- **Anti-Drift Clamping:** The per-session step cap ($\pm 0.04$) ensures a single anomalous holiday weekend or work crunch cannot hijack enduring trait estimates, while the $0.992$ decay allows genuine multi-month life changes to adapt smoothly.
- **Centered Confidence-Weighted Trait Vector $\mathbf{u} \in [-0.5, +0.5]^6$:**
  $$u_d = c_d \cdot (\hat{z}_d - 0.50)$$
  On Day 1 ($n = 0$), $c_d = 0 \implies \mathbf{u} = \mathbf{0}$, cleanly reducing all trait-by-state slopes to neutral population mode priors.

---

### 1.2 Seven Dynamic Situational Listening Modes (`SituationalModeDistribution`)

`SessionContextAnalyzer` upgrades from 4 coarse modes to a normalized **7-mode probability simplex** $\mathbf{m} \in \Delta^6$ ($\sum_{k=1}^{7} m_k = 1.0$) with adaptive session confidence $c_{\text{sess}} = 1 - e^{-n_{\text{eff}} / 2.5}$.

```kotlin
@Serializable
enum class SituationalMode {
    COGNITIVE_SHIELD,             // 1. Focus & verbal working-memory shielding
    EMOTIONAL_SOLACE,             // 2. Emotional validation, reflection & release
    AROUSAL_ACTIVATION,           // 3. Energizing, rhythmic momentum, workout & task-start
    BANDWIDTH_RECOVERY,           // 4. Decompression, high-fluency comfort & sleep
    AUTOBIOGRAPHICAL_TIME_TRAVEL, // 5. Nostalgia, reminiscence-bump & heritage identity
    ACTIVE_EXPLORATION,           // 6. Rested curiosity, aesthetic immersion & discovery
    SHARED_SOCIAL_HOSTING         // 7. Speakers, living rooms & multi-occupant cars
}

@Serializable
data class SituationalModeDistribution(
    val weights: Map<SituationalMode, Float>, // Always sums to 1.0f
    val dominantMode: SituationalMode,
    val confidence: Float,                    // 1 - exp(-n_eff / 2.5)
    val cognitiveBandwidth: Float             // Derived [0f..1f] budget for Pillar 2 novelty & Pillar 4 UI load
)
```

#### Real-Time Mode Logit Inference (`SessionModeInferencer`)
At each incoming `InterpretedSignal` (and immediately upon `AcousticSpaceChanged` or `SleepTimerStateChanged` via live prior update), compute unnormalized log-scores $\ell_k$ from Pillar 1 facts + session state, convert via temperature-scaled softmax ($\tau = 0.85$), and EMA-smooth ($\beta_{\text{mode}} = 0.35$, snapping faster to $\beta = 0.75$ on `AcousticSpaceChanged` or `SleepTimerStateChanged`):

| Situational Mode | Primary Context & Behavioral Logit Drivers | Key Pillar 1 Inputs Consumed |
| :--- | :--- | :--- |
| **`COGNITIVE_SHIELD`** | `+2.2` if `utilityScope == FOCUS_WALLPAPER` or `preferredVocalShield`; `+1.4` on `SkipSemanticClass.VOCAL_ENTRY_SHIELD`; `+1.1` when rolling `estimatedVerbalLoad < 0.35` during weekday daytime (`08:00–18:00`); `+0.9` on single-track focus loop (`loopIndex >= 3`, 0 lyrics). | `UtilityScope`, `ContextReadContract.preferredVocalShield`, `estimatedVerbalLoad`, `VOCAL_ENTRY_SHIELD` |
| **`EMOTIONAL_SOLACE`** | `+1.4` in `PRIVATE_BUBBLE` with `LyricsSemanticClass.DEEP_RESONANCE` or `seekBackCount >= 1` on existing `EUDAIMONIC_ANCHOR` / bittersweet familiar tracks; `+1.0` after sharp mismatch pivot via deliberate `SEARCH` in evening/night; `+0.8` on sustained low-to-moderate tempo or personally validated intense cathartic anchors (never assuming valence-only). | `PRIVATE_BUBBLE`, `DEEP_RESONANCE`, `eudaimonicImmunity`, `WRONG_MOMENT_FAVORITE` pivot |
| **`AROUSAL_ACTIVATION`** | `+1.5` when session tempo/loudness sits above user's circadian centroid (`bpm > centroid + 14` or `loudnessDb > centroid + 2.2 dB`); `+1.1` on high-tempo rhythmic consistency (`stdBpm < 16`, `meanBpm >= 112`); `+0.8` on morning ramp-up (`06:00–10:00`) or `WORKOUT` utility hint. | `CircadianProfile` delta, `UtilityScope.WORKOUT`, skip of slow intros |
| **`BANDWIDTH_RECOVERY`** | `+2.6` if `sleepTimerActive` or `utilityScope == SLEEP`; `+1.4` on late-night/post-work hours (`21:00–05:00`) paired with high familiar ratio ($\ge 0.80$) and elevated `discoverySkipTemperature`; `+1.0` on uninterrupted $> 20\text{ min}$ safe-anchor listening with zero search browsing. | `UtilityScope.SLEEP`, `sleepTimerActive`, `withinPersonSkipZ` on novel tracks |
| **`AUTOBIOGRAPHICAL_TIME_TRAVEL`** | `+1.6` when deliberate `SEARCH`/library picks target legacy release-era tracks (age $\ge 7\text{ yr}$ or user's historical legacy clusters) during afternoon/evening `PRIVATE_BUBBLE`; `+1.3` when `activeLinguisticCoherence` shifts to user's evening mother-tongue heritage domain (`eveningHeritageShare > 0.55`); `+0.9` on nighttime `DEEP_RESONANCE` + `seekBackCount`. | `activeLinguisticCoherence`, `UserLinguisticProfile.eveningHeritageShare`, `PRIVATE_BUBBLE`, `DEEP_RESONANCE` |
| **`ACTIVE_EXPLORATION`** | `+1.6` on high unfamiliar-artist dwell ($> 30\text{ s}$) and low `discoverySkipTemperature`; `+1.2` on broad exploratory intake (`ALBUM`, `RELATED`, `PLAYLIST`, non-focused browsing) or `LANGUAGE_LEARNING` lyrics; `+0.8` during rested windows (weekends / morning leisure) with active `SAVE`/add-to-playlist events. | `LANGUAGE_LEARNING`, unfamiliar track completions, low `discoverySkipTemperature` |
| **`SHARED_SOCIAL_HOSTING`** | `+3.0` when `AcousticSpace in {SHARED_ROOM, VEHICLE}` (modulated down to `+1.4` on `VEHICLE` if solo commute pattern with zero prior `SOCIAL_MISMATCH` and consistent owner-only history); `+1.5` on `HOUSEHOLD_SHARED` utility cues or `SOCIAL_MISMATCH` skip. | `AcousticSpace`, `UtilityScope.HOUSEHOLD_SHARED`, `SOCIAL_MISMATCH` |

**Legacy 4-Mode Compatibility Projection (`toLegacy4ModeDistribution()`):**
To keep any existing callers or A/B shadow diagnostics backwards-compatible without breaking ABI:
- `focus` $= m_{\text{COGNITIVE\_SHIELD}}$
- `discovery` $= m_{\text{ACTIVE\_EXPLORATION}}$
- `leanBack` $= m_{\text{BANDWIDTH\_RECOVERY}} + 0.65\,m_{\text{SHARED\_SOCIAL\_HOSTING}} + 0.60\,m_{\text{EMOTIONAL\_SOLACE}} + 0.60\,m_{\text{AUTOBIOGRAPHICAL\_TIME\_TRAVEL}}$
- `surfing` $= \text{clamp}(0.50\,m_{\text{AROUSAL\_ACTIVATION}} + 0.40 \cdot \text{skipTurbulence},\; 0,\; 1)$ (then renormalized to sum to `1.0`).

---

### 1.3 Mathematical Trait $\times$ Mode Interaction Matrix (Bilinear Random-Slopes Model)

Directly operationalizing Greb et al.'s trait-by-state random slopes, `DefaultPolicyResolver` computes a 7-parameter **`SessionPolicyVector`** using a deterministic bilinear form over mode probabilities $\mathbf{m} \in \Delta^6$ and centered confidence-weighted traits $\mathbf{u} \in [-0.5, +0.5]^6$:

$$p(\mathbf{m}, \mathbf{u}) = \text{clamp}\left(\sum_{k=1}^{7} m_k \left( \beta^{(p)}_k + \sum_{d=1}^{6} W^{(p)}_{k,d} \, u_d \right),\; p_{\min},\; p_{\max}\right)$$

#### Mode Baselines ($\beta^{(p)}_k$) and Dominant Trait Interaction Slopes ($W^{(p)}_{k,d}$)

| Situational Mode ($k$) | `noveltyBudget` $[0.01, 0.72]$ | `acousticStrictness` $[0.15, 0.96]$ | `crossDomainBreadth` $[0.00, 0.80]$ | `slowBurnQuota` $[0.00, 0.30]$ | Key Non-Zero Trait Interaction Slopes ($W_{k,d}$ applied to $u_d \in [-0.5, +0.5]$) |
| :--- | :---: | :---: | :---: | :---: | :--- |
| **`COGNITIVE_SHIELD`** | `0.10` | `0.78` | `0.05` | `0.00` | `arousalDivergence`: `bpmShift +55`, `loopProtect +0.45`, `novelty +0.18`; `predictabilityNeed`: `strictness +0.35`, `novelty -0.16` |
| **`EMOTIONAL_SOLACE`** | `0.08` | `0.68` | `0.05` | `0.04` | `absorptionDepth`: `strictness +0.25`, `eudaimonicFloor +0.25`; `predictabilityNeed`: `novelty -0.15`, `strictness +0.40` |
| **`AROUSAL_ACTIVATION`** | `0.24` | `0.55` | `0.20` | `0.05` | `arousalDivergence`: `bpmShift +25`, `novelty +0.20`; `noveltyAppetite`: `breadth +0.30`; `functionalUtility`: `novelty -0.18` |
| **`BANDWIDTH_RECOVERY`** | `0.06` | `0.82` | `0.00` | `0.00` | `predictabilityNeed`: `novelty -0.14`, `strictness +0.30`; `noveltyAppetite`: `novelty +0.16`; `absorptionDepth`: `novelty +0.10` |
| **`AUTOBIOGRAPHICAL_TIME_TRAVEL`** | `0.12` | `0.62` | `0.10` | `0.04` | `absorptionDepth`: `heritageWeight +0.30`; `predictabilityNeed`: `novelty -0.18`; `noveltyAppetite`: `adjacentEraBreadth +0.25` |
| **`ACTIVE_EXPLORATION`** | `0.48` | `0.28` | `0.42` | `0.20` | `noveltyAppetite`: `novelty +0.42`, `breadth +0.60`; `structuralAffinity`: `slowBurn +0.22`, `complexityPeak +0.30`; `predictabilityNeed`: `novelty -0.35`, `strictness +0.45`; `functionalUtility`: `novelty -0.30` |
| **`SHARED_SOCIAL_HOSTING`** | `0.18` | `0.60` | `0.15` | `0.00` | `predictabilityNeed`: `novelty -0.20`, `strictness +0.30`; `functionalUtility`: `novelty -0.12` (auto-DJ neutral floor) |

**Derived `cognitiveBandwidth` (Read-Only Seam for Pillar 4 Home UI Choice Load):**
$$\text{cognitiveBandwidth} = \text{clamp}\left(0.15 + 0.75\,m_{\text{ACTIVE\_EXPLORATION}} + 0.30\,m_{\text{AROUSAL\_ACTIVATION}} - 0.55\,m_{\text{BANDWIDTH\_RECOVERY}} - 0.35\,m_{\text{COGNITIVE\_SHIELD}} - 0.25\,u_{\text{predictability}} + 0.20\,u_{\text{novelty}},\; 0.05,\; 1.00\right)$$

---

## 2. Predictive Novelty & Slow-Burn Lifecycle

Grounds `HomeBrain` in **Predictive Coding of Music (PCM)** (Vuust, Friston, & Kringelbach, 2022), **ITPRA** (Huron), **Wundt Inverted-U** preference curves (Chmiel & Schubert, 2017; Gold et al., 2019; Mas-Herrero & Marco-Pallarés, 2025), and the **Deezer 9M-trace slow-burn exposure curve** ($\approx 12$-exposure click-in).

### 2.1 Zero-DSP Predictive Complexity Proxy $H(t)$

Without audio DSP or neural embeddings in `commonMain`, `ScoringKernel` computes each candidate's **prior predictive complexity / disfluency** $H(t) \in [0, 1]$ for *this* listener from four $O(1)$ structural signals:
1. **Graph Novelty ($d_{\text{graph}}$):** $1 - \text{clamp}(\text{tripartiteDiffusionScore}(t),\; 0,\; 1)$ (measures distance from the user's familiar `User` $\leftrightarrow$ `Track` $\leftrightarrow$ `Artist` $\leftrightarrow$ `Genre` neighborhood).
2. **Acoustic Divergence ($d_{\text{acoustic}}$):** Normalized distance of `(bpm, loudnessDb)` from the user's `CircadianProfile` + `ModeAcousticCentroids` (mask-omitted if audio features are `null`).
3. **Structural Complexity Proxy ($d_{\text{struct}}$):** Combines normalized duration depth (`clamp((durationSec - 170) / 180, 0, 1)`), extended intro/non-formulaic structure (`firstLyricCueMs > 25_000L` or `SPARSE_VOCAL`/`INSTRUMENTAL`), and non-top-hit album-cut status when available.
4. **Linguistic Distance ($d_{\text{lang}}$):** $1 - \text{comprehensionScore}_u(\text{domain}(t))$ (zeroed for `INSTRUMENTAL` or during `COGNITIVE_SHIELD`).

$$H(t) = \frac{\sum_{j \in \text{available}} w_j \, d_j}{\sum_{j \in \text{available}} w_j}, \quad (w_{\text{graph}}=0.40,\; w_{\text{acoustic}}=0.25,\; w_{\text{struct}}=0.20,\; w_{\text{lang}}=0.15)$$

### 2.2 Per-Track Exposure Lifecycle State Machine (`TrackLifecycleLedger`)

Stored inside `pillar2State` as a bounded LRU map (`MAX_LEDGER_TRACKS = 600`, $\approx 24\text{ KiB}$ JSON):

```kotlin
@Serializable
enum class ExposureLifecycleState {
    UNSEEN,
    SLOW_BURN_INCUBATING, // Complex novel candidate receiving spaced exploratory re-introductions
    ACTIVE_ASCENDING,     // Climbing the inverted-U toward familiarity peak
    SENSITIZATION_BURST,  // High-velocity repeat burst (tight inter-play gaps)
    SATIATING_EARWORM,    // Post-burst widening inter-play gaps / satiation burnout (Kapoor/Benson)
    EUDAIMONIC_ANCHOR,    // Multi-day voluntary enduring favorite (Conrad et al.)
    RESTED_REVIVAL,       // 30-180d unplayed former favorite ready for gentle re-entry
    REJECTED_AVERSION     // Explicit early GENUINE_AVERSION; excluded from incubation
}

@Serializable
data class TrackLifecycleEntry(
    val trackId: String,
    val state: ExposureLifecycleState,
    val exposureCount: Int = 0,
    val distinctActiveDays: Int = 0,
    val lastActiveDayEpoch: Int = 0,          // floor(epochMs / 86_400_000L)
    val lastExposureEpochMs: Long = 0L,
    val lastReintroImpressionEpochMs: Long = 0L,
    val exploratoryIgnoredImpressions: Int = 0,
    val maxPartialDwellRatio: Float = 0.0f,   // Tracks rising fluency across slow-burn listens
    val complexityProxy: Float = 0.50f,
    val hasEudaimonicMarkers: Boolean = false // DEEP_RESONANCE, seekBack, or high voluntary agency
)
```

#### Lifecycle State Transitions

```text
[UNSEEN]
  |--(early GENUINE_AVERSION < baseline.p25)--------------> [REJECTED_AVERSION] (90d block)
  |--(tentative listen >= max(25s, p55) & H(t) >= 0.50)---> [SLOW_BURN_INCUBATING]
  |--(full completion / SAVE / OUTRO_IMPATIENCE)----------> [ACTIVE_ASCENDING]

[SLOW_BURN_INCUBATING]
  |--(full completion / SAVE / DEEP_RESONANCE)------------> [ACTIVE_ASCENDING] (+0.35 click-in bonus)
  |--(fast GENUINE_AVERSION OR > maxIncubationExposures)--> [REJECTED_AVERSION]

[ACTIVE_ASCENDING]
  |--(plays72h >= 5 & minGap <= 6h)-----------------------> [SENSITIZATION_BURST]
  |--(distinctDays >= 4 & span >= 14d & voluntary >= 0.6)-> [EUDAIMONIC_ANCHOR]
  |--(unplayed 30..180d & slowAffinity >= 0.45)-----------> [RESTED_REVIVAL]

[SENSITIZATION_BURST]
  |--(gapExpansion >= 2.2x OR chorus/mid skip OR SATIATION_DECAY)--> [SATIATING_EARWORM]
  |--(sustained multi-day voluntary + eudaimonic markers)----------> [EUDAIMONIC_ANCHOR]
```

### 2.3 Slow-Burn Patience Protocol (Replacing Blunt 72h Impression Mute)

1. **Admission Criteria (`SLOW_BURN_INCUBATING`):**
   - Requires `complexityProxy H(t) >= 0.50` (or unfamiliar artist) AND non-aversive tentative engagement: either `activePlayedMs >= max(25_000L, baseline.skipLatencyP55Ms)` without a fast `GENUINE_AVERSION` skip, OR an interrupted exploratory listen (`OFFLINE_INTERRUPTION` / `WRONG_MOMENT_FAVORITE`).
2. **Spaced Re-Introduction Schedule (Preventing Both Spamming and Burying):**
   - Minimum spacing between re-introduction impressions scales geometrically with `exposureCount` $e$:
     $$\text{minSpacingHours}(e) = \min\left(168,\; 48 \cdot 1.6^{(e - 1)}\right) \quad (\approx 48\text{h} \to 77\text{h} \to 123\text{h} \to 168\text{h})$$
   - **Strict Mode Gate:** `SLOW_BURN_INCUBATING` candidates are eligible for re-introduction **only** when `m[ACTIVE_EXPLORATION] >= 0.30` AND `noveltyBudget >= 0.25`. They are **never** injected into `BANDWIDTH_RECOVERY`, `COGNITIVE_SHIELD`, or high-`predictabilityNeed` depleted sessions.
   - **Trait-Scaled Patience Ceiling:**
     $$\text{maxIncubationExposures} = \text{round}\left(6 + 4\,u_{\text{structural}} - 3\,u_{\text{novelty}}\right) \in [4,\; 10]$$
     *(High `structuralAffinity` / lower Openness satiation gets up to 10 spaced exposures mirroring Deezer's $\approx 12$-exposure click-in; fast-satiating explorers graduate or retire faster.)*
3. **Fixing `FatigueEngine` Impression Mute for Slow Burns:**
   - Passive scroll-past impressions of a `SLOW_BURN_INCUBATING` track during *non-exploratory* sessions do **not** increment `exploratoryIgnoredImpressions`.
   - Only spaced impressions during `ACTIVE_EXPLORATION` count, with a patience ceiling of `6` spaced ignores across `21d` (instead of `4` in `72h`) before retiring the track.

### 2.4 Personalized Wundt Inverted-U Fluency Score (`ScoringKernel`)

For every candidate $t$ with effective exposure count $e$, subjective complexity decays as the listener's predictive model internalizes the track:
$$H_{\text{eff}}(t, e) = H(t) \cdot \exp\left(-\lambda_{\text{learn}} \cdot e\right), \quad \lambda_{\text{learn}} = 0.24 + 0.12\,u_{\text{novelty}} - 0.08\,u_{\text{structural}} \in [0.16,\; 0.34]$$

The session's target complexity sweet spot $H^* \in [0.05, 0.78]$ tracks `noveltyBudget` and `structuralAffinity`:
$$H^*(\mathbf{m}, \mathbf{u}) = \text{clamp}\left(0.08 + 0.85 \cdot \text{noveltyBudget}(\mathbf{m}, \mathbf{u}) + 0.22\,u_{\text{structural}} \cdot m_{\text{ACTIVE\_EXPLORATION}},\; 0.05,\; 0.78\right)$$

Score via an **asymmetric inverted-U Gaussian** (penalizing *over-complexity* more steeply than slight familiarity when depleted):
$$\sigma_{\text{under}} = 0.30, \qquad \sigma_{\text{over}} = 0.30 - 0.16 \cdot (1 - \text{cognitiveBandwidth}) \in [0.14,\; 0.30]$$
$$\text{predictiveFluencyFit}(t) = \exp\left(-\frac{(H_{\text{eff}}(t, e) - H^*)^2}{2\,\sigma_{\text{dir}}^2}\right), \quad \sigma_{\text{dir}} = \begin{cases} \sigma_{\text{over}} & H_{\text{eff}} > H^* \\ \sigma_{\text{under}} & H_{\text{eff}} \le H^* \end{cases}$$

---

## 3. Arousal, Acoustic Continuity & Anti-Filter-Bubble Scoring

### 3.1 `FatigueEngine` Upgrade: Earworm Burnout vs. Eudaimonic Anchor vs. Hyperfocus Loop

Replaces uniform `fOverplay` (`>= 4` plays in `72h`) and flat `obsessionProtectedTracks` with a three-path lifecycle discriminator:

#### A. Earworm Burnout Detection (`RepeatGapTracker`, capped at 80 active repeat tracks, $\approx 6\text{ KiB}$)
For any track reaching $\ge 3$ plays in `72h` (or $\ge 5$ plays in `14d`), store its last 6 inter-play gaps in hours (`gapHours: FloatArray(6)`):
- Compute **Kapoor/Benson Gap Expansion Ratio**:
  $$R_{\text{gap}} = \frac{\text{median}(g_{n}, g_{n-1})}{\max(0.25,\; \text{median}(g_{n-2}, g_{n-3}, g_{n-4}))}$$
- Transition to **`SATIATING_EARWORM`** when a tight sensitization burst (`minGap <= 6h` AND `plays72h >= 5`) is followed by **any** burnout onset signal:
  1. Expanding gaps: $R_{\text{gap}} \ge 2.2$, **OR**
  2. Mid-track/chorus skip after heavy burst (`recentBurstCount72h >= 6`), **OR**
  3. Pillar 1 `LyricsSemanticClass.SATIATION_DECAY` or `BOREDOM_GLANCE`, **OR**
  4. Fast-satiator threshold: `u_novelty > 0.15` AND `!hasEudaimonicMarkers` AND `distinctActiveDays <= 3` AND `plays72h >= 10`.
- **Fatigue Action:** Steeply depress `fOverplay = 0.08f` and apply an extended burnout recovery cooldown (`7d`–`14d`), overriding large 30-day cumulative play counts so burned-out earworms stop haunting the Home screen.

#### B. Eudaimonic Durability (`EUDAIMONIC_ANCHOR` — Conrad et al., 2019)
- **Criteria:** `distinctActiveDays >= 4` spanning $\ge 14\text{ days}$, voluntary agency ratio $\ge 0.60$, `hasEudaimonicMarkers == true` (Pillar 1 `DEEP_RESONANCE`, `seekBackCount`, or `eudaimonicImmunity`), and recent skip rate $< 0.15$.
- **Fatigue Action:** Never collapse `fOverplay` below `0.65f`; shorten `fEcho` track cooldown from `6h` to `2h` during `EMOTIONAL_SOLACE`, `AUTOBIOGRAPHICAL_TIME_TRAVEL`, and `BANDWIDTH_RECOVERY`.

#### C. Neurodivergent Single-Track Hyperfocus Loop Protection
- Upgrades `obsessionProtectedTracks` into **`ActiveLoopProtection`**:
  - Active when `consecutiveSameTrackLoopIndex >= 2` (or $\ge 3$ deliberate plays in `24h`) with zero `GENUINE_AVERSION` skips AND (`m[COGNITIVE_SHIELD] >= 0.30` OR `u[arousalDivergence] > 0.05` OR `u[predictabilityNeed] > 0.05`).
  - **In-Session Effect:** Bypasses `fEcho` and `fOverplay` **strictly inside the active session / utility scope**—never interrupting legitimate single-track looping with forced novelty.
  - **Clean Exit:** The moment the user manually switches to a different track after a loop of $\ge 5$ plays, deactivate `ActiveLoopProtection` and apply a `24h` cooldown in `privateLeisure` shelves (while Pillar 1 already prevented excess loop plays from inflating global `privateLeisure` weights).

### 3.2 `CircadianProfile` Upgrade: Mode-Conditioned Arousal Centroids

Retains existing `(DayType, CircadianBucket)` centroids (`K = 3`) and adds an additive **`ModeAcousticCentroids`** table (`Map<SituationalMode, AcousticCentroid>`, 7 entries, $\approx 0.5\text{ KiB}$):

```kotlin
@Serializable
data class ModeAcousticCentroid(
    val meanBpm: Float,
    val stdBpm: Float,
    val meanLoudnessDb: Float,
    val stdLoudnessDb: Float,
    val meanVerbalLoad: Float,
    val effectiveN: Float = 0.0f
)
```

- **Why This Solves ADHD Focus & Energetic Relaxation:**
  - `ScoringKernel` computes its target acoustic centroid for the active session by blending the circadian centroid with the **learned** `modeCentroids[dominantMode]` (weighted by Empirical-Bayes confidence $n_{\text{mode}} / (n_{\text{mode}} + 10)$).
  - For an ADHD-aligned listener who reliably completes `132 BPM` rhythmic instrumentals during `COGNITIVE_SHIELD`, `modeCentroids[COGNITIVE_SHIELD]` converges directly to `~132 BPM` + `meanVerbalLoad ~ 0.12` (further reinforced by the `arousalDivergence` trait slope during cold start)—completely retiring the neurotypical *"focus = sleepy ambient"* assumption.
  - Likewise, listeners who unwind to familiar upbeat pop learn a higher-BPM `modeCentroids[BANDWIDTH_RECOVERY]` without manual tuning.

### 3.3 Sensory Continuity & Transition Shock Penalty (`ScoringKernel` — HIPPEA / ASD / High-IU)

Honoring Van de Cruys et al. (HIPPEA) and Lisøy et al. (2022)—where sensory-sensitive/autistic listeners require **smooth acoustic transitions without simplified melodies**—`ScoringKernel` upgrades `acousticFit` and introduces **Feature #23 (`transitionShockPenalty`)**:

1. **Dynamic Gaussian Widths (Replacing Fixed $\sigma_{\text{bpm}} = 24, \sigma_{\text{db}} = 5$):**
   $$\sigma_{\text{bpm}} = 24.0 \cdot \left(1.25 - 0.80 \cdot \text{acousticStrictness}\right) \in [10.8,\; 30.0]$$
   $$\sigma_{\text{db}} = 5.0 \cdot \left(1.25 - 0.80 \cdot \text{acousticStrictness}\right) \in [2.25,\; 6.25]$$

2. **Sequential Transition Shock Against Active Track $t_{\text{prev}}$:**
   $$\Delta_{\text{shock}}(t_{\text{prev}}, c) = \sqrt{ \left(\frac{\text{bpm}_c - \text{bpm}_{\text{prev}}}{\sigma_{\text{bpm}}}\right)^2 + 1.4 \left(\frac{\text{db}_c - \text{db}_{\text{prev}}}{\sigma_{\text{db}}}\right)^2 + 0.8 \left(\text{verbalLoad}_c - \text{verbalLoad}_{\text{prev}}\right)^2 }$$
   $$f_{\text{shock}}(c) = -\text{acousticStrictness} \cdot \max\left(0.0,\; \Delta_{\text{shock}}(t_{\text{prev}}, c) - 1.15\right)^{1.5}$$
   - Loudness jumps carry a $1.4\times$ multiplier to prevent sub-150ms ITPRA defensive startle; verbal-load jumps carry $0.8\times$ to prevent sudden native vocals breaking an instrumental shield.
   - **Melodic Complexity Preservation Invariant:** $f_{\text{shock}}$ inspects *only* acoustic/sensory deltas (`bpm`, `loudnessDb`, `verbalLoad`), **never** penalizing $d_{\text{struct}}$—so intricate classical, soundtrack, or progressive tracks score full marks whenever acoustically smooth.

### 3.4 Anti-Filter-Bubble Diversity (`DefaultPolicyResolver` & `ScoringKernel`)

Addresses Anderson et al.'s (WWW 2020) finding that algorithmic narrowing drives churn while generalist breadth boosts retention by up to $+25\text{ pp}$—strictly gated by cognitive bandwidth so depleted listeners are never ambushed:

1. **On-Device Diversity Health (`DiversityHealthState`, $\approx 2\text{ KiB}$):**
   - Tracks 30-day rolling normalized artist/genre-cluster Shannon entropy separately for **organic** intake (`SEARCH`/`LIBRARY`/`ALBUM`) vs. **algorithmic** intake (`AUTOPLAY`/`HOME_SHELF`):
     $$\text{filterBubbleGap} = \max\left(0.0,\; H_{\text{organic,30d}} - H_{\text{algorithmic,30d}}\right) \in [0,\; 1]$$
   - Tracks a compact 14-day exposure histogram over the user's top 32 genre/era clusters (`underrepresentedClusterScore(c)`) to identify stale filter-bubble dominance.

2. **Bandwidth-Gated Breadth Expansion (`DefaultPolicyResolver`):**
   - **Depleted / Safety Gate (`cognitiveBandwidth < 0.35` OR `m[BANDWIDTH_RECOVERY] >= 0.45`):**
     - `effectiveBreadth = 0.0f`; `FAMILIAR` ratio $\ge 0.72$; `mmrLambda` tightened to `[0.84, 0.92]` (high fluency/relevance, zero forced novelty).
   - **Replenished / Exploratory Gate (`cognitiveBandwidth >= 0.55`):**
     - `effectiveBreadth = clamp(crossDomainBreadth(m, u) + 0.35f * filterBubbleGap, 0f, 0.85f)`.
     - Activates **Feature #24 (`crossClusterBridgeBonus`)** in `ScoringKernel`: rewards candidates in underrepresented 14-day genre/era clusters that maintain a valid 2-to-4-step bridge in `TripartiteGraph` (`Artist <-> RelatedArtist` or `Track <-> Track` co-play) to the user's `slowAffinity` graph—delivering culturally adjacent breadth rather than random noise.
     - Modulates `SlotPool` ratios and MMR:
       - `DISCOVERY` expands up to `0.55` (partitioned into `EXPLOIT_ADJACENT`, `SLOW_BURN_REINTRO` via `slowBurnQuota`, and `CROSS_CLUSTER_BRIDGE` via `effectiveBreadth`).
       - `mmrLambda` drops into `[0.45, 0.65]` and `maxPerArtist = 1` across discovery pools.

3. **Pillar 1 Read-Contract Hard Enforcement (Pre-Scoring Mask):**
   Before ranking, `ScoringKernel` enforces Pillar 1's `ContextReadContract`:
   - Hard-excludes `blockedTrackIdsForSpace` and `privateOnly` tracks when `activeSpace in {SHARED_ROOM, VEHICLE}`.
   - Applies heavy penalty (`-2.5f`) to tracks with `estimatedVerbalLoad >= 0.60` when `preferredVocalShield == true`.
   - Applies `+0.18f` coherence boost to tracks matching `activeLinguisticCoherence` during `AUTOBIOGRAPHICAL_TIME_TRAVEL` and `EMOTIONAL_SOLACE`.

### 3.5 Summary of `ScoringKernel` Feature Extensions (22 $\to$ 26 Features)

| Feature Slot | Feature Name | Active Modes / Gating | Range |
| :---: | :--- | :--- | :---: |
| `#1..#22` | Existing features (`affinity`, `acousticFit` with dynamic $\sigma$, `restedRevival`, etc.) | All modes (with `familiarSaturation` lifted for `EUDAIMONIC_ANCHOR`) | Existing calibrated ranges |
| **`#23`** | `transitionShockPenalty` | Scaled by `acousticStrictness(m, u)` against active track $t_{\text{prev}}$ | `[-2.0f, 0.0f]` |
| **`#24`** | `predictiveFluencyFit` | Personalized Wundt inverted-U match against $H^*(\mathbf{m}, \mathbf{u})$ | `[0.0f, +1.0f]` |
| **`#25`** | `slowBurnReintroBoost` | Strictly gated to `SLOW_BURN_INCUBATING` past `minSpacingHours` when `m[ACTIVE_EXPLORATION] >= 0.30` | `[0.0f, +0.65f]` |
| **`#26`** | `crossClusterBridgeBonus` | Strictly gated to `cognitiveBandwidth >= 0.55` $\times$ `effectiveBreadth` $\times$ 2-4 hop graph bridge | `[0.0f, +0.55f]` |

### 3.6 Clean Pillar 2 $\to$ Pillars 3 & 4 Read-Only Seams

```kotlin
data class Pillar2DecisionContext(
    val traitProfile: TraitTendencyProfile,
    val modeDistribution: SituationalModeDistribution, // Includes cognitiveBandwidth for Pillar 4 choice-load UI
    val policyVector: SessionPolicyVector,
    val activeLoopTrackId: String?,                    // Prevents Pillar 4/autoplay from interrupting hyperfocus
    val satiatingTrackIds: Set<String>,                // Allows Pillar 4 gentle micro-control / refresh
    val eudaimonicAnchorIds: Set<String>,              // Read by Pillar 3 to separate solace vs. rumination
    val filterBubbleGap: Float                         // Read by Pillar 4 for transparent breadth cues
)
```

---

## 4. Edge Cases, Performance & Backwards Compatibility

### 4.1 Edge Cases & Adversarial Failure-Mode Mitigations

| Edge Case / Failure Mode | Failure Trace if Unhandled | Architectural Mitigation |
| :--- | :--- | :--- |
| **Day-1 Cold Start (0 Signals)** | Traits default to extreme values or NaN; 7-mode softmax outputs uniform noise on track #1. | `TraitDimensionState` shrinks toward `0.50f` with $c_d = 0 \implies \mathbf{u} = \mathbf{0}$ (pure mode baselines). `SessionModeInferencer` seeds weak contextual priors from Pillar 1 (`AcousticSpace`, `localHourOfDay`, `sleepTimerActive`, `preferredVocalShield`) so track #1 in a car starts in `SHARED_SOCIAL_HOSTING`. |
| **Sparse Audio Metadata (`bpm == null`, `loudnessDb == null`, `releaseYear == null`)** | Missing BPM/loudness on YouTube Music or local MP3s causes `NaN` in `transitionShockPenalty`, or falsely scores as "zero shock" in strict sensory modes. | Mask-renormalize `H(t)` over available components. In `transitionShockPenalty`, if `acousticStrictness >= 0.75` and an *unfamiliar* candidate lacks both `bpm` and `loudnessDb`, apply a conservative uncertainty discount (`-0.25 * acousticStrictness`); known familiar anchors bypass missing-feature discounts. |
| **Multi-Archetype Overlap (e.g., AuDHD: High `arousalDivergence` + High `predictabilityNeed`)** | Mutually exclusive buckets force a false choice between ADHD stimulation and ASD smoothness. | Continuous vector $\mathbf{u} \in [-0.5, +0.5]^6$ composes linearly: the listener simultaneously gets **higher learned focus BPM** (via `arousalDivergence`) AND **strict transition continuity** (via `predictabilityNeed`)—smooth, steady, high-groove instrumentals without jarring dynamic jumps! |
| **Slow-Burn Ledger Bloat** | Heavy explorers audition thousands of unfamiliar tracks, blowing up `wasmJs` `localStorage`. | Hard cap `MAX_LEDGER_TRACKS = 600` with priority LRU eviction (evict `REJECTED_AVERSION` and stale `SLOW_BURN_INCUBATING` $> 45\text{ d}$ first; protect `EUDAIMONIC_ANCHOR` entries). Hard cap `RepeatGapTracker` at `80` tracks. |
| **False `SATIATING_EARWORM` on Seasonal/Weekend Favorites** | User plays a favorite 5 times on Saturday, then plays it again next Saturday (`7d` gap looks like "gap expansion"). | Gap expansion ratio $R_{\text{gap}} \ge 2.2$ triggers `SATIATING_EARWORM` **only** when `minGap <= 6h` AND `plays72h >= 5` (active burst) AND `distinctActiveDays <= 3` without `EUDAIMONIC_ANCHOR` status (or paired with an explicit mid-track skip / `SATIATION_DECAY`). |
| **Trait Feedback Loop (Self-Fulfilling Prophecy)** | High `predictabilityNeed` shrinks `noveltyBudget` to `0.01`, so user never sees novel tracks and `predictabilityNeed` locks at `1.0` forever. | Trait updates for `noveltyAppetite` and `predictabilityNeed` only update on sessions containing **explicit opportunity** (e.g., $\ge 1$ unfamiliar exposure or organic `SEARCH` action), and `effectiveSessions` decays gently ($0.992$/session) while `ACTIVE_EXPLORATION` retains a `0.08` floor for high-agency browsing. |

### 4.2 Compute Budget on `LOCAL_READY` and `HYDRATED`

- **`LOCAL_READY` ($\le 400$ candidates, target $< 8\text{ ms}$ on mid-tier Android/WasmJS):**
  1. Compute `SessionPolicyVector` once per call ($< 0.01\text{ ms}$).
  2. Single $O(C)$ allocation-free scoring pass over candidates using primitive locals + $O(1)$ `HashMap` lookups into `TrackLifecycleLedger` and `RepeatGapTracker` ($\approx 2.5\text{ ms}$).
  3. Top-$M$ pre-filter (`M = 120`) before MMR reranking for `K <= 30` slots ($\approx 1.5\text{ ms}$). Total $\approx 4\text{ ms}$.
- **`HYDRATED` ($\le 1{,}200$ candidates, target $< 18\text{ ms}$):**
  1. Reuse cached `TripartiteGraph` 5-step diffusion vector (invalidated strictly on `TasteSnapshot` cursor advance, never recomputed per-score).
  2. $O(C)$ scoring pass ($\approx 7\text{ ms}$) + Top-$M$ (`M = 180`) MMR rerank ($\approx 2.5\text{ ms}$). Total $\approx 10\text{ ms}$.

### 4.3 Backwards-Compatible Migration & Rollback Strategy

1. **Additive Serialization (`PersistedTasteState` & `HomeBrainConfig`):**
   - Add `val pillar2State: Pillar2PersistedState? = null` to `PersistedTasteState`. Legacy snapshots deserialize seamlessly with `null` and trigger a one-time idempotent backfill over the last `<= 3_000` signals (piggybacking on Pillar 1's boot replay in $< 25\text{ ms}$).
   - Add `val pillar2: Pillar2Config = Pillar2Config()` to `HomeBrainConfig` with independent feature kill switches:
     - `enableTraitModulation: Boolean`
     - `enableSevenModes: Boolean`
     - `enableSlowBurnPatience: Boolean`
     - `enableAcousticContinuity: Boolean`
     - `enableEarwormBurnoutSplit: Boolean`
     - `enableAntiFilterBubble: Boolean`
2. **Two-Way Door Rollback:** Because `SignalLogPort` stores only immutable facts, flipping any `Pillar2Config` flag to `false` immediately reverts scoring/policy behavior on the next tick with zero schema migration or user history loss.
3. **Day-2 Diagnostics:** Extend `DefaultHomeBrain.dumpDiagnostics()` with a compact `Pillar2DiagnosticSnapshot` (6 trait estimates + confidences, 7 mode probabilities, `cognitiveBandwidth`, `SessionPolicyVector`, ledger state counts, `filterBubbleGap`, and scoring latency ms).

---

## 5. Verification & Test Plan (`commonTest`)

All tests execute deterministically in `:streamify-home-brain:commonTest` using synthetic `InterpretedSignal` streams and fake clocks—zero platform/UI dependencies.

### 5.1 Core Divergent Trait $\times$ Mode & Predictive Novelty Test Matrix

| Test Suite | Scenario Setup | Exact Falsifiable Pass/Fail Assertion |
| :--- | :--- | :--- |
| **`SameTriggerOppositeBrainsTest`** | Identical trigger: `21:00` depleted session (`BANDWIDTH_RECOVERY` prior), unfamiliar artist candidate $U$ enters scoring pool. Run across 3 trained profiles: (A) `Predictability & Anchor Seeker` ($u_4=+0.4$), (B) `Novelty-Hungry Explorer` ($u_3=+0.4$), (C) `Functional Utility` ($u_6=+0.4$). | `policy(A).noveltyBudget <= 0.03f` and $U$ is excluded from top-10; `policy(B).noveltyBudget >= 0.14f` and $U$ scores significantly higher; `policy(C)` suppresses discovery friction while scoring unobtrusive familiar continuity highest. |
| **`SevenModeAndLegacyProjectionTest`** | Replay 7 distinct canonical session fixtures (focus shield, private solace, high-BPM activation, sleep timer recovery, evening heritage nostalgia, weekend exploration, speaker hosting). | Each fixture yields `dominantMode == expectedMode` with probability $\ge 0.55f$; `weights.values.sum()` within $1.0 \pm 10^{-5}$; `toLegacy4ModeDistribution()` produces valid non-negative simplex summing to `1.0`. |
| **`SlowBurnPatienceLifecycleTest`** | Complex novel track $S$ ($H(S)=0.72$): (1) User listens `42s` then exits (`OFFLINE_INTERRUPTION`). (2) `S` gets 4 passive scroll impressions during `BANDWIDTH_RECOVERY`. (3) User enters `ACTIVE_EXPLORATION` at `+24h` vs. `+52h`. (4) At `+52h`, user completes $S$. Parallel control track $R$ receives a `3s` `GENUINE_AVERSION` skip. | (1) $S$ enters `SLOW_BURN_INCUBATING`. (2) 4 non-exploratory impressions do **not** mute $S$. (3) $S$ gets `0.0f` reintro boost at `+24h` (spacing gate), positive boost at `+52h`. (4) Completion promotes $S$ to `ACTIVE_ASCENDING`. Control $R$ enters `REJECTED_AVERSION` immediately (`0.0f` boost). |
| **`AdhdArousalAndLoopProtectionTest`** | ADHD-aligned user completes 25 weekday focus sessions with `134 BPM` instrumentals, then enters a 12-play single-track loop in `COGNITIVE_SHIELD`, and later manually switches tracks to leisure. | `arousalDivergence` estimate $> 0.65$; `modeCentroids[COGNITIVE_SHIELD].meanBpm in 125f..140f` (scores `132 BPM` instrumental strictly above `70 BPM` ambient!). During plays 1..12, `FatigueEngine` returns `1.0f` (loop unbroken). After manual switch, loop track gets `24h` leisure cooldown. |
| **`SensoryContinuityVsComplexityTest`** | High-`predictabilityNeed` user ($u_4=+0.4$) currently listening to a smooth `92 BPM`, `-14 dB` intricate classical piece. Score Candidate X (`138 BPM`, `-6 dB`, simple pop) vs. Candidate Y (`95 BPM`, `-13.5 dB`, high structural complexity $d_{\text{struct}}=0.85$). | `transitionShockPenalty(X) <= -1.2f`; `transitionShockPenalty(Y) == 0.0f`; Candidate Y strictly outranks X despite higher structural complexity (proving Lisøy et al. complexity preservation). |
| **`AuDhdDualTraitCompositionTest`** | User exhibits both high `arousalDivergence` ($u_5=+0.35$) and high `predictabilityNeed` ($u_4=+0.35$) during `COGNITIVE_SHIELD` on a `130 BPM`, `-10 dB` track. | Scoring rewards `128–134 BPM`, `-10 dB` smooth tracks over *both* sleepy `72 BPM` ambient AND jarring `132 BPM`, `-4 dB` loudness-spiking tracks. |
| **`EarwormBurnoutVsEudaimonicTest`** | Track $E$ (earworm): played 9$\times$ in 48h with gaps `1h, 1.5h, 2h, 6h, 18h` ($R_{\text{gap}} > 3.0$) + `BOREDOM_GLANCE`. Track $F$ (eudaimonic): played 25$\times$ across 12 distinct days with `DEEP_RESONANCE` lyrics and `seekBackCount >= 1`. | $E$ transitions to `SATIATING_EARWORM` with `fOverplay <= 0.12f` and $\ge 7\text{ d}$ cooldown. $F$ transitions to `EUDAIMONIC_ANCHOR` with `fOverplay >= 0.65f` and short `2h` echo cooldown in solace/recovery modes. |
| **`AntiFilterBubbleBandwidthGateTest`** | User has `organicArtistEntropy30d = 0.88`, `algorithmicArtistEntropy30d = 0.42` (`filterBubbleGap = 0.46`). Evaluate policy & scoring in (a) `ACTIVE_EXPLORATION` (`bandwidth = 0.85`) vs. (b) `BANDWIDTH_RECOVERY` (`bandwidth = 0.15`). | In (a): `crossClusterBridgeBonus > 0.25f`, `mmrLambda <= 0.62f`, `DISCOVERY` ratio increases by $\ge +0.12$ over zero-gap baseline. In (b): `crossClusterBridgeBonus == 0.0f`, `FAMILIAR >= 0.72f`, `mmrLambda >= 0.84f`. |

### 5.2 Resilience, Compatibility & Performance Gates

1. **Legacy `PersistedTasteState` Backwards-Compatibility Gate:** Deserialize frozen golden JSON of pre-Pillar-2 `PersistedTasteState` and `HomeBrainConfig` (missing `pillar2State` and `pillar2`). **Pass:** 0 exceptions; deterministic cold/backfill initialization; identical scoring when all Pillar 2 flags are `false`.
2. **Sparse-Metadata Zero-NaN Gate:** Score 500 candidates where 50% have `bpm = null`, `loudnessDb = null`, `releaseYear = null`, and empty `genres` across all 7 modes. **Pass:** Zero `NaN`/`Infinity` feature outputs; familiar anchors retain valid ranks; unfamiliar null-metadata tracks receive conservative discount under strict sensory continuity.
3. **Storage & Ledger Bound Gate:** Replay 12,000 signals spanning 4,000 unique tracks and 1,500 artists. **Pass:** `TrackLifecycleLedger.size <= 600`, `RepeatGapTracker.size <= 80`, serialized `pillar2State` $\le 42\text{ KiB}$.
4. **Latency Envelope Gate:** Benchmark `ScoringKernel` + `FatigueEngine` + `DefaultPolicyResolver` on JVM over 100 iterations: **Pass:** p95 `< 8 ms` for `LOCAL_READY` (`400` candidates) and p95 `< 18 ms` for `HYDRATED` (`1,200` candidates).