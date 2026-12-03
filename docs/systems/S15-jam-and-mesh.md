---
id: S15
title: Jam & mesh
tier: feature
status: active
owner: jam
sources: [core/service/listenTogether/, server-rs/src/room/]
tests: []
---

# S15 — Jam & mesh

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Listen-together sessions, CRDT op encoding, PTP/clock sync and LAN broadcast.

## Does not own

- Playback transport (S06), identity (S18).

## Current truth

- Server room slice broadcasts; client `ListenTogetherSession` + `ListenTogetherPlaybackBridge` own Metrolist-compatible WebSocket room state and playback sync.
- `streamify-modules/jam/` (`StreamifyJamCoordinator`, `BlendGenerator`) was removed as unused dead code.

## Interfaces

- Coord → op encoding → server broadcast → peer apply.

## Decisions and specs

- Spec: [06_jam_distributed.md](../architecture/engines/06_jam_distributed.md)
- Spec: [JAM_ENGINE_SPEC.md](../architecture/JAM_ENGINE_SPEC.md)

## Known limits / debt

- Historical duplicate JNI symbols affected op identity; native bridge was removed.

## Refinement backlog

- Pin op encoding with golden vectors on the current Kotlin path.

<!-- doc-verified-against: 95e5be1437e0ce778e2078e8ae0a262a24423833 -->
