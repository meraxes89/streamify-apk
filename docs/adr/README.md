# Architecture Decision Records

This directory records the decisions that shaped Streamify's architecture.
Each ADR follows the MADR template with Nygard-style context: the forces in
play at decision time, the alternatives considered and rejected, and the
consequences accepted. ADRs are immutable once accepted; superseding a
decision requires a new ADR that links back.

| ADR | Decision | Status |
|---|---|---|
| [ADR-001](ADR-001-sovereign-rust-cpp-core-separation.md) | Sovereign Rust/C++ core separation | Accepted |
| [ADR-002](ADR-002-lock-free-spsc-ringbuffer.md) | Lock-free SPSC ringbuffer over the JVM heap | Accepted |
| [ADR-003](ADR-003-hybrid-sqlite-supabase-sync.md) | Hybrid SQLite WAL + Supabase sync | Accepted |
| [ADR-004](ADR-004-ioc-streamify-modules.md) | Inversion of control via streamify-modules | Accepted |
| [ADR-005](ADR-005-vivo-package-identity-and-oauth-resolution.md) | Vivo package identity, Web OAuth callback, and resilient update resolution | Accepted |
| [ADR-006](ADR-006-unified-hybrid-sync-v2.md) | Unified hybrid sync architecture v2 & schema alignment | Accepted |
| [ADR-007](ADR-007-user-graph-alignment-and-cross-device-continuity.md) | User graph alignment and cross-device continuity | Accepted |
| [ADR-008](ADR-008-server-contract-v4-and-sync-dataplane-hardening.md) | Server Contract v4 and sync data-plane hardening | Accepted (superseded by ADR-011) |
| [ADR-009](ADR-009-kotlin-only-audio-pipeline.md) | Kotlin-only audio pipeline | Accepted (supersedes ADR-001/002 for shipped audio) |
| [ADR-010](ADR-010-kmp-spatial-navigation-architecture.md) | KMP spatial navigation on a single NavHost (RFC-003) | Superseded by ADR-016 |
| [ADR-011](ADR-011-sync-v5-six-plane-architecture.md) | Sync v5 six-plane architecture (S11 / S22 / S23) | Accepted (supersedes ADR-008) |
| [ADR-012](ADR-012-sovereign-gpu-engine.md) | Sovereign GPU Engine capability matrix over Skia (Apple thermal/ProMotion/TBDR) | Accepted |
| [ADR-013](ADR-013-sovereign-gpu-beta-toggle.md) | Sovereign GPU Engine opt-in beta toggle and runtime diagnostics | Accepted |
| [ADR-014](ADR-014-home-brain-and-taste-core.md) | On-device HomeBrain personalization and TasteCore engine | Accepted |
| [ADR-015](ADR-015-sovereign-notification-architecture.md) | Sovereign zero-Firebase notification architecture (RFC-007) | Proposed |
| [ADR-016](ADR-016-streamify-navigation-module.md) | Reusable `:streamify-navigation` KMP module (RFC-006) | Accepted (supersedes ADR-010) |
| [ADR-017](ADR-017-server-rust-port.md) | 1:1 Rust port of the relay server (`server-rs/`) | Accepted |
| [ADR-018](ADR-018-spatial-navigation-polish.md) | Spatial navigation polish | Accepted |
| [ADR-019](ADR-019-server-driven-ui-platform.md) | Four-module SDUI platform with Ed25519 verification and native fallback | Accepted |
| [ADR-020](ADR-020-home-brain-affect-layer.md) | On-device HomeBrain affect layer with shadow-gated hedonic memory, session Peak-End, and Iso trajectory | Accepted |
| [ADR-021](ADR-021-anonymous-spotify-playlist-import.md) | Anonymous Spotify web-player retrieval for link import | Accepted (superseded by ADR-022) |
| [ADR-022](ADR-022-embed-first-spotify-playlist-import.md) | Embed-first Spotify playlist retrieval and concurrent track resolution | Accepted (supersedes ADR-021) |
| [ADR-023](ADR-023-core-patch-series-jiosaavn.md) | Ordered core patch series and default-on JioSaavn 320 kbps AAC provider | Accepted |
| [ADR-024](ADR-024-saavn-resolution-store-determinism.md) | Persistent JioSaavn resolution store and scored matcher parity | Accepted |
| [ADR-025](ADR-025-saavn-nonblocking-race-hot-swap.md) | Non-blocking JioSaavn race and zero-gap mid-playback hot-swap | Accepted |
| [ADR-026](ADR-026-saavn-verdict-store-v3-origin.md) | Versioned, origin-aware Saavn verdict store (saavn_attempt.db v3) | Accepted |
| [ADR-027](ADR-027-saavn-epoch-pending-hotswap.md) | Playback-epoch scoping and level-triggered pending hot-swap | Accepted |
| [ADR-028](ADR-028-saavn-active-playback-quality-badge.md) | Single-authority ActivePlaybackQuality badge (engine-published truth) | Accepted |
| [ADR-029](ADR-029-saavn-review-critical-fixes.md) | Review-driven critical fixes for the Saavn consolidation (0025–0027) | Accepted |
| [ADR-030](ADR-030-saavn-review-batch2.md) | Review batch 2 — transient error channel, epoch funnel, pending hygiene | Accepted |
| [ADR-031](ADR-031-saavn-issue-578-fixes.md) | Issue #578 fixes — paused/pre-READY swap races, badge settles, wiring tests | Accepted |
| [ADR-032](ADR-032-persistent-player-pool-and-dsp-sink.md) | Persistent 2-player pool, upstream DSP AudioSink, and 48 kHz Bluetooth output | Accepted |
| [ADR-033](ADR-033-vault-v3-storage-architecture.md) | Streamify Vault V3 zero-cost multi-tenant storage architecture | Accepted |
| [ADR-034](ADR-034-playback-contract-phase0-freeze.md) | Phase 0 playback contract freeze (`:streamify-playback-contract`) | Accepted |
| [ADR-035](ADR-035-vault-ui-foundation.md) | Vault UI foundation — TeleDrive `:ui` transplant into `:streamify-vault-ui` | Accepted |
| [ADR-036](ADR-036-plane-g-playlist-collaboration.md) | Plane G unified per-playlist aggregate sync & collaboration | Accepted |
| [ADR-037](ADR-037-s29-realtime-continuity-protocol.md) | S29 Real-Time Continuity Protocol & Sync v5 Watermarks | Accepted |
| [ADR-040](ADR-040-media-version-switch-coordinator.md) | Epoch-fenced per-track audio↔video switching (`MediaVersionSwitchCoordinator`) | Accepted |

