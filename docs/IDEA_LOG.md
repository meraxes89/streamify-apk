# Idea log — intake funnel

Daily ideas are normal in an early-stage hobby project. This file is the
**only** place an uncommitted idea belongs. It is append-only: never rewrite,
reorder or delete a row. A dated correction row is fine.

## The funnel

| Stage | Trigger | Cost | Where it goes next |
|---|---|---|---|
| `spark` | "What if we…?" | one row, no prose | usually nowhere — that is fine |
| `explored` | a branch, prototype or week of work | one row + best commit SHA | RFC if it needs review |
| `accepted` | committed as the way forward | row links to RFC / ADR / Sxx | implementation |
| `declined` | dropped after exploration | row + one concrete reason + SHA | nowhere; keep the "why not" |

Decline is a status, not deletion. The reason is the valuable part: it stops
the same idea being re-decided in three months.

## Format

Append rows to the table below with the next sequential `I-NNN` (never reuse
an ID). If an idea becomes a subsystem, record both IDs (`I-042 → S08`).

```markdown
| I-001 | 2026-11-25 | Idea in a few words | spark | — | — |
| I-002 | 2026-11-18 | Idea worked on for a week | explored → declined | One concrete, factual reason | RFC-001, 7f3a1c2 |
```

Rules:

- `spark` rows are one line. A same-day rejection still gets a line.
- `explored → declined` rows get exactly one sentence of *why* and the commit
  SHA of the best prototype. Git keeps the object reachable through the SHA,
  so delete the branch — do not keep twenty dead branches.
- Do not write an RFC for a declined idea.
- If the idea is accepted and expensive to reverse, write an RFC; once
  accepted, follow with a new ADR; then update the affected Sxx page.
- Review this file monthly (10 minutes). Check that every `declined` row has a
  reason and SHA. Never collapse old rows.

## Ledger

| ID | Date | Idea | Status | Why / next | Evidence |
|---|---|---|---|---|---|
| I-001 | 2026-11-26 | Adaptive auto-DSP reference chain driven by loudness / measurement analysis | explored | Needs review before commitment | RFC-004, #357 |
| I-002 | 2026-11-30 | Reusable KMP navigation, motion, reactive chrome & predictive-back module (`:streamify-navigation` -> S24) | accepted | Implemented in `streamify-modules/navigation/` | #355, S24 |
| I-003 | 2026-11-30 | Felicity-style item-level spring overscroll across lists | spark | Deferred out of #355 navigation module migration | — |
| I-004 | 2026-12-16 | Real-time multi-device playback continuity (`S29` Streamify Connect) & Sync v5 zero-loss remediation over Supabase Realtime | accepted | Phase 1 shipped; Phases 2–4 planned | RFC-010, S29 |

<!-- doc-verified-against: 0f4d4c91a6eff40fe9a97e719cf81fcaa79e6e6a -->
