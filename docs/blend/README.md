# Streamify Blend (Plane H / v30) Documentation

This directory holds the architecture, wire contracts, and subsystem specifications for **Streamify Blend (Plane H / v30)**.

## Documents

- [ARCHITECTURE.md](ARCHITECTURE.md) — System topology, six decoupled subsystems (`B1`–`B6`), seven system-wide architectural invariants, and inter-subsystem contract matrix.
- Subsystem deep-dives:
  - [B1-taste-capsule-and-quarantine.md](B1-taste-capsule-and-quarantine.md) — `TasteCapsuleV1` schema, distillation, `SOCIAL_BLEND` quarantine, and host export coordinator
  - [B2-B5-plane-h-control-and-transport.md](B2-B5-plane-h-control-and-transport.md) — Plane H Postgres ledger, RLS, CAS RPCs, `PlaneHBlendClient`, and `PlaylistSyncEngine` doorbell/hydration hooks
  - [B3-day1-deterministic-assembler.md](B3-day1-deterministic-assembler.md) — `:streamify-blend` pure KMP deterministic engine, 5-modal Match %, Sainte-Laguë quota, acoustic sequencing, and `BlendAssemblyCoordinator`
  - [B4-daily-ml-batch-engine.md](B4-daily-ml-batch-engine.md) — `tools/blend-engine/` Python 3.12 + `uv` daily ML (64D ALS, `voyager` HNSW, `pot` OT) & Supavisor batch worker
  - [B6-presentation-and-story-ui.md](B6-presentation-and-story-ui.md) — `composeApp` M3 Expressive UI, multi-avatar `AddedByUi`, `BlendStoryModal`, optimistic veto, `GzipCodec`, and Koin DI wiring

<!-- doc-verified-against: d4dc90d3c4b6882600e6509eb50c62cbf4a0c6b4 -->
