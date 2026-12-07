# Architecture Specification — Pillar 4: Cognitive Load, Collaborative Agency & Trust Repair UX

### Architectural Premise, Root Cause & System Envelope

**Root Cause:** `HomeBrain`'s current presentation and feedback loop treats every Home visit and every skip as uniform:
1. **Static choice density:** `ShelfComposer` (`K5`) emits up to `24` `QuickPicksShelf` items, `27` `SpeedDialShelf` tiles, and all secondary carousels regardless of whether the listener is rested and curious or depleted, anxious, or paralyzed—violating Chernev et al. (2015) and Bollen et al. (2010), who establish **7 to 10 clearly differentiated, high-fluency entry points** anchored by one zero-effort Play action under low bandwidth.
2. **Opaque or overly intimate framing:** Exposing raw algorithmic `Reason` labels or inferring emotional states in copy (*"Looks like you're feeling down"*) triggers Aguirre et al.'s (2015) *Personalization Paradox* and Lowe-Brown's (2024–2026) surveillance reactance, whereas grounded functional/habit cues (*"Because you unwind with this"*, *"Steady instrumentals without lyrics"*) sustain collaborative stewardship.
3. **All-or-nothing feedback:** Negative feedback is binary and permanent (`TrackVetoed` / `ArtistVetoed` in `NowPlayingBottomSheet`, undone only in `SettingScreen`), forcing listeners either to tolerate mismatches or permanently exile beloved artists—while silent background rescoring (`maybeRescoreOnInflection`) leaves users unaware the engine adapted (violating Pareek et al., ACM FAccT 2024: visible **Model Update + familiar re-anchoring + tiny user adjustment** restores trust *above* pre-error baseline).

**Operating Mode:** **Brownfield Surgical Mode.** Pillar 4 translates **Pillars 1–3** (`ContextReadContract`, `Pillar2DecisionContext.cognitiveBandwidth`, `Pillar3AffectHooks`) into pure-KMP `ShelfComposer` / `ViewportLockMerger` / `DefaultHomeBrain` contracts (`:streamify-home-brain`) and thin, accessible Compose/ViewModel orchestration (`composeApp/`), while honoring all Hard Invariants:
- **Zero `core/` modifications:** Queue replacement and radio re-anchoring execute strictly through `SharedViewModel` / `MediaPlayerHandler` (`S06`/`S07`).
- **Pure-KMP engine boundary:** `ShelfComposer`, `ViewportLockMerger`, `SessionSteeringController`, `TrustRepairEngine`, `HomeFeedSnapshot`, `HomeShelf`, and `HomeEvent` remain pure KMP (`kotlin.stdlib`, `kotlinx.coroutines.core`, `kotlinx.serialization.json` only); all Compose UI, strings, haptics, and semantics live in `composeApp/`.
- **Accessibility, Motion & Cross-Platform Parity:** `>= 48.dp` touch targets, `heading()` and `LiveRegionMode.Polite` semantics, RTL mirroring, `LocalReduceMotion` gating, `values/strings.xml` localization, and parity across Android, JVM Desktop, iOS, and WasmJS (including SDUI `home_speed_dial`).

#### Canonical Ownership & Quantitative Latency/Memory Envelope

| Component / Artifact | Location | Role & Single Writer | Performance & Footprint Envelope |
| :--- | :--- | :--- | :--- |
| `FeedDensityPolicy` & `ShelfComposer` (`K5`) | `:streamify-home-brain` | Pure deterministic shelf & item-budget planner | `< 1.5 ms` per composition pass; zero I/O |
| `ViewportLockMerger` (`K6`) | `:streamify-home-brain` | Lock-free CAS viewport freeze + surgical unlocked-tail repair | `< 0.2 ms` CAS merge; zero visible layout jump |
| `SessionSteeringState` & `SessionMuteRegistry` | `:streamify-home-brain` (`DefaultHomeBrain`) | Ephemeral in-memory session/day steering & temporary mutes | **0 bytes** written to `SignalLogPort` or `TasteModel`; auto-expires on session/TTL |
| `TrustRepairCoordinator` | `:streamify-home-brain` + `HomeViewModel` | End-to-end 5-second rupture detector, queue pivot & UI confirmation | **$< 150\text{ ms}$** end-to-end (skip $\to$ rescore $\to$ queue swap $\to$ UI pill) |
| `HomeBrainUiMappers` & Compose Surfaces | `composeApp/` | Localized framing, micro-steering chips, `"Room DJ"` banner, repair pill | `>= 48.dp` touch targets; `LocalReduceMotion` compliant |

