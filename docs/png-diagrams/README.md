# PNG architecture diagrams

A coherent, future-proof set of whiteboard-style architecture diagrams for
Streamify, rendered as high-resolution PNGs (≈3280×2000 px, 2× device scale,
text ≥16 CSS px). They express **durable structure and boundaries** — labelled
with stable capabilities and `Sxx` subsystem IDs — not today's file names,
versions, or implementation details.

## How to read these

Every diagram follows one visual grammar:

| Shape | Meaning |
|---|---|
| Rounded card (teal border) | a capability inside Streamify, with its `Sxx` ID chip |
| Cylinder (sand border) | a data store; badges mark authority (SOURCE OF TRUTH vs SYNC PEER) |
| Slate border | platform-specific or server-owned component |
| Dashed grey border | an external system (user of trust, not part of the repo) |
| Dashed teal border + `EXTENSION POINT` / `ADDITIVE` tag | planned or optional capability — adding it later won't invalidate the image |
| Dotted border | an **inference** (something we concluded, not a documented fact) — also flagged in the table below |

Each image carries a title that states the takeaway, a one-sentence summary,
a legend bottom-left, and a `Source:` footer with an as-of date. Arrows are
labelled with verbs; the only dates, versions, or identifiers appear in those
footers — never in the diagram bodies.

Framing follows the **C4 model** (context / container / component views for
diagrams 01–03 and 09) and **arc42's** "one view answers one question"
organization; readability heuristics (zero-overlap layout, dual-coded
shape+colour semantics, swimlanes for boundaries, labelled edges) were applied
throughout. No tooling or dependencies were added to this repository — see the
regeneration note.

## Index

