# Streamify Blend (Plane H / v30) — Master Architecture

Streamify Blend (Plane H / v30) is designed as **six strictly decoupled, contract-driven subsystems** communicating exclusively through immutable versioned schemas, monotonic revision cursors, and deterministic state transitions.

To preserve maintainability across `streamify-apk`, the system enforces a **zero-patch boundary on `core/`** (keeping Room at v29 and isolating all client persistence inside a dedicated `:streamify-blend` KMP module and Sync-v5 stores) while reusing **Plane G** (`playlists`, `playlist_tracks`, `playlist_members`) solely as a dumb, read-only delivery transport.

---

## 1. System Topology & Data Flow

```mermaid
flowchart LR
    B1["B1: Taste Capsule & Feedback Isolation\n(:streamify-home-brain + composeApp adapter)"]
    ST["Supabase Storage\n(taste-capsules/{user_id}/v1.json.gz\n+ ml-artifacts/latest/voyager.hnsw)"]
    B2["B2: Blend Control Plane & Ledger\n(supabase/migrations/*_plane_h_blend.sql)"]
    B3["B3: Day-1 Deterministic KMP Assembler\n(:streamify-blend commonMain)"]
    B4["B4: Daily Global ML & Batch Refresh Engine\n(tools/blend-engine/ + .github/workflows/)"]
    B5["B5: Transport, Hydration & Doorbell Sync\n(:streamify-supabase PlaneHBlendClient + PlaylistSyncEngine)"]
    PG["Plane G Transport\n(playlists, playlist_tracks, playlist_members)"]
    B6["B6: Presentation, Multi-Avatar & Story Surface\n(composeApp LocalPlaylistScreen + PlaylistCollabComponents)"]

    B1 -->|"TasteCapsuleV1 (.json.gz)"| ST
    B1 -->|"upsert_taste_head(rev, sha256)"| B2
    B2 -->|"prepare_blend_assembly (signed URLs + blend_epoch)"| B3
    ST -->|"GET peers' capsules"| B3
    B3 -->|"BlendSlateV1 + commit_blend_slate(expected_blend_epoch)"| B2
    B2 -->|"Dirty capsules + active sessions"| B4
    ST -->|"GET capsules + voyager.hnsw"| B4
    B4 -->|"Batch BlendSlateV1[] + voyager.hnsw"| B2
    B4 -->|"Updated voyager.hnsw"| ST
    B2 -->|"Atomic track_index + playlist_tracks + head_seq"| PG
    PG -->|"PlaneGRealtimeClient doorbell -> snapshot"| B5
    B2 -->|"BlendSessionOverlay"| B5
    B5 -->|"Room rows + BlendSessionDto"| B6
    B6 -.->|"PlaybackOriginContext(BLEND)"| B1
```

---

## 2. The Six Decoupled Subsystems

| ID | Subsystem Name | Physical Location in Repo | Single Responsibility | Zero-Knowledge Boundary (What It Must NEVER Know) |
|---|---|---|---|---|
| **B1** | Taste Capsule & Feedback Isolation | `:streamify-home-brain` + `composeApp/.../brain/adapter` | Distills `TasteSnapshot` + `DiscoveryRingBuffer` into a canonical, privacy-bounded `TasteCapsuleV1`; quarantines Blend playback signals from polluting solo taste. | Knows nothing about Supabase, friends, Plane G playlists, or group blending math. |
| **B2** | Blend Control Plane & Ledger | `supabase/migrations/*_plane_h_blend.sql` | Owns Blend lifecycle, 2–5 member caps, `member_set_hash` 1-per-group uniqueness, `blend_epoch` optimistic fencing, and hard immutability locks on playlists. | Never executes recommendation math, vector search, or JSON taste parsing. |
| **B3** | Day-1 Deterministic KMP Assembler | `:streamify-blend` (new pure `commonMain` KMP module) | Pure functional Kotlin engine `f(capsules, seed, history) -> BlendSlateV1`. Executes `<300ms` cold-start assembly on invite accept or member join/leave (`2 -> 5`). | Pure state machine: zero direct Ktor/Room/UI calls; receives pre-fetched capsules and returns an immutable slate DTO. |
| **B4** | Daily Global ML & Batch Refresh Engine | `tools/blend-engine/` (Python 3.12 + `uv`) + `.github/workflows/` | Trains cross-user 64D ALS embeddings, builds in-memory `voyager` HNSW, runs Optimal Transport Match %, applies 3-day fatigue decay, and batch-commits active Blends. | Never talks to client devices directly; interacts solely with Storage Buckets and Postgres bulk staging RPCs. |
| **B5** | Transport, Hydration & Doorbell Sync | `:streamify-supabase` (`PlaneHBlendClient`) + `PlaylistSyncEngine` | Bridges `BlendSlateV1` into Plane G `playlist_tracks` + `track_index` atomic seeding (eliminating "Synced Track" placeholders) and wires `PlaneGRealtimeClient` pings. | Treats the 50-track list as an opaque ordered payload; never alters track ranking or attribution rules. |
| **B6** | Presentation, Multi-Avatar & Story Surface | `composeApp/.../ui/screen/library/` & `PlaylistCollabComponents` | Renders read-only Blend chrome, Match % + pairwise group Story headers, overlapping 1–5 `UserAvatar` badges via `AddedByUi`, and local track-veto actions. | Zero business logic or math; renders purely from Plane G Room rows joined with cached `BlendSessionDto`. |

---

## 3. System-Wide Architectural Invariants & Conventions

To guarantee that a KMP phone running `B3` on Day 1 and a GitHub Actions runner running `B4` on Day 2 never corrupt state, drift in schema, or produce non-reproducible rankings, all six subsystems adhere to seven hard conventions:

### Convention 1: Pure Functional Determinism (Seeded PRNG & Canonical Tie-Breaking)

Every step in both `B3` (Kotlin) and `B4` (Python) must be a pure deterministic function of its inputs:

$$\text{Slate} = \mathcal{F}\big(\{\text{Capsule}_{u_1}, \dots, \text{Capsule}_{u_k}\},\; \text{ImpressionHistory},\; \text{EpochSeed}\big)$$

- **Seed Derivation:** `EpochSeed = SHA256(playlist_id || utc_date_yyyy_mm_dd || member_set_hash)[0..7]`.
- **Tie-Breaking Rule:** Every floating-point score is quantized to `1e-6` (`round(score * 1_000_000)`) before sorting, with ties broken strictly by ASCII lexicographical comparison of `videoId` (`COLLATE "C"`), matching `ScoringKernel.kt`. Given identical capsules and date seed, two test runs anywhere produce the exact same 50 tracks in the exact same order.

### Convention 2: Monotonic CAS Fencing (`blend_epoch`)

Because both client devices (Day-1 invite accept, 3rd-member join, dormant wakeup) and GitHub Actions (daily `03:30 UTC` cron) can write slates, all writes to a Blend are fenced by a monotonically increasing `blend_epoch BIGINT`:

- Every write RPC (`commit_blend_slate`, `apply_daily_blend_batch`) requires `expected_blend_epoch`.
- If User C joins a `{A, B}` Blend at `03:30:02 UTC` while GitHub Actions is mid-flight computing `{A, B}` at `epoch = 4`, User C's join bumps `blend_epoch` to `5` and updates `member_set_hash`. When GitHub Actions attempts to commit `epoch = 4 -> 5`, Postgres rejects that stale row via `WHERE blend_epoch = expected_blend_epoch` (zero clobbering).

### Convention 3: Canonical Identity & Pre-Seeded Metadata Contract

- **Track Identity:** Globally standardized as bare 11-char YT `videoId` (`^[A-Za-z0-9_-]{11}$`) on wire and in capsules, normalized to `yt:<videoId>` inside Plane D `track_index`. JioSaavn remains strictly a client-local playback stream resolver.
- **No Unhydrated IDs Across Boundaries:** Neither `B1` (`TasteCapsuleV1`) nor `B3`/`B4` (`BlendSlateV1`) is ever permitted to emit a bare `videoId` without its companion `TrackSeedMeta(title, artistName, durationSec, thumbUrl)`. Committing a Blend slate atomically upserts missing stubs into `track_index` (`authority = 50`) so `get_tracks_batch` succeeds in `0ms` for all participants.
- **Group Identity:** `member_set_hash = encode(sha256(array_to_string(sort(member_uuids::text[]), '|')::bytea), 'hex')`, where `2 <= count <= 5`.

### Convention 4: Versioned Wire Contracts (`schema_version` Envelope)

Every cross-subsystem blob stored in Supabase Storage or Postgres JSONB carries an explicit integer `v` header and uses `snake_case` keys with `ignoreUnknownKeys = true`:

- **`TasteCapsuleV1` (`v = 1`):** Stored at `taste-capsules/{user_id}/v1.json.gz`. Immutable once uploaded; identified by `(capsule_rev BIGINT, capsule_sha256 TEXT)` in `public.user_taste_heads`.
- **`BlendOverlayV1` (`v = 1`):** Stored in `public.blend_sessions` (`story_payload` + `track_attributions` + `pairwise_scores`).
- **Forward-compatibility rule:** `B4` (Python) supports reading `v1..vN` capsules simultaneously so older APK installs never break nightly refreshes when newer APKs add fields.

### Convention 5: Single-Writer Immutability & Oplog Compaction

- `public.playlists.playlist_kind = 'blend'` turns Plane G into a server-fenced read-only projection: `push_playlist_ops`, `sync_push_v5`, and `set_member_role` reject all user-initiated track/title/role mutations—including from `playlists.user_id` (the creator).
- Every slate commit assigns deterministic fixed-width Base62 sort keys (`"A00"` through `"A49"`), sets `playlist_tracks.added_by` to `contributors[0]` (primary contributor UUID for Room v29 compatibility), bumps `playlists.head_seq`, and truncates prior `playlist_oplog` rows for that `playlist_id`—forcing clients onto Plane G's built-in `SEQ_EXPIRED -> pull_playlist_snapshot` fast path (zero unbounded oplog growth).

### Convention 6: Strict Feedback-Loop Quarantine

- Playback events carry `PlaybackOriginContext(playlistId, playlistKind)`.
- Any stream where `playlistKind == BLEND` enters `B1` (`home-brain`) with `QuarantineTier.SOCIAL_BLEND`:
  - `Played` and `Skipped` signals are dropped from `TasteReducer` and `coPlayEdges` (preventing a friend's genres from mutating solo `home-brain` weights).
  - Explicit high-agency actions taken by the user on a Blend track (`Liked`, `PlaylistAdded` to a personal playlist, or `VetoedTrack`) pierce quarantine and update `TasteReducer` normally.

### Convention 7: Zero `core/` Patch Policy

- `core/` remains untouched at patch `0042` (Room v29).
- All new client domain logic lives in `:streamify-blend` (`streamify-modules/blend`), Supabase RPC bindings in `:streamify-supabase` (`v5/PlaneHBlendClient.kt`), local overlay caching in Sync-v5's JSON/DataStore persistence seam, and UI extensions in `composeApp`.

---

## 4. Contract Matrix Between Subsystems

| Producer → Consumer | Artifact / Interface | Transport | Cadence & SLA |
|---|---|---|---|
| **B1 → Storage / B2** | `TasteCapsuleV1` (`.json.gz`) + `upsert_taste_head(rev, sha256)` | Supabase Storage PUT + PostgREST RPC | Debounced: max `1x` per `12h` on significant `TasteSnapshot.cursor` delta, or immediately pre-invite/join. |
| **B2 → B3** | `BlendBootstrapBundle` (member profiles + short-lived signed URLs to peers' capsules + `blend_epoch`) | `prepare_blend_assembly` RPC | Synchronous on invite accept / member join (`<80ms`). |
| **B3 → B2 / B5** | `BlendSlateV1` (50 ordered tracks + attributions + Match % + Story + track metadata seeds) | `commit_blend_slate` RPC (`expected_blend_epoch`) | Synchronous on Day-1 / member change / dormant wake (`<300ms` end-to-end). |
| **B2 / Storage → B4** | Dirty `TasteCapsuleV1` blobs (`rev > cached_rev`) + active `blend_sessions` (`last_opened < 21d`) + cached `voyager.hnsw` | Direct Postgres TCP `SELECT` + Async Storage `GET` + `actions/cache` | Daily scheduled GitHub Action (`03:30 UTC`). |
| **B4 → B2 / B5** | Batch `BlendSlateV1[]` + updated `ml-artifacts/latest/voyager.hnsw` | Postgres TCP `COPY` into temp staging + `private.apply_daily_blend_batch()` | Daily atomic commit (`<3s` DB transaction time). |
| **B5 → B6** | Room `pair_song_local_playlist` (via Plane G snapshot) + `BlendSessionOverlay` (via `PlaneHBlendClient`) | `PlaneGRealtimeClient` doorbell ping → `PlaylistSyncEngine` + Koin `BlendViewModel` | Instant live push when open; `<150ms` catch-up on screen open. |

---

## 5. Deep-Dive & Implementation Sequence

1. **Subsystem B1 (`TasteCapsuleV1` & `home-brain` Feedback Quarantine):** Exact JSON schema, byte-budget pruning, inline ring-buffer candidate selection, and threading `PlaybackOriginContext` through `SharedViewModel -> PlaybackBrainObserver`.
2. **Subsystem B2 & B5 (Supabase Plane H Schema, Locks, RPCs & Plane G Doorbell):** Full Postgres DDL, `member_set_hash` 2–5 member state machine (create/join/redirect/leave), `push_playlist_ops` immutability lock, `SEQ_EXPIRED` compaction, and wiring `PlaneGRealtimeClient`.
3. **Subsystem B3 (`:streamify-blend` KMP Day-1 Deterministic Engine):** Pure Kotlin math for 2–5 user sub-cluster matching, live YTM `RDAMVM` low-overlap bridge injection, Maximize-Joy quota allocation, and BPM/energy sequencing.
4. **Subsystem B4 (GitHub Actions `uv` Python ML & Daily Batch Worker):** Sparse matrix construction, `implicit` 64D ALS training, `voyager` HNSW indexing, `pot` Wasserstein Match %, 3-day impression fatigue, and `psycopg` bulk `COPY` commit.
5. **Subsystem B6 (Compose UI, Multi-Avatar `AddedByUi` & Group Story Header):** Read-only `LocalPlaylistScreen` mode, 1–5 overlapping `UserAvatar` badges, pairwise Match % switcher for 3–5 friends, and "Hide from Blend" veto flow.

<!-- doc-verified-against: c4beb159b730fd656233b51afbcc486cce64e800 -->