- **What We Are NOT Building (with Upgrade Triggers):**
  - *No LLM-generated dynamic copy or apologetic chat prompts* — Pareek et al. (FAccT 2024) showed hollow apologies degrade perceived competence, and Starke et al. (2021–2023) showed concise habit/functional labels outperform verbose subtitles. All framing uses typed keys mapped via `HomeBrainUiMappers` + `values/strings.xml`.
  - *No permanent auto-vetoes from skip clusters or `"Not for right now"` taps* — `TrackVetoed` / `ArtistVetoed` remain strictly reserved for explicit permanent *"Never play again"* actions.
  - *No multi-slider settings panel on Home* — Dietvorst et al. (2018) proved even a minimal, single-tap adjustment eliminates algorithm aversion; Home exposes at most `3` contextual steering pills plus `1` `"Room DJ"` toggle when on shared routes.

---

## 1. Adaptive Choice-Budget & Shelf-Density Architecture

### 1.1 Unified Cognitive Budget (`FeedDensityTier`)

`FeedDensityPolicy` combines Pillar 2's `cognitiveBandwidth` $[0.05, 1.00]$, Pillar 3's `Pillar3AffectHooks`, Pillar 1's `ContextReadContract`, and an on-screen **Decision Paralysis Detector** (Home visible for $> 12\text{ s}$ with $\ge 2$ scroll reversals and `0` plays) into three density tiers:

```kotlin
@Serializable
enum class FeedDensityTier {
    EXHALED,     // Depleted bandwidth, high IU/predictability, recovery, safe-harbor, or choice deferral
    BALANCED,    // Standard everyday routine listening
    EXPLORATORY  // Replenished bandwidth, active curiosity, weekend/morning discovery
}

@Serializable
data class FeedChoiceBudget(
    val tier: FeedDensityTier,
    val maxTotalShelves: Int,          // EXHALED = 2, BALANCED = 4, EXPLORATORY = 6
    val quickPicksVisibleBudget: Int,  // EXHALED = 8, BALANCED = 14, EXPLORATORY = 24
    val speedDialVisibleBudget: Int,   // EXHALED = 6, BALANCED = 12, EXPLORATORY = 27
    val secondaryShelfMaxItems: Int,   // EXHALED = 7, BALANCED = 10, EXPLORATORY = 15
    val showPrimaryZeroEffortPlay: Boolean, // Prominent single-tap Play CTA anchored above fold
    val showSteeringStrip: Boolean,
    val sduiSpeedDialPayload: SduiSpeedDialBudget // Parity contract for SDUI home_speed_dial
)

@Serializable
data class SduiSpeedDialBudget(
    val slotKey: String = "home_speed_dial",
    val tier: FeedDensityTier,
    val maxVisibleTiles: Int,          // 6 (2x3) in EXHALED, 12 (3x4) in BALANCED, 27 in EXPLORATORY
    val columnsHint: Int               // 2 in EXHALED (larger, calmer targets), 3 in BALANCED/EXPLORATORY
)
```

#### Deterministic Tier Resolution Rules (Evaluated in Priority Order)
1. **`EXHALED` (7–10 High-Fluency Entry Points + Zero-Effort Play):** Triggered if **any** holds:
   - `cognitiveBandwidth < 0.35f` (from Pillar 2: `BANDWIDTH_RECOVERY`, late night, or high `predictabilityNeed`), **OR**
   - `Pillar3AffectHooks.openingSafeHarborActive == true` or `ruminationTier != RuminationTier.NONE`, **OR**
   - `HomeEvent.HomeBrowsingStalled` fired (user scrolled Home $\ge 12\text{ s}$ without starting playback—Chernev/Berenbaum inhibitory IU paralysis), **OR**
   - `activeSpace in {SHARED_ROOM, VEHICLE}` without explicit browsing (drivers/hosts need zero-effort startup).
2. **`EXPLORATORY`:** Triggered when `cognitiveBandwidth >= 0.62f` AND `ruminationTier == RuminationTier.NONE` AND `!openingSafeHarborActive` AND `activeSpace !in {SHARED_ROOM, VEHICLE}`.
3. **`BALANCED`:** Default intermediate state (`0.35f <= cognitiveBandwidth < 0.62f`).

### 1.2 `ShelfComposer` (`K5`) Budget Enforcement