| File | Diagram / takeaway | Primary sources | Key assumptions or inferences |
|---|---|---|---|
| [01-system-context.png](01-system-context.png) | **The device owns the library; the cloud only relays media and mirrors state.** Clients, the Fastify relay and Supabase inside the boundary; YouTube Music, import sources, OAuth provider, peers and release channel outside. | [../SYSTEMS.md](../SYSTEMS.md) · [../systems/S21-server.md](../systems/S21-server.md) · [../systems/S22-supabase.md](../systems/S22-supabase.md) · [README](../../README.md) | Documented fact, worth calling out: the server has **no Supabase dependency** — clients reach the database directly. |
| [02-kmp-source-sets.png](02-kmp-source-sets.png) | **One shared core, five thin shells — platforms differ only at the edges.** commonMain core, platform shells, upstream core as external submodule, extension modules at the composition seam. | [../architecture/ARCHITECTURE.md](../architecture/ARCHITECTURE.md) §1 · [../adr/ADR-004-ioc-streamify-modules.md](../adr/ADR-004-ioc-streamify-modules.md) · [../systems/S01-android-shell.md](../systems/S01-android-shell.md)–[S05](../systems/S05-ios-framework-target.md) | The grouping of capabilities into the shared-core card is our synthesis; module/Gradle names are deliberately not shown. |
| [03-layer-boundary-map.png](03-layer-boundary-map.png) | **Dependencies point one way: shells → presentation → engines → data → platform interfaces.** All 23 subsystems placed by tier; cloud and relay are side planes, not layers. | [../SYSTEMS.md](../SYSTEMS.md) · [README](../../README.md) layer map · [../systems/](../systems/) | The five-band grouping is our synthesis of the README's three-layer map and the Sxx tiers; it is a reading, not a transcription. |
| [04-playback-audio-dataplane.png](04-playback-audio-dataplane.png) | **One audio seam, two kernels: Kotlin/Media3 on Android, libmpv + ffmpeg on desktop.** One shared DSP settings model drives both; output selection stays with the player. | [../systems/S06-playback-engine.md](../systems/S06-playback-engine.md)–[S09](../systems/S09-audio-output-and-hal.md) · [../adr/ADR-009-kotlin-only-audio-pipeline.md](../adr/ADR-009-kotlin-only-audio-pipeline.md) | None — the retired native DSP core is deliberately not drawn (see omissions). |
| [05-stream-resolution-pipeline.png](05-stream-resolution-pipeline.png) | **Cache first, race second: a tiered fallback ladder resolves every track** behind a shared client/server contract; only a canonical identity match yields a playable URL. | [../systems/S12-stream-resolution.md](../systems/S12-stream-resolution.md) · [../architecture/engines/01_stream_resolution.md](../architecture/engines/01_stream_resolution.md) (lineage) · [server-rs README](../../server-rs/README.md) | The tier ladder is a **logical abstraction** of the documented extraction tiers (the engine spec predates the native retirement), not a 1:1 map of current code. |
| [06-local-first-sync.png](06-local-first-sync.png) | **Local Room is the source of truth; the cloud is a durable ledger, not the authority.** Outbox → batched push → cursor pull → guarded apply, with LWW conflict resolution. | [../systems/S10-local-persistence.md](../systems/S10-local-persistence.md) · [../systems/S11-sync-engine.md](../systems/S11-sync-engine.md) · [../systems/S22-supabase.md](../systems/S22-supabase.md) · [../adr/ADR-003-hybrid-sqlite-supabase-sync.md](../adr/ADR-003-hybrid-sqlite-supabase-sync.md) · [hybrid sync doc](../../supabase/HYBRID_SYNC_ARCHITECTURE.md) | Authority model is documented verbatim ("stores, does not decide client state"). |
| [07-sync-six-planes.png](07-sync-six-planes.png) | **Sync v5 splits one changelog into six decoupled planes** so each evolves without touching the others; local-first authority is unchanged. | [../adr/ADR-011-sync-v5-six-plane-architecture.md](../adr/ADR-011-sync-v5-six-plane-architecture.md) · [contract manifest](../contracts/sync-contract-v5.json) · [../systems/S11-sync-engine.md](../systems/S11-sync-engine.md) · [../systems/S22-supabase.md](../systems/S22-supabase.md) | **Inference (dotted card):** ADR-011 is still marked *Proposed* although the planes and migrations are present in the tree — the operative architecture is v5. The legacy v4 engine running on server shims during cutover is documented. |
| [08-sync-convergence-sequence.png](08-sync-convergence-sequence.png) | **Push never advances the pull cursor — convergence is deterministic.** Write local → drain outbox → batched push (per-op status) → cursor pull → guarded apply; LWW ties break by (HLC, device). | [../adr/ADR-008-server-contract-v4-and-sync-dataplane-hardening.md](../adr/ADR-008-server-contract-v4-and-sync-dataplane-hardening.md) · [../adr/ADR-011-sync-v5-six-plane-architecture.md](../adr/ADR-011-sync-v5-six-plane-architecture.md) · [../systems/S11-sync-engine.md](../systems/S11-sync-engine.md) | Message-level detail is contract-level by design: RPC names are deliberately omitted so the diagram survives renaming. |
| [09-server-modular-monolith.png](09-server-modular-monolith.png) | **One Fastify process, six vertical slices, and a boot gate that fails closed.** The browser bundle only boots when every file hash and the Merkle root verify; no microservices, no Redis. | [../systems/S21-server.md](../systems/S21-server.md) · [server-rs README](../../server-rs/README.md) · [ADR-017](../adr/ADR-017-server-rust-port.md) | Historical diagram of the six slices (auth, catalog, lyrics, thumb, stream, room), now implemented in `server-rs/`. |
| [10-jam-mesh-sessions.png](10-jam-mesh-sessions.png) | **The host coordinator owns the session; the server only broadcasts.** CRDT ops fan out through the room relay; a TTL lease with epoch fencing decides hosting; a monotonic clock keeps peers in lockstep. | [../systems/S15-jam-and-mesh.md](../systems/S15-jam-and-mesh.md) · [JAM engine spec](../architecture/JAM_ENGINE_SPEC.md) · [engine 06](../architecture/engines/06_jam_distributed.md) (lineage) | Lease/succession mechanics are drawn from the jam deep spec at contract level; the Rust-side implementation in that spec is retired lineage. |
| [11-ingestion-and-catalogue.png](11-ingestion-and-catalogue.png) | **Every source normalises into one local catalogue.** Importers land external exports in the local library; the catalog slice answers queries; Plane D hydrates trust-tiered metadata on pull. | [../systems/S17-ingestion-and-importers.md](../systems/S17-ingestion-and-importers.md) · [../systems/S13-search-and-catalog.md](../systems/S13-search-and-catalog.md) · [../systems/S22-supabase.md](../systems/S22-supabase.md) · [ADR-011](../adr/ADR-011-sync-v5-six-plane-architecture.md) (Plane D) | None — trust tiers (stub → hint → inferred → verified) are documented. |
| [12-lyrics-and-alignment.png](12-lyrics-and-alignment.png) | **Plain lyric sheets leave as word-timed bytecode.** Compile → align (clock + output-latency offset) → provenance-marked render on the Compose canvas. | [../systems/S14-lyrics-and-alignment.md](../systems/S14-lyrics-and-alignment.md) | The documented limit (latency model only partly wired) is drawn as a note, not hidden. |
| [13-identity-trust-release.png](13-identity-trust-release.png) | **Trust is layered: OS keystores hold tokens, signed manifests gate updates.** PKCE sessions per platform; enforcement bites only at the online-streaming boundary — offline downloads always play (zero lockout). | [../systems/S18-identity-and-trust.md](../systems/S18-identity-and-trust.md) · [../systems/S20-update-and-announcements.md](../systems/S20-update-and-announcements.md) · [ADR-005](../adr/ADR-005-vivo-package-identity-and-oauth-resolution.md) · [RFC-005](../rfc/RFC-005-signed-release-policy-and-gates.md) | The Vivo package-identity exception is documented; the pending fails-closed Ed25519 verification on iOS/web is marked as a dashed extension. |
| [14-decision-map.png](14-decision-map.png) | **Decisions supersede forward, never backwards.** Audio lineage (ADR-001/002 → ADR-009), sync lineage (ADR-003 → … → ADR-011), navigation (superseded), standing decisions, open proposals, idea funnel. | [adr index](../adr/README.md) · [rfc index](../rfc/README.md) · [IDEA_LOG](../IDEA_LOG.md) | Statuses come from the indexes; the ADR-011 status-lag inference (see 07) is marked on the card. |

