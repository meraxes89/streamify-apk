---
id: ADR-020
title: On-device HomeBrain affect layer with shadow-gated hedonic memory, session Peak-End, and Iso trajectory
status: Accepted
date: 2026-12-05
verified: 1190ebcc7d037be1ced79d346fca90fbe211aa1b
---

# ADR-020: HomeBrain affect layer

## Context

`S16` models behaviour (plays, skips, completion, session modes, fatigue) but not the listener's
relationship to the music: why they started, how it felt, and whether they wanted it. Collapsing
those into one play weight cannot distinguish an earworm the user craves from a comfort track
they always finish, cannot represent dormant nostalgia (high familiarity, zero recent
satiation), and cannot tell mood-matching from mood-repair listening.

Music-psychology models that survive contact with observable data are the Berridge
liking/wanting split, Kahneman's Peak-End rule, Berlyne's inverted-U arousal, Huron's
expectation-based reward, and the music-therapy Iso principle. Applying them naively fails for
concrete reasons: track-level "peaks" are unobservable on the ~95% of plays without a seek-back,
raw volume deltas are mostly environmental, a second familiarity penalty would double-count
`FatigueEngine`, and a mood posterior without reliable valence would hallucinate sadness from
BPM alone.

## Decision

1. **Split Liking from Wanting** per track, stored as separate decayed expectations plus a
   non-decayed `lifetimeLiking`. Disagreement drives action: high wanting/low liking is damped
   as a craving trap; low wanting/high liking is a safe harbor for COMFORT/FOCUS; a liked track
   untouched for `>= 60` days becomes a dormant-nostalgia candidate.
2. **Peak-End at the session boundary**, not per track. A session keeps a running peak and the
   final two rewards, penalizes a skip-storm exit, and persists the appraisal so a poor ending
   boosts high-certainty safe harbors on the next launch. A track hook bonus fires only when a
   seek-back target fraction in `[0.15, 0.85]` is actually observed.
3. **Observable goal posterior** over `COMFORT`, `ENERGIZE`, `FOCUS`, `EXPLORE`, and conditional
   `CATHARSIS` (only at `affectiveConfidence >= 0.6`), with Dirichlet `alpha = 2`, a `0.05`
   posterior floor, and a bounded Iso trajectory: match for 1-2 tracks, probe a gentle uplift on
   track 3+, learn from accept/reject, then enforce a hard anti-rumination ceiling
   (`<= 65%` low-valence per shelf plus an adjacent uplift option).
4. **One unified Wundt utility.** `FatigueEngine` remains the single owner of short-term
   satiation (`satiation() = 1 - multiplier()`); the utility consumes it and applies the
   goal-conditioned inverted-U exactly once.
5. **Shadow by default.** `AffectConfig.psychologyWeight = 0.0` (cap `0.45`) and
   `moodAwareRankingEnabled` gate every behavioural effect, so `ScoringKernel` output is
   bit-identical until the counterfactual gate passes. `isPrivateSession` is a hard stop before
   any read, update, or write. Persistence is on-device in the `affect` segment and is included
   in `.backup`; nothing is sent to a server.

## Consequences

- Positive: the brain can explain *why* a track fits ("easy favorites you always finish",
  "loved a while ago", "steady background flow") without clinical labels, and dormant favorites
  are no longer treated as overplayed.
- Positive: the anti-rumination ceiling is a filter, not a score, so no policy weight can
  override it.
- Negative: valence coverage is the blocking input. Until catalog enrichment is measured,
  CATHARSIS is disabled and the layer runs on four goals; tracks without metadata get a neutral
  goal match rather than a fabricated mood.
- Negative: a new on-device segment and entity table (capped at 15,000 LRU entries) add storage
  and migration surface.
- Follow-up: offline counterfactual replay (>= 500 sessions) must show `+3%` next-play
  completion and `+4%` session Peak-End with no rise in `< 20s` skips before
  `psychologyWeight` moves above `0.0`.

## Compliance

Enforced by `AffectLayerTest`, `SignalV3MigrationTest`, `PlaybackBrainObserverTest`, and the
`:streamify-home-brain` test suite; rendered in `AdminDashboardScreen` → **Brain** with live
kill switches. `docs/systems/S16-continuum-radio.md` carries the current truth and pin.
