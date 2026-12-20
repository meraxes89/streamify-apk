# RFCs — proposals, not decisions

An RFC records a proposal before commitment: the problem, constraints,
options, cost, migration path and open questions. An RFC may be rejected.
An accepted RFC is followed by a new [ADR](../adr/README.md), which is
immutable. Keep rejected RFCs — the "why not" is the valuable part.

| ID | Title | Status | Decision | Owner |
|---|---|---|---|---|
| [RFC-001](RFC-001-sovereign-gpu-offload.md) | Sovereign direct GPU offload | Draft | — | Core engineering |
| [RFC-002](RFC-002-backend-cloud-graph.md) | Backend cloud graph / V4 schema + contract v3 | Draft for review | [ADR-008](../adr/ADR-008-server-contract-v4-and-sync-dataplane-hardening.md) (partial) | Backend architecture |
| [RFC-003](RFC-003-kmp-spatial-navigation.md) | KMP spatial navigation, predictive back & shared elements | Superseded by RFC-006 | [ADR-010](../adr/ADR-010-kmp-spatial-navigation-architecture.md) (HISTORICAL) | Core engineering |
| [RFC-004](RFC-004-adaptive-auto-dsp.md) | Adaptive auto-DSP reference chain | Draft | — | Core engineering / audio |
| [RFC-005](RFC-005-signed-release-policy-and-gates.md) | Signed release policy & capability-gated updates | Accepted | [#372](https://github.com/meraxes89/streamify-apk/issues/372) | Core engineering |
| [RFC-006](RFC-006-kmp-navigation-module.md) | `:streamify-navigation` KMP module boundary | Accepted | [ADR-016](../adr/ADR-016-streamify-navigation-module.md) | Core engineering |
| [RFC-007](RFC-007-sovereign-notifications.md) | Sovereign zero-Firebase notification architecture | Proposed | [ADR-015](../adr/ADR-015-sovereign-notification-architecture.md) | Core engineering |
| [RFC-008](RFC-008-vault-ui-foundation.md) | Vault UI foundation — adapt TeleDrive `:ui` (+ Findex/AdbFileManager donors) | Accepted | [ADR-035](../adr/ADR-035-vault-ui-foundation.md) | Vault UI team |
| [RFC-009](RFC-009-playback-core-and-stream-plan.md) | Pure-Kotlin Playback Core & Ahead-of-Time StreamPlan | Accepted | [ADR-034](../adr/ADR-034-playback-contract-phase0-freeze.md) | Core engineering / playback |
| [RFC-010](RFC-010-realtime-continuity-and-sync-v5.md) | Real-Time Multi-Device Continuity (`S29`) & Sync v5 Remediation | Accepted | — | Core engineering / sync |
| [RFC-011](RFC-011-dedicated-pr-analysis-service.md) | Dedicated PR analysis service (separate repo, cached local model) | Draft for review | — | Tooling / CI |

## Rules

- File an RFC when a change spans multiple [subsystems](../SYSTEMS.md), has
  materially different approaches, or needs explicit rejection on the record.
- Do **not** RFC a bug fix, a spark, or a decision already made — sparks go to
  [IDEA_LOG.md](../IDEA_LOG.md), decisions go to an ADR.
- Filenames are `RFC-NNN-short-title.md`; numbers are never reused.
- Status vocabulary: `Draft` → `In Review` → `Accepted` / `Rejected` /
  `Superseded by RFC-NNN`.
- New RFCs must be added to this table in the same PR.

Former paths `docs/BACKEND_ARCHITECTURE_RFC.md` and
`docs/architecture/GPU_DIRECT_DRIVER_OFFLOAD_RFC.md` are retired; both RFCs now
live only in this directory.

<!-- doc-verified-against: e154d9d12a7c95aa35ab581539c9545fcd262b8c -->