Reading order is the table order: context first (01), structure (02–03),
the two data planes (04–08), the supporting services (09–13), and the
decision records that explain *why* (14).

## Regeneration note

The PNGs were rendered once with an **ephemeral, out-of-repo renderer**
(Playwright + Chromium screenshotting hand-authored HTML/CSS/SVG at 2× device
scale, in the C4/arc42 framing cited above). No generator code, no new
dependencies, and no build steps were added to this repository — the images
are the artifact of record. To change a diagram, either edit this folder's
image set in a follow-up PR or regenerate externally and replace the files;
the visual grammar above is the contract that keeps the set coherent.

## Deliberately omitted as historical

The `rust/` workspace and the `native/` C++20 DSP layer were **removed**
(commit `50b937f7`, [ADR-009](../adr/ADR-009-kotlin-only-audio-pipeline.md));
prose in [ARCHITECTURE.md](../architecture/ARCHITECTURE.md) and engine spec 02
still describes them as lineage. They are **not drawn** anywhere in this set —
diagram 04 marks the omission explicitly. Likewise not drawn: PowerSync
(vendored as a skill, never adopted — S11 uses its own sync engine), the
retired 512-d CLAP/ONNX embedding lane (superseded by the
[acoustic embedding contract](../architecture/acoustic_embedding_contract_v1.md)),
and the removed spatial-navigation beta (ADR-010 / RFC-003, superseded — shown
only as lineage in diagram 14). Honesty over completeness: nothing in these
images invents a component that the documentation does not describe.
<!-- ci-status-refresh -->