## Format

```
# ADR-NNNN: <short title in the infinitive or noun form>
* Status: Proposed | Accepted | Superseded by ADR-NNNN
* Date: YYYY-MM-DD
* Verified against: <commit> (see staleness protocol below)

## Context       -- forces, constraints, measured evidence, alternatives rejected
## Decision      -- the change, with the concrete mechanisms chosen
## Consequences  -- positive, negative, and required follow-up work
## Compliance    -- how the decision is enforced in CI or code review
```

## Staleness protocol

Every authoritative document (each ADR, each directory README,
`docs/architecture/ARCHITECTURE.md`) carries an HTML comment pin:

```
<!-- doc-verified-against: 74e9b70440805d2b725cec64e88dd27cbe33952d -->
```

`scripts/verify_docs.py` enforces two rules with
`git merge-base --is-ancestor`:

1. A pin that is not an ancestor of `origin/main` is an error: the document
   references a commit that does not exist in the integration history.
2. A pin older than the tip of `origin/main` is reported as stale: code has
   advanced past the verification point and the document must be re-verified
   (and its pin moved) before or with the next change to the area it covers.

When you change code covered by a pinned document, re-verify the document's
claims against the new tree and update the pin in the same commit.

---
<!-- doc-verified-against: 74e9b70440805d2b725cec64e88dd27cbe33952d -->
