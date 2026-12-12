---
id: S15
title: Jam & mesh
tier: feature
status: removed
owner: jam
sources: [core/service/listenTogether/, server-rs/src/room/]
tests: []
---

# S15 — Jam & mesh

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).
>
> **STATUS: removed.** The Jam engine described by the specs below (Rust jam
> crates, Kalman PLL, CmRDT queue, 48-byte JamOp wire, succession/Death Pivot)
> was never wired into this tree's product code, and the last Kotlin
> remnant — `streamify-modules/jam/` (`StreamifyJamCoordinator`,
> `BlendGenerator`) — was removed as unused dead code (see the CHANGELOG
> "Remove Unused `:streamify-jam` Module (`S15`)" entry, unreleased section,
> and the retired native core removal at `50b937f7` / ADR-009). The specs
> [06_jam_distributed.md](../architecture/engines/06_jam_distributed.md) and
> [JAM_ENGINE_SPEC.md](../architecture/JAM_ENGINE_SPEC.md) are HISTORICAL.
> Live listen-together today is plain WebSocket room sync (see "Current truth").

## Owns (historical)

- Listen-together sessions, CRDT op encoding, PTP/clock sync and LAN broadcast.

## Does not own

- Playback transport (S06), identity (S18).

## Current truth

- The only live listen-together surface is the Metrolist-compatible client
  protocol in `core/service/listenTogether/` (`ListenTogetherSession`,
  `ListenTogetherClient`, `MessageCodec`, `ServerClock`) plus the server-side
  room relay in `server-rs/src/room/` — WebSocket room state and playback
  sync, no CRDT/Jam op encoding, no mesh, no server-side jam SQL (the
  `supabase/sql/jam_lease.sql` / `jam_rpc.sql` files are historical).
- No `jam/` directory exists under `streamify-modules/` and no Jam code
  exists in `composeApp/`; Jam VMs/UI are gone with the module removal.
- `fixtures/jam_golden_vectors.json` and
  `scripts/generate_jam_golden_vectors.py` pin the retired Rust/Kotlin wire
  format and are retained only as lineage records for the historical specs.

## Interfaces

- `ListenTogetherClient` ⇄ server room WebSocket ⇄ peer apply (Metrolist
  message codec; see S17 for the import side).

## Decisions and specs

- Spec (HISTORICAL): [06_jam_distributed.md](../architecture/engines/06_jam_distributed.md)
- Spec (HISTORICAL): [JAM_ENGINE_SPEC.md](../architecture/JAM_ENGINE_SPEC.md)
- Successor for live behaviour: [S06 playback](S06-playback-engine.md),
  [S21 server](S21-server.md) room relay, and the
  `core/service/listenTogether/` protocol.

## Known limits / debt

- Historical duplicate JNI symbols affected op identity; the native bridge
  was removed with the retired native core (ADR-009).

## Refinement backlog

- None for the removed Jam engine. Listen-together backlog lives with S06/S21
  (server clock calibration, reconnect/resubscribe hardening).

<!-- doc-verified-against: 3f7d99b593bd1164e92fafad5c819d5711e037a9 -->