`ShelfComposer.compose(...)` receives `FeedChoiceBudget` and enforces it structurally (not merely via UI truncation, saving scoring/MMR work):
- **In `EXHALED` Mode (Bollen et al. 7–10 Item Optimum):**
  - Emits **only 2 shelves**:
    1. `QuickPicksShelf` capped at **`8` items** (high-fluency familiar anchors / safe harbors / active linguistic coherence), paired with a `PrimaryZeroEffortAction` (single-tap `"Play"` button starting track #1 with a pre-built context-safe radio queue).
    2. `SpeedDialShelf` capped at **`6` tiles** (`2x3` grid, strictly top-6 highest-fluency recent/pinned anchors; zero exploratory cold tiles).
  - All secondary carousels (`NewReleasesShelf`, `ChartShelf`, `YtmPassthroughShelf`, `ArtistCarouselShelf`) are omitted from `HomeFeedSnapshot.shelves` (not hidden via `alpha = 0`), reducing vertical scroll depth to `< 1.5` screens.
  - When `Pillar3AffectHooks.ruminationTier >= SOFT_LATERAL_OFFER`, `QuickPicksShelf` (8 items) guarantees `>= 2` non-coercive lateral exits (warm instrumentals / verified safe harbors) positioned at slots `#3` and `#6` (never overriding slot `#1` so the user still feels heard).
- **In `BALANCED` Mode:**
  - `QuickPicksShelf` = `14` items, `SpeedDialShelf` = `12` tiles, plus up to `2` context-matched secondary shelves (`10` items each).
- **In `EXPLORATORY` Mode:**
  - Full `QuickPicksShelf` = `24` items, `SpeedDialShelf` = `27` tiles, plus up to `4` secondary shelves (`15` items each), foregrounding cross-cluster breadth bridges and slow-burn re-introductions from Pillar 2.

### 1.3 `ViewportLockMerger` (`K6`) Harmony & Zero-Jump Invariants

Shrinking a list from `24` items to `8` items or dropping secondary shelves while the user's thumb is on the screen causes severe layout jump and accidental mis-taps. `ViewportLockMerger` (`K6`) enforces four strict CAS rules:

```kotlin
sealed interface RefreshApplyPolicy {
    /** Freeze visible shelves & visible horizontal slot prefixes; stage changes behind banner/next-mount. */
    data object STAGE_IF_VIEWPORT_ACTIVE : RefreshApplyPolicy

    /** User just tapped a steering pill, Room DJ, or Repair action: keep scroll anchor stable, update unlocked tail immediately. */
    data object IMMEDIATE_SURGICAL_TAIL : RefreshApplyPolicy

    /** App cold/warm mount before user interaction (scrollOffset == 0 && idle): apply full density tier immediately. */
    data object IMMEDIATE_PRE_INTERACTION : RefreshApplyPolicy
}
```

1. **Pre-Interaction Immediate Fit (`IMMEDIATE_PRE_INTERACTION`):** When Home opens at `scrollIndex == 0` with no active touch gesture, `EXHALED` / `BALANCED` / `EXPLORATORY` applies immediately on frame 1.
2. **Mid-Scroll Freeze (`STAGE_IF_VIEWPORT_ACTIVE`):** If `ViewportLocked` is active (user has scrolled or touched within the last `4 s`), an incoming bandwidth shift or background rescore **never** shrinks visible shelves or reorders visible indices `[0..maxVisibleSlotIndex]`. Instead, `ViewportLockMerger` sets `hasStagedRefresh = true` and applies the new `FeedChoiceBudget` when the user scrolls back to top (`scrollIndex == 0`) or taps `"Refresh view"`.
3. **Surgical Tail Repair (`IMMEDIATE_SURGICAL_TAIL`):** During **5-second Trust Repair** or **Session Steering**, `ViewportLockMerger` freezes slots `0..firstUnlockedSlotIndex` (typically `0..1` if visible, or `0` if scrolled) and atomically swaps indices `firstUnlockedSlotIndex..maxItems` in-place without changing container height—so visible cards never shift under the user's finger while off-screen/upcoming cards immediately reflect the repair.
4. **SDUI `home_speed_dial` Parity:** `HomeSpeedDialShelf` (both native Compose and SDUI slot `"home_speed_dial"`) reads `SduiSpeedDialBudget.maxVisibleTiles` and `columnsHint` directly from `HomeFeedSnapshot`, guaranteeing identical `6 / 12 / 27` tile counts across Android, Desktop, iOS, and WasmJS.

---

## 2. Non-Creepy Framing & Localization Contract

Directly implements Aguirre et al. (2015), Lowe-Brown (2024–2026), and Starke et al. (2021–2023): **grounded habit and acoustic-texture cues win; covert emotional mind-reading and clinical labels are banned.**

### 2.1 Copy & Framing Lint Rules (Enforced by Contract & Unit Tests)

| Forbidden Pattern (Psychological Reactance) | Approved Pattern (Collaborative Stewardship) | Psychological Principle |
| :--- | :--- | :--- |
| *"Looks like you're feeling down / stressed"* | *"Familiar favorites to unwind with"* | Avoid covert mood surveillance (Lowe-Brown) |
| *"Because you're ruminating / anxious"* | *"Calm instrumentals & steady picks"* | Zero clinical/diagnostic framing |
| *"High-entropy 132 BPM low-verbal-load tracks"* | *"Steady rhythm without lyrics"* | Human-readable texture over opaque metadata (Starke) |
| *"Sorry we messed up your queue!"* | *"Updated for right now"* | Factual Model Update over hollow apology (Pareek et al.) |
| Multi-sentence explanatory paragraphs | Single concise line (`<= 42 chars` target) | Verbose subtitles fail to reduce choice difficulty (Starke) |

### 2.2 Typed `ShelfFramingKey` & Upgraded `Reason` Mapping

Extend `HomeShelf` and `QuickPicksShelf` in `:streamify-home-brain` with a typed **`ShelfFramingKey`** (never hardcoded English strings in `commonMain`):

```kotlin
@Serializable
enum class ShelfFramingKey {
    // Habit & Fluency Anchors (EXHALED / BALANCED)
    UNWIND_FAMILIAR,          // "Because you unwind with these"
    STEADY_NO_LYRICS,         // "Steady instrumentals without lyrics"
    FOCUS_RHYTHM_NO_VOCALS,   // "Rhythmic focus without lyrics" (for ADHD-aligned arousal focus)
    EASY_FAMILIAR_START,      // "Easy familiar picks to start"
    QUIET_EVENING_COMFORT,    // "Familiar tracks for a quiet evening"

    // Shared Acoustic Spaces
    ROOM_DJ_READY,            // "Room-ready picks for everyone"
    DRIVE_SAFE_CONTINUITY,    // "Smooth picks for the drive"

    // Heritage & Nostalgia (Only when MeamSafetyGate permits!)
    EVENING_HERITAGE_HOME,    // "Familiar voices in {language}"
    REVISIT_FAVORITES,        // "Favorites you haven't played lately"

    // Exploratory & Discovery (EXPLORATORY)
    EXPLORE_BEYOND_USUAL,     // "Fresh sounds beyond your usual rotation"
    SLOW_BURN_REVISIT,        // "Worth another listen"
    DEEP_CUTS_CRAFT,          // "Layered tracks & deep cuts"

    // Trust Repair
    REANCHORED_FOR_NOW        // "Adjusted for right now"
}
```

#### `HomeBrainUiMappers.kt` (`composeApp/`) & `values/strings.xml` Contract
- `HomeBrainUiMappers.localizedShelfFraming(key: ShelfFramingKey, domainDisplayName: String?): String` maps every `ShelfFramingKey` to a concise `@StringRes` in `composeApp/src/commonMain/composeResources/values/strings.xml` (supporting RTL and multi-locale formatting).
- `QuickPicksShelf.subtitleReason` prioritizes `ShelfFramingKey` when contextual/Pillar 1–3 state is active, falling back cleanly to existing `Reason.localizedDisplayLabel()` (`19` existing variants preserved intact; per-item reason/score badges remain strictly gated behind `DEBUG_SCORE_INSPECTOR`).

---

## 3. Collaborative Micro-Steering & `"Room DJ"` Flow

Implements Dietvorst et al. (2018) (slight user adjustment sharply cuts algorithm aversion) and Dibben / Silfverberg / Hagen (shared-space impression management) without adding visual clutter.

### 3.1 Ephemeral `SessionSteeringState` (`:streamify-home-brain`)

All user steering adjustments are **session-scoped, reversible, and non-polluting**: they modulate `SessionPolicyVector` and `ScoringKernel` candidate weights in memory, decay with a `45-minute` half-life (or clear on session boundary), and **never** alter `TasteModel` or `SignalLogPort`.

```kotlin
@Serializable
enum class FamiliarityNudge { NEUTRAL, MORE_FAMILIAR, MORE_DISCOVERY }

@Serializable
enum class ArousalNudge { NEUTRAL, CALMER, MORE_ENERGIZING }

@Serializable
enum class VocalNudge { NEUTRAL, LYRIC_FREE_ONLY, VOCALS_WELCOME }

@Serializable
data class SessionSteeringState(
    val familiarity: FamiliarityNudge = FamiliarityNudge.NEUTRAL,
    val arousal: ArousalNudge = ArousalNudge.NEUTRAL,
    val vocal: VocalNudge = VocalNudge.NEUTRAL,
    val roomDjModeActive: Boolean = false,
    val updatedAtEpochMs: Long = 0L
) {
    val isDefault: Boolean
        get() = familiarity == FamiliarityNudge.NEUTRAL &&
                arousal == ArousalNudge.NEUTRAL &&
                vocal == VocalNudge.NEUTRAL &&
                !roomDjModeActive
}
```

#### Additive `HomeEvent` Extensions (Pure KMP)
```kotlin
sealed interface HomeEvent {
    // Existing events + Pillar 1 events...

    data class SessionSteeringChanged(
        val familiarity: FamiliarityNudge? = null,
        val arousal: ArousalNudge? = null,
        val vocal: VocalNudge? = null,
        val timestampMs: Long
    ) : HomeEvent

    data class RoomDjToggled(
        val enabled: Boolean,
        val timestampMs: Long
    ) : HomeEvent

    data object ResetSessionSteering : HomeEvent

    /** Emitted by HomeScreen when user browses >= 12s without starting playback. */
    data class HomeBrowsingStalled(
        val dwellMs: Long,
        val scrollReversals: Int,
        val timestampMs: Long
    ) : HomeEvent

    /** Reversible session/day dismissal (unlike permanent TrackVetoed / ArtistVetoed). */
    data class TrackDeferredForNow(
        val trackId: String,
        val scope: DeferScope, // CURRENT_SESSION (2h), TODAY (24h), THIS_SPACE_TODAY
        val timestampMs: Long
    ) : HomeEvent
}
```

### 3.2 Mathematical Effect of Micro-Steering on Scoring

| Steering Control | Effect on `SessionPolicyVector` & `ScoringKernel` |
| :--- | :--- |
| `MORE_FAMILIAR` | `noveltyBudget = 0.02f`, `FAMILIAR` slot ratio $\ge 0.85$, boosts `EUDAIMONIC_ANCHOR` & `safeHarbors` (`+0.30f`) |
| `MORE_DISCOVERY` | `noveltyBudget = max(noveltyBudget, 0.52f)`, `DISCOVERY` slot ratio $\ge 0.50$, unlocks `crossClusterBridgeBonus` & `SLOW_BURN_INCUBATING` |
| `CALMER` | Shifts target `bpm` centroid `-18 BPM`, `loudnessDb` `-2.5 dB`, penalizes `energy > 0.65` by `-0.80f` |
| `MORE_ENERGIZING` | Shifts target `bpm` centroid `+18 BPM`, `loudnessDb` `+2.0 dB`, boosts rhythmic `AROUSAL_ACTIVATION` tracks (`+0.45f`) |
| `LYRIC_FREE_ONLY` | Sets `preferredVocalShield = true`; hard-penalizes `estimatedVerbalLoad >= 0.45f` (`-3.0f`), boosts `INSTRUMENTAL` (`+0.40f`) |
| `roomDjModeActive = true` | Enforces Pillar 1 `SHARED_ROOM` read mask (`blockPrivateOnlyTracks = true`, `socialCollisionBlocklist` active), sets `noveltyBudget = 0.22f`, `acousticStrictness = 0.65f`, favors broadly accessible, medium-energy, non-polarizing tracks in user's shared/daytime catalog, and sets `ShelfFramingKey.ROOM_DJ_READY` |

### 3.3 Minimal Compose UI Placement (`composeApp/`)

To preserve visual calm (especially in `EXHALED` mode), steering controls are **never** rendered as multi-row dashboards:
1. **Home Top Steering Strip (Single Horizontal Row, `<= 3` Contextual Pills + Reset):**
   - Renders **at most 3** mode-relevant pills (`48.dp` min height, `8.dp` spacing) directly beneath the top filter row:
     - Default / General: `[More familiar]` · `[More discovery]` · `[Calmer]` (tapping a pill cycles/toggles its axis; an active pill shows a subtle filled tonal container + `"Reset"` trailing icon when `!isDefault`).
     - When `preferredVocalShield == true` or daytime `COGNITIVE_SHIELD`: swaps the 3rd slot to `[No lyrics]` (active) so the user sees why vocals are shielded and can tap `[Vocals ok]` to override in one tap.
2. **Contextual `"Room DJ"` Pill / Banner (`SHARED_ROOM` & `VEHICLE`):**
   - When `AcousticSpaceChanged` transitions into `SHARED_ROOM` or `VEHICLE`, a compact, dismissible banner appears at the top of `HomeScreen` and inside `NowPlayingBottomSheet`:
     - Icon + *"Connected to speaker/car"* + single **`[Room DJ]`** toggle pill (`>= 48.dp` touch target) + **`[Keep private]`** quick action (pauses auto-resume).
     - Tapping `[Room DJ]` fires `HomeEvent.RoomDjToggled(true)`, immediately refreshing `QuickPicksShelf` (`IMMEDIATE_SURGICAL_TAIL`) and replacing upcoming auto-queued tracks with room-safe continuity.
3. **`NowPlayingBottomSheet` Quick-Steering & Reversible Deferral:**
   - Next to the existing permanent `"Don't play this"` (`TrackVetoed` / `ArtistVetoed`) overflow option, add two **top-level, reversible** actions (`>= 48.dp` targets):
     - **`"Not for right now"`** $\to$ fires `HomeEvent.TrackDeferredForNow(trackId, DeferScope.TODAY)` (24h cooldown; zero permanent penalty; artist untouched).
     - **`"Less like this today"`** $\to$ fires `HomeEvent.TrackDeferredForNow(trackId, DeferScope.TODAY)` + applies a `2h` soft cooldown (`-0.45f`) to the track's immediate acoustic/artist cluster for today only.

---

## 4. 5-Second Trust-Repair State Machine

Implements Slovic's (1993) Trust Asymmetry and Pareek, Velloso, & Goncalves's (ACM FAccT 2024) experimental findings: **when a concrete miss occurs, execute an immediate, visible Model Update within 5 seconds, re-anchor on high-certainty familiar ground before taking another novel risk, and offer a lightweight one-tap adjustment.**

### 4.1 End-to-End 5-Second Repair Pipeline (`< 150 ms` Execution Latency)

```text
[T = 0 ms]   Rupture Trigger Detected in PlaybackBrainObserver / DefaultHomeBrain / UI:
               (A) >= 2 consecutive GENUINE_AVERSION / WRONG_MOMENT_FAVORITE skips within 45s, OR
               (B) 1 SOCIAL_MISMATCH skip (1-4s after speaker/car connect), OR
               (C) 1 VOCAL_ENTRY_SHIELD skip during active focus, OR
               (D) 1 Implicit MEAM Ambush skip on auto-resurfaced memory track, OR
               (E) Explicit user tap: "Not for right now" / "Less like this today"

[T = 5 ms]   DefaultHomeBrain.TrustRepairEngine activates:
               1. Adds skipped/deferred track(s) to SessionMuteRegistry (2h-24h TTL; ZERO permanent veto).
               2. Sets FamiliarReAnchorLock(remainingFamiliarTracks = 2, minFamiliarity = 0.82f,
                  blockNovelty = true, strictContextMask = true).
               3. Runs <10ms in-memory rescore (K1_tail -> K3 -> K4 -> K5) with
                  RefreshApplyPolicy.IMMEDIATE_SURGICAL_TAIL.

[T = 20 ms]  HomeViewModel & SharedViewModel (via HomeBrain repair Flow, zero core/ edits):
               1. Updates unlocked QuickPicksShelf tail slots in-place (preserving visible scroll anchor).
               2. Replaces upcoming unplayed auto-queued tracks in active playback queue (S06/S07)
                  with the top-2 FamiliarReAnchor tracks (matching current AcousticSpace & VocalShield).
               3. Emits TrustRepairBannerState to HomeScreen & NowPlayingBottomSheet.

[T = 50 ms]  Compose UI renders non-apologetic Model Update confirmation pill (auto-dismiss 6s):
               "Adjusted for right now — lined up familiar picks"
               + 1-tap micro-control chips: [Keep it calmer] | [No lyrics] | [Undo]
```

### 4.2 `TrustRepairEngine` Contracts (`:streamify-home-brain`)

```kotlin
@Serializable
enum class RepairTriggerKind {
    RAPID_SKIP_CLUSTER,     // >= 2 early skips in 45s
    SOCIAL_SPACE_COLLISION, // Panic skip after Speaker/Car handoff
    VOCAL_FOCUS_INTRUSION,  // L1 vocals broke Cognitive Shield
    MEMORY_AMBUSH_ESCAPE,   // Abrupt skip on auto-resurfaced MEAM
    USER_DEFERRED_TRACK     // Explicit "Not for right now" / "Less like this today"
}

@Serializable
data class FamiliarReAnchorLock(
    val active: Boolean,
    val remainingAnchorTracks: Int,     // Starts at 2; decrements on each completed familiar track
    val triggerKind: RepairTriggerKind,
    val mutedTrackIds: Set<String>,     // Session-scoped mutes (never permanent vetoes)
    val enforcedVocalShield: Boolean,
    val enforcedSharedSafe: Boolean,
    val expiresAtEpochMs: Long          // Hard cap: 30 minutes
)

data class TrustRepairDirective(
    val repairId: Long,
    val triggerKind: RepairTriggerKind,
    val reAnchorTracks: List<RankedTrackItem>, // Top 2-3 high-certainty familiar, context-safe tracks
    val suggestedQuickNudge: ArousalNudge?,    // e.g., CALMER if skipped tracks were high-energy
    val suggestVocalShield: Boolean,
    val suggestMemoryMuteOption: Boolean,      // True iff triggerKind == MEMORY_AMBUSH_ESCAPE
    val timestampMs: Long
)
```

### 4.3 Familiar Re-Anchoring Invariants (Pareek et al., 2024)
1. **Competence Recalibration First:** While `FamiliarReAnchorLock.active == true` (`remainingAnchorTracks > 0`), `ScoringKernel` sets `noveltyBudget = 0.0f`, excludes all `UNSEEN` and `SLOW_BURN_INCUBATING` candidates, and ranks strictly from verified `EUDAIMONIC_ANCHOR` / `safeHarbors` / high-`slowAffinity` (`>= 0.75f`) tracks that pass `ContextReadContract` and `MeamSafetyGate`.
2. **Gradual Re-Opening:** Only after `remainingAnchorTracks` reaches `0` (user completes `2` familiar tracks without early skip) does `HomeBrain` gradually restore the session's normal `noveltyBudget` (`50%` on track 3, `100%` on track 4).
3. **Never Confuse Session Deferral with Permanent Exile:**
   - `SessionMuteRegistry` stores `DeferredTrackEntry(trackId, expiresAtEpochMs, scope)` in memory (and optionally in transient session state).
   - Unlike `TrackVetoed` / `ArtistVetoed`, `TrackDeferredForNow` does **not** touch `TripartiteGraph` permanent vetoes, does **not** appear in `SettingScreen` $\to$ *Hidden Tracks & Artists*, and automatically expires after `2h` (`CURRENT_SESSION`) or `24h` (`TODAY`).
   - Tapping **`[Undo]`** on the repair pill immediately removes the `SessionMuteRegistry` entry and restores the prior queue tail.

---

## 5. Accessibility, Motion, Edge Cases & Test Plan

### 5.1 Accessibility, Motion & Cross-Platform Parity (`composeApp/`)

| Requirement | Concrete Compose & KMP Implementation |
| :--- | :--- |
| **Touch Targets (`>= 48.dp`)** | Every steering pill, `"Room DJ"` toggle, `"Not for right now"` button, zero-effort `"Play"` CTA, and Trust-Repair pill action uses `Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)` with `>= 8.dp` inter-target spacing. |
| **Screen Reader & Live Regions** | Shelf headers carry `Modifier.semantics { heading() }`. When `TrustRepairDirective` updates the queue/feed or `RoomDjToggled` applies, a visually subtle status container annotated with `Modifier.semantics { liveRegion = LiveRegionMode.Polite }` announces the localized update once (e.g., *"Adjusted for right now. Lined up familiar picks."*) without stealing focus or using `LiveRegionMode.Assertive`. |
| **Motion & `LocalReduceMotion`** | When `LocalReduceMotion.current == true`, shelf density transitions (`EXHALED` $\leftrightarrow$ `BALANCED`), Trust-Repair pill entrance/exit, and unlocked-tail item swaps crossfade instantaneously (`0 ms` spring/slide displacement) instead of animated `animateItem()` / `AnimatedVisibility` slides. |
| **RTL Mirroring** | All horizontal carousels, steering pill rows, zero-effort Play button icon/label alignment, and repair pill dismiss icons use `Arrangement.spacedBy(...)`, `Alignment.CenterStart` / `CenterEnd`, and `Icons.AutoMirrored.Filled.*`—mirroring cleanly in Arabic, Hebrew, and Urdu locales. |
| **Multiplatform Parity (Android / JVM / iOS / WasmJS)** | `FeedChoiceBudget`, `SduiSpeedDialBudget`, `ShelfFramingKey`, `SessionSteeringState`, and `TrustRepairDirective` live 100% in `:streamify-home-brain:commonMain`. Both native `HomeSpeedDialShelf` and SDUI `"home_speed_dial"` consume `SduiSpeedDialBudget` identically. |

### 5.2 Edge Cases & Adversarial Failure-Mode Mitigations

| Edge Case / Failure Mode | Failure Trace if Unhandled | Architectural Mitigation |
| :--- | :--- | :--- |
| **Cold Start (New User, 0 Familiar Tracks)** | `FamiliarReAnchorLock` requires `slowAffinity >= 0.75f`, returning empty list on Day 1. | Fallback cascade in `TrustRepairEngine`: (1) tracks completed in current/prior sessions, (2) pinned/liked tracks in `RoomLibrary`, (3) `RoomReady` / low-complexity high-fluency (`H(t) <= 0.30`) catalog tracks matching `acousticSpace` and `preferredVocalShield`. Never returns an empty queue. |
| **Offline Mode (`ConnectivityState.OFFLINE`)** | Trust Repair or `"Room DJ"` queues cloud-only YTM tracks that fail playback offline. | `TrustRepairEngine` and `EXHALED` zero-effort Play filter strictly to `isLocallyPlayable == true` candidates whenever connectivity is `OFFLINE` or `LOCAL_READY`. |
| **Rapid Repeated Skip Mashing (5 Skips in 4s)** | Every skip fires `TrustRepairEngine`, thrashing the playback queue 5 times in 4 seconds. | Debounce `TrustRepairEngine` re-generation with a **`2,500 ms` refractory cooldown** per rupture episode: subsequent skips within `2.5 s` append `trackId` to `mutedTrackIds` and advance to track `#2` of the already-computed `reAnchorTracks` rather than recomputing the graph. |
| **User Deliberately Skipping Familiar Re-Anchor Tracks** | User is actively surfing for something brand new, skips 2 familiar tracks, and gets trapped in a familiar loop. | If the user skips **both** `reAnchorTracks` within `20 s`, `FamiliarReAnchorLock` immediately releases (`active = false`) and shifts `SessionSteeringState` toward `MORE_DISCOVERY` (treating rapid skips of familiar tracks as boredom/surfing rather than mismatch). |
| **SDUI `home_speed_dial` Stale Client Cache** | SDUI renderer receives `27` cached tiles while `FeedDensityTier == EXHALED`. | `HomeSpeedDialShelf` slices `tiles.take(budget.speedDialVisibleBudget)` at the view-model boundary as a defense-in-depth invariant, guaranteeing `<= 6` tiles in `EXHALED` even with stale SDUI payloads. |

### 5.3 Verification & Test Plan (`commonTest` + Compose UI / ViewModel Tests)

#### A. Pure-KMP Engine Tests (`:streamify-home-brain:commonTest`)

| Test Suite | Scenario Setup | Exact Falsifiable Pass/Fail Assertion |
| :--- | :--- | :--- |
| **`AdaptiveChoiceBudgetTest`** | Compose Home feed under 3 states: (a) `cognitiveBandwidth = 0.18f` (`BANDWIDTH_RECOVERY` / late night), (b) `cognitiveBandwidth = 0.50f`, (c) `cognitiveBandwidth = 0.82f` (`ACTIVE_EXPLORATION`). | (a) `tier == EXHALED`, `shelves.size == 2`, `quickPicks.items.size == 8`, `speedDial.tiles.size == 6`, `showPrimaryZeroEffortPlay == true`. (b) `tier == BALANCED`, `quickPicks.items.size == 14`, `speedDial.tiles.size == 12`. (c) `tier == EXPLORATORY`, `quickPicks.items.size == 24`, `speedDial.tiles.size == 27`. |
| **`ChoiceParalysisExhaleTest`** | User opens Home in `BALANCED` mode (`14` items) and fires `HomeEvent.HomeBrowsingStalled(dwellMs = 14_000L, scrollReversals = 3)`. | `FeedDensityPolicy` transitions to `EXHALED` (`8` items + zero-effort Play CTA), staged cleanly via `ViewportLockMerger` without crashing or mutating `TasteModel`. |
| **`ViewportLockZeroJumpTest`** | User is scrolled down (`ViewportLocked` with visible slots `0..5`). Background mode shift triggers `EXHALED` contraction (`24 -> 8` items). Compare with `IMMEDIATE_SURGICAL_TAIL` Trust Repair on slots `6..23`. | Background contraction sets `hasStagedRefresh == true` and keeps visible slots `0..5` **100% frozen** until scroll returns to top. Surgical Trust Repair updates slots `6..23` immediately while keeping `0..5` byte-identical. |
| **`SessionSteeringIsolationAndDecayTest`** | User taps `[More discovery]` and `[No lyrics]` (`SessionSteeringChanged`), scores candidates, advances fake clock by `90 min` (2 half-lives), and inspects `SignalLogPort` & `TasteSnapshot`. | During active session: `LYRIC_FREE_ONLY` excludes high-verbal-load tracks (`>= 0.45f`) and boosts discovery. After `90 min`: nudges decay back toward `NEUTRAL`; `SignalLogPort` and `TasteSnapshot` permanent weights show **zero** pollution. |
| **`RoomDjFlowTest`** | User has `5` nocturnal private tracks and `12` daytime/shared tracks. Emit `AcousticSpaceChanged(PRIVATE_BUBBLE -> VEHICLE)` + `RoomDjToggled(true)`. | `ShelfFramingKey == ROOM_DJ_READY`; all `5` nocturnal private tracks excluded from `QuickPicksShelf` and `reAnchorTracks`; `roomDjModeActive == true`. |
| **`FiveSecondTrustRepairTest`** | User plays track `A`, skips at `3s`, auto-plays `B`, skips at `4s` (`RAPID_SKIP_CLUSTER`). Also test single `SOCIAL_MISMATCH` skip (`1.2s` after speaker connect). | `TrustRepairDirective` emits within `< 15 ms`; `A` and `B` added to `SessionMuteRegistry` (TTL `2h`, **not** in `permanentVetoedTracks`); `FamiliarReAnchorLock.active == true` (`remainingAnchorTracks == 2`); `reAnchorTracks` contains exclusively high-familiarity context-safe tracks; tapping `Undo` restores `A` and `B`. |
| **`ReAnchorReleaseOnFamiliarSurfingTest`** | `FamiliarReAnchorLock` is active (`2` anchor tracks). User skips both familiar anchor tracks within `15s`. | `FamiliarReAnchorLock.active` flips to `false` (no familiar trap); session nudges toward `MORE_DISCOVERY`. |

#### B. Compose UI & ViewModel Integration Tests (`composeApp/commonTest`)

1. **`NonCreepyCopyAuditTest`:** Exhaustively iterate over all `ShelfFramingKey.entries` and `Reason.entries` through `HomeBrainUiMappers` against a deny-list regex (`depress|anxious|ruminat|trauma|mental|sadness|feeling down|sorry|apolog`). **Pass:** 0 matches; every string resolves to non-empty localized text `<= 48 chars`.
2. **`TrustRepairEndToEndLatencyAndQueueTest`:** Wire `DefaultHomeBrain` + `HomeViewModel` + fake `SharedViewModel` queue. Trigger 2 rapid early skips (`< 45s`). **Pass:** Upcoming queue items `next[0..1]` are replaced with `reAnchorTracks` in `< 150 ms`, `TrustRepairBannerState` becomes visible with `[Keep it calmer]` and `[Undo]`, and `ArtistVetoed` count remains `0`.
3. **`AccessibilityAndReduceMotionTest`:** Render `HomeScreen` (`EXHALED` and `EXPLORATORY`) and `TrustRepairBanner` in Compose UI test harness with `LocalReduceMotion = true` and RTL layout direction. **Pass:** All interactive controls report bounds `>= 48.dp x 48.dp`, shelf titles expose `SemanticsProperties.Heading`, repair confirmation exposes `LiveRegionMode.Polite`, and animated transitions complete with `0 ms` duration under `LocalReduceMotion`.