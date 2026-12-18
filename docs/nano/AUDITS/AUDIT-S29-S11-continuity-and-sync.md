# AUDIT — S29 Real-Time Continuity ("Connect") + S11 Hybrid Sync Engine

**Repo:** `meraxes89/streamify-apk` @ `a1adf17` · **Submodule:** `maxrave-dev/core` @ `8413a25` + `patches/core/0001–0043` applied
**Scope:** `streamify-modules/continuity/` (ConnectSessionCoordinator, PlaybackCommandArbitrator, FractionalQueueEngine, CoordinatorLock), `streamify-modules/supabase/` (SupabaseRealtimeClient, PlaneC/PlaneG clients, SupabaseRpcExecutor), `composeApp/.../continuity/` (ConnectPlaybackBridge, PlaybackGateway, PlaybackSurfaceRouter), `supabase/migrations/` (48 files, 20,625 lines), plus the adjacent writers (WrappedSoundtrackCoordinator, VaultPlaybackQuarantineCoordinator, ListenTogether, S11 plane coordinators).
**Governing docs read:** RFC-010, ADR-036, ADR-037, ADR-011, S29/S11/S21/S22 system pages.

---

## 0. Executive Summary

S29/S11 is the most *remediated* area of the codebase — four hardening passes in three days (2026-12-16 → 12-18) are visible in both the code and the docs, and the core protocol is closer to Spotify Connect than anything else in this repo: epoch-fenced CAS claims on a single authoritative row, causal command tokens, dead-reckoned playheads with an NTP-filtered clock, and a pure-KMP continuity module that keeps `core/` clean. `ConnectSessionSimulationTest` and friends are exactly the right shape.

But the audit thesis holds, in three places:

1. **The lease is not exclusive where it matters.** The `claim_active_playback_epoch` CAS is well-fenced, but `heartbeat_presence_v2` — a *different* writer of the same `user_playback_handoff` row — bumps `handoff_epoch` with no CAS at all. And on the client, the "single chokepoint" (`PlaybackGateway`) is one `@Volatile` field and two known bypass writers away from being advisory. Five-plus writers still converge on `MediaPlayerHandler`, which (per the S06 report) has no command log, no causal ordering, and an async transport.
2. **The first-party control plane is split across duplicate realtime clients with different liveness models.** Supabase Realtime (Phoenix v2, 4s watchdog, JWT rotation) and a second hand-rolled Phoenix client for Plane G (no watchdog, no JWT rotation).
3. **The durable layer has a live time bomb:** `maintain_sync_v5_partitions` is defined, hardened, granted to `service_role` — and never scheduled. After 2027-03 everything lands in a DEFAULT partition the drop loop's regex will never match.

S11 itself is directionally clean: its v5 planes never write to the player, the outbox/echo-suppression design (`SyncWriteGuard`, HLC tie-breaks, dead-letter quarantine) is textbook. The S29/S11 boundary is well-drawn. The problems are at the *edges* — the server's trigger fan-out, the client writers outside the gateway, and the duplicated first-party realtime clients.

---

## 1. Fragility & Anti-Engineering Inventory

### P0 — Multi-writer races, split-brain, data-integrity

#### P0-1. `heartbeat_presence_v2` performs an *unfenced* epoch bump on the handoff row — any device can steal the epoch from the CAS claimant

- `supabase/migrations/20261201000300_v5_plane_c_presence_and_fleet.sql:544-574`
  ```sql
  ON CONFLICT (user_id) DO UPDATE SET
      ...
      handoff_epoch  = CASE
          WHEN user_playback_handoff.device_id IS DISTINCT FROM EXCLUDED.device_id
            OR user_playback_handoff.track_id IS DISTINCT FROM EXCLUDED.track_id
            OR user_playback_handoff.source_context IS DISTINCT FROM EXCLUDED.source_context
            OR user_playback_handoff.source_id IS DISTINCT FROM EXCLUDED.source_id
          THEN user_playback_handoff.handoff_epoch + 1
          ELSE user_playback_handoff.handoff_epoch
      END,
  ```
- The entire point of `claim_active_playback_epoch` (`20261216000300_s11_s29_watermarks_and_partitions.sql:448-486`, `SELECT … FOR UPDATE`, expected-epoch `CONFLICT`) is that epoch transitions go through one fenced gate. The heartbeat path — called by any device with a live lease — silently increments the same epoch whenever its payload differs from the current row.

**Failure mode:** phone is ACTIVE_SPEAKER; user backgrounds it but the lease (45s TTL, 25s heartbeat cadence) is still live; user starts playback on desktop, which claims the epoch; phone's next heartbeat carries a different `track_id` → epoch bumps again *without a claim*. Now controllers holding the new epoch see `CONFLICT`/stale rows, `checkpoint_active_playback` writes from the true speaker are rejected with `STALE_EPOCH` (`20261217000000_s29_checkpoint_active_playback.sql:50-70`), and `onAuthoritativeHandoffRow` (`ConnectPlaybackBridge.kt:576-581`) fans an epoch the coordinator never minted. This is a classic split-brain introduced by the *older* Plane C RPC that the newer S29 protocol forgot to defuse. The fix is one line of intent: heartbeats must never write `user_playback_handoff` epoch (or must take the same CAS parameters).

#### P0-2. `PlaybackGateway` is a partial chokepoint: two known bypass writers mutate the local player while `CONTROLLER`

- `composeApp/.../viewModel/LocalPlaylistViewModel.kt:1110` — `mediaPlayerHandler.loadMoreCatalog(fullTracks.toArrayListTrack(), true)` with no gateway branch.
- `composeApp/.../ui/screen/player/NowPlayingScreen.kt:787-791` — `mediaPlayerHandler.swap(from, to)` / `removeMediaItem(index)` called directly from the composable.
- The gateway exists precisely so "`ConnectRole.CONTROLLER` never starts local audio" (S29 doc, line 44). These two sites bypass it, so a user reordering the Now Playing queue while their phone controls the TV speaker mutates the *local* player — resurrecting local audio, desynchronizing the remote queue view, and (per `ConnectPlaybackBridge.kt:644-654`) triggering the CONTROLLER watchdog's pause-then-remote-PLAY churn.
- The gateway itself is also racy by construction: `composeApp/.../continuity/router/PlaybackGateway.kt:32-57` — a `@Volatile pendingQueueData` staging slot checked with `isRemoteControlling` (a getter reading `surfaceRouter.isControllingNow`), then awaited suspend calls, then fall-through to local if `routed == false`. Role can flip mid-call; the staged queue is dropped or applied on a stale device id (`activeDeviceId == surfaceRouter.currentActiveDeviceId` check narrows but does not close this — the check and the use are not atomic).

#### P0-3. `WrappedSoundtrackCoordinator` is a playback writer with no Connect quarantine — a guaranteed echo storm during Wrapped sessions

- `composeApp/.../wrapped/audio/WrappedSoundtrackCoordinator.kt:27-43` — its bridge maps `pause()` to `mediaPlayerHandler.onPlayerEvent(PlayerEvent.PlayPause)` on the shared player; `:78-93` `enterWrappedSession()` hard-pauses main playback (`wasMainPlaying` snapshot); `:185-217` `exitWrappedSession()` resumes.
- The S29 quarantine air-gap covers only `VAULT_PRIVATE` and active `ListenTogether` rooms (`ConnectPlaybackBridge.kt:541-556`). Wrapped is not in the list.
- Consequences: an ACTIVE_SPEAKER phone entering its Wrapped session pauses the *main* player → the bridge's hardware observers read it as a local pause → `STATE_SYNC` "paused" broadcasts to all controllers (TV shows paused); on exit, "playing" again. Worse, controllers tapping play during the Wrapped session will fight the coordinator's pause. This is the exact multi-writer pattern the user's mandate asks about — it's real, it's today, and it's one `setQuarantined` wiring away from closed.
- `VaultPlaybackQuarantineCoordinator` by contrast is correctly wired (`VaultPlaybackQuarantineCoordinator.kt:67-70` leaves ListenTogether rooms; bridge `:541-556` sets the quarantine reason) — proving the mechanism works and the Wrapped gap is an oversight, not a design limit.

#### P0-4. Retention time bomb: `maintain_sync_v5_partitions` is never scheduled; DEFAULT partition grows unbounded

- Function defined at `20261216000300_s11_s29_watermarks_and_partitions.sql:335-403` (creates next 4 monthly partitions, drops old ones after raising `user_sync_state.min_available_rev`); re-created and locked down at `20261218010000_security_partition_and_advisor_hardening.sql:99-206`.
- **No `cron.schedule` references it anywhere in the repo** (only the test `supabase/sql/tests/11_sync_v5_watermarks_and_handoff.sql:117`). The scheduled jobs are the other four: `sync_gc_v5_daily`, `maintain_plane_b_partitions_daily`, `plane_c_sweep_expired_presence_15m`, `refresh_v5_shelf_mvs_hourly` (`20261201000800_v5_p2_fixes.sql:1317-1320`).
- Partitions are pre-created only through 2027-03; after that all writes land in the DEFAULT partition, and the drop loop's name regex (`^sync_changelog_v5_y…m…$`) can never match the DEFAULT partition.

**Failure mode:** the "O(1) monthly partition creator & dropper" quietly becomes a "monthly nothing." `sync_changelog_v5`/`sync_mutations_applied` — the tables ADR-037 notes had already crossed 100k+ rows *before* partitioning — resume unbounded growth on the primary node, WAL grows with them, and every Realtime `user_sync_state` doorbell (published) pays progressively more.

#### P0-5. Duplicate first-party realtime fabrics with inconsistent liveness models

| Fabric | Client | Heartbeat | Watchdog | JWT rotation | Owner |
|---|---|---|---|---|---|
| Supabase Realtime (S11 doorbell + S29 broadcast/handoff) | `SupabaseRealtimeClient` (`streamify-modules/supabase/.../realtime/SupabaseRealtimeClient.kt`, 615 lines) | 20s cellular / 25s Wi-Fi (`:585-587`) | 4s `phx_reply` watchdog (`:431-451`) | in-band on live topic (`:341-352`) | first-party (Supabase) |
| Plane G playlist doorbell | `PlaneGRealtimeClient` (`streamify-modules/supabase/.../v5/PlaneGRealtimeClient.kt`, 203 lines) | 25s `phoenix` topic (`:169-173`) | **none** | **none** — join-time token lives forever (`:57-69`); full re-join of all playlist topics per reconnect cycle (`:162-165`) | first-party |

A user in a collaborative playlist (Fabric 2) while Connect is live (Fabric 1) holds two first-party Supabase sockets with independent reconnect policies, no shared network monitor, and no shared backpressure. The ADR-037 topology ("three-plane multiplexed topology on `realtime:user:<uid>`") is good — but it describes Fabric 1 only; Fabric 2 never got the same treatment.

### P1 — High-severity structural

- **P1-1. Per-op realtime fan-out in the Plane G write path.** `push_playlist_ops` bumps `head_seq` once per applied op (`20261216000000_plane_g_playlist_collaboration.sql:796-797, 859-860, 921-922, 952-953`) and the `tg_plane_g_broadcast_head_seq` trigger fires `realtime.send(...)` per row (`20261216010000_plane_g_phase3_fast_follows.sql:41-63`) — a 200-op batch is up to ~200 broadcast calls inside one transaction, each of which also evaluates `realtime.messages` RLS per subscriber (`playlist_collab_realtime_select` at `:13-27` runs `private.playlist_role(...)` — a recursive role lookup — per message delivery). Statement-level coalescing (one `head_seq` per transaction) is the standard fix; the design even anticipated it ("Pull-Only v1" in ADR-036) and then shipped broadcast anyway.
- **P1-2. Per-row trigger amplification on telemetry.** `tg_user_listening_daily_bump_rev` (`20261216000300:66-70`) fires on every `user_listening_daily` INSERT/UPDATE → upserts `user_sync_state.activity_head_rev+1` (`:50-64`) → `user_sync_state` is WAL-published (`20261216000400_s29_realtime_publication.sql:19`). One listening event ⇒ one realtime WAL event **per subscriber device**. During active playback (events flush every 30s per device, `PlaybackEventPipeline.kt:85-109`) a 5-device fleet generates ~10 events/min of pure doorbell traffic before any actual pull.
- **P1-3. The documented presence lease has no production driver.** `StreamifySyncCoordinator.sendPresenceHeartbeat/stopPresence` (`composeApp/.../sync/v5/SyncCoordinator.kt:147-157`) has **no production caller** (test-only in `PlaneEV5Test.kt:150`); production presence relies on the *legacy V3* heartbeat (`StreamifySyncEngine.kt:2294-2296`) plus S29's checkpoint loop (10s playing / 30s paused, `ConnectPlaybackBridge.kt:1311-1318`). The `PresenceLeaseClient` cadence (25s/45s, `PresenceLeaseClient.kt:118-122`) documented in S11/S29 is aspirational. Two presence writers, one of them legacy, both hitting the P0-1 RPC.
- **P1-4. Mixed abstraction levels in `ConnectPlayerPort`.** `MediaPlayerHandlerConnectPort` routes play/pause/next/shuffle/repeat through `PlayerEvent` but seeks/volume directly onto `handler.player` (`ConnectPlaybackBridge.kt:156-179` — *"Confined to Main/portContext: Media3 throws if touched off its application thread"*); `setRepeat` is a loop of up to three `PlayerEvent.Repeat` presses (`:196-200`); `moveQueueItemAfter` is a sequential `moveItemDown/moveItemUp` staircase (`:280-302`) — O(n) suspend mutations, each racing remote queue state, for one logical move. These are workarounds for S06's missing command surface (see AUDIT-S06); they will dissolve when the command surface lands.
- **P1-5. Echo surfaces are mitigated, not designed away.** `postgres_changes` has no self-filter (only `broadcast` sets `self:false`, `SupabaseRealtimeClient.kt:560`); own writes echo back as WAL events and are defused by cursor comparison (`RealtimeSyncWakeupCoordinator.kt:63-72,103-119`), epoch/owner checks (`ConnectPlaybackBridge.kt:576-581`), and the `inFlightRemoteMutations`/`observerResyncPending` heuristics (`:638-654`). The last is a busy-wait reconciliation over a counter — correct today, but it re-derives causality that a causal token on the local plane would make structural.
- **P1-6. CONTROLLER forced-pause loop.** While `CONTROLLER`, every local play tap produces: local pause (`playerPort.pause()`) + remote `PLAY` command (`ConnectPlaybackBridge.kt:644-654`). Intentional convergence, but under UI spam it is an RPC-per-tap amplifier, and each remote `PLAY` makes the speaker emit `STATE_SYNC` — visible chatter on the wire for a no-op user intent.
- **P1-7. Solo checkpoints are in-memory only.** Known-documented (`S29` page, Known limits): the `ON_STOP` flush dies with the process; no durable pending-checkpoint outbox. Combined with P0-1's `STALE_EPOCH` rejections, resume hints are the weakest link in an otherwise fenced chain.
- **P1-8. Migration hygiene.** 48 migrations / 20,625 lines with **no ledger**: `supabase/README.md:9-22` lists an apply order for a legacy subset (naming two files that don't exist in `migrations/`); the only chain verification is the CI replay harness `supabase/sql/tests/02_migration_chain_replay.sql`. The Plane G base migration hot-patches the live `sync_push_v5` function by `pg_get_functiondef` string replacement (`20261216000000_plane_g_playlist_collaboration.sql:1631-1635`) — text-munging a function definition is the SQL equivalent of a runtime monkey-patch.
- **P1-9. N+1 count subqueries.** `get_my_playlist_invites` and `get_deleted_collaborative_playlists` compute `track_count` via correlated `COUNT(*)` per row (`20261216010000:317-321, 493-497`) — invite inboxes of 50 playlists = 50 correlated scans.
- **P1-10. O(n) rebalance inside the write path.** `_plane_g_rebalance_keys` rewrites every track row in a per-row loop when any `sort_key` exceeds 64 chars (`20261216000000:326-374`), triggered synchronously from `push_playlist_ops` (`:968-987`) — a 2,000-track playlist hitting the rebalance threshold blocks the (single-row-locked) push transaction for the duration.

### P2 — Hygiene

- `FractionalQueueEngine.generateUuidV7(Clock.System.now().toEpochMilliseconds())` is called per queue item in UI-side projections (`PlaybackGateway.kt:198-215`, `ConnectPlaybackBridge.kt:674`) — fine, but the UUIDv7 + Base-62 LexoRank pair means every queue item carries two orderings; document which wins when they disagree (today: sortKey).
- `PlaneGRealtimeClient` reconnect backoff 2s→×2→max 60s with a generation counter (`:150, :197-198`) — no jitter; thundering-herd re-join of all playlist topics after a Supabase blip.
- `PlaybackCommandArbitrator.seenByController` is a plain `HashMap` (`PlaybackCommandArbitrator.kt:27-29`) — safe only because every call site holds `CoordinatorLock` (`ConnectSessionCoordinator.kt:139`); that invariant is implicit and untested.
- Clock: `NtpClockFilter` is 8-sample min-RTT Cristian with copy-on-write snapshots (`SupabaseRealtimeClient.kt:70-188`), plus monotonic RPC samples rejecting RTT > 400ms — good; but `PlaneGRealtimeClient` and `ListenTogetherClient` use raw clocks (`ListenTogetherSession.kt:207-258` does its own Kalman-style correction).
- Presence TTL clamps (20–75s server, `20261201000300:485-486`) vs client 25s heartbeat/45s lease — one missed heartbeat after GCNAT reaping eats the whole margin; a hidden web tab (45/70s) sits 5s under the ceiling.

---

## 2. Spotify-Grade Target Architecture

Spotify's Connect cluster (as publicly described) separates: a **Dealer/control fabric** (one authoritative per-user device state + leased speaker), **deterministic local playback** on each device, and a **thin client protocol** where every command is delivered with ordering and idempotency, and every state change is a *consequence* of a command — never a peer observation. The current S29 has the right bones; the target state is mostly *removing* parallel mechanisms rather than adding new ones.

### 2.1 One authoritative control plane

```
                         ┌───────────────────────────────────────────────────────────┐
                         │                    POSTGRES (S22)                        │
                         │  user_playback_handoff  ←── THE lease+epoch row (CAS)     │
                         │  user_sync_state        ←── durable head_rev doorbell     │
                         │  playlists/playlist_oplog (Plane G aggregate log)         │
                         └─────────────▲───────────────────────────┬─────────────────┘
                                       │ RPC (fenced)              │ WAL → publication
                                       │                           ▼
┌──────────────┐   commands (JSON) ┌───┴──────────────────────────────────────────┐
│  Controller  │◄────────────────►│  Supabase Realtime  realtime:user:<uid>       │
│  (any device)│  STATE_SYNC 60ms └───┬──────────────────────────────────────────┘
└──────────────┘                    │ broadcast / presence / postgres_changes
                                    │
                       ┌────────────┴─────────────┐         ┌────────────────────────┐
                       │  ACTIVE_SPEAKER (leased) │◄────────┤  PlaybackCommandBus    │
                       │  PlayerSession (S06)     │commands │  (the ONE local writer) │
                       └─────────────────────────┘  causal  └────────────────────────┘
                                    │                       ▲
                                    │ state (hardware truth)│ every writer: UI, OS,
                                    ▼                        │ Connect, Vault, Wrapped,
                       ┌────────────────────────────────────────────────────────────┐
                       │  ConnectPlaybackBridge == transport adapter, not a writer    │
                       └────────────────────────────────────────────────────────────┘
```

Changes vs. today:

1. **One writer of the handoff row.** Epoch transitions go through `claim_active_playback_epoch` (or its successor) *exclusively*; `heartbeat_presence_v2` writes presence rows but never touches `user_playback_handoff`. Checkpoints stay epoch-fenced but non-incrementing (current design is correct). This deletes P0-1 in one server migration + one client call-site change.
2. **One local writer of the player.** `ConnectPlaybackBridge` stops calling `handler.onPlayerEvent`/`handler.player.seekTo` (`ConnectPlaybackBridge.kt:143-198, 242-272, 343-397`) and instead submits `PlaybackCommand`s with causal tokens to the S06 command gateway. The `inFlightRemoteMutations` heuristic is deleted; echo suppression becomes a token comparison. This is the same design `PlaybackCommandArbitrator` already implements for the *remote* plane (`PlaybackCommandArbitrator.kt:19-20` — "Generates monotonic tokens so ConnectPlaybackBridge can distinguish remote-applied player callbacks from local hardware interruptions") — extended to cover the local plane too.
3. **One realtime fabric.** Fold `PlaneGRealtimeClient` into `SupabaseRealtimeClient` as a second topic multiplexed on the same socket (the client already multiplexes broadcast + presence + two `postgres_changes` topics on one connection, `SupabaseRealtimeClient.kt:537-555`); Plane G gains the 4s watchdog, in-band JWT rotation, and the network monitor for free. `PlaylistRealtimeDoorbell` becomes another subscriber, not another socket.

### 2.2 Lease/arbiter semantics (the Spotify part)

```
device state machine (per device, single instance, lock-guarded — exists today, formalize):

  IDLE ──startSoloPlayback──► CLAIMING_EPOCH ──CAS won──► ACTIVE_SPEAKER (lease holder)
   │                                │                       │  ▲
   │                            CAS conflict                │  │ claim/transfer
   │                                ▼                       ▼  │ (requestHandoffToSelf)
   └──────────► CONTROLLER (observer, no local audio) ─────────┘
                     │                    ▲
                     │ quarantine gate     │ exit reason
                     ▼                    │
                 QUARANTINED (VAULT_PRIVATE │ LISTEN_TOGETHER │ WRAPPED)   ← P0-3 fix
```

- Keep the two-phase handoff (`HANDOFF_INTENT` pre-mute + CAS claim — `ConnectSessionCoordinator.kt:537-646` is sound, including the conflict/self-adjudication branch at `:622-633`).
- Keep `PendingMutation` overlay + reconciliation heartbeat (`:1040-1056` region) — the 2026-12-17 redesign (composable optimistic rollback, buffering velocity freeze, `QUEUE_FULL_REQUEST` self-healing) is genuinely Spotify-grade.
- Add the missing invariant: **no writer outside the bus may pause/play the shared player** — which requires the Wrapped quarantine wiring (P0-3) and the gateway bypass fixes (P0-2), both small PRs against an otherwise healthy protocol.

### 2.3 S11 boundary (keep it)

The v5 plane split (A: library LWW; B: history/search/wrapped; C: presence; D: catalog hydration; E: governance; F: companion read-models) is correct and well-isolated — `SyncCoordinator.kt:46-51` plane-owned mutexes, `SyncWriteGuard` echo suppression, `PlaybackEventPipeline` upload-only outbox with coalescing + backoff (`PlaybackEventPipeline.kt:85-139, 298-301`), dead-letter quarantine, HLC tie-breaks. The S11 report card: **do not** add a playhead entity to Plane A (S29 owns it); **do** finish the cutover so the legacy `StreamifySyncEngine` presence/heartbeat paths (P1-3) are deleted rather than co-driven; **do** schedule the partition maintainer.

### 2.4 Queue model

Fractional indexing (UUIDv7 ids + Base-62 LexoRank `sortKey` + `queue_hash` deltas — `FractionalQueueEngine.kt`) matches Spotify's own queue-versioning approach in spirit and is the right call. Two upgrades:

1. `moveQueueItemAfter` becomes a single `QUEUE_MOVE {queueItemId, afterSortKey}` command applied atomically by the speaker (today's O(n) staircase at `ConnectPlaybackBridge.kt:280-302`).
2. The asymmetric 50-track window (`-10/+39`, S29 doc line 44) is fine for transport; document it as protocol, not implementation detail, and version it (`ConnectStateSync` already has `< 1.5KB` framing discipline — keep that).

---

## 3. Missing Unit & Integration Test Matrix

Existing suites are strong where they exist (`ConnectSessionSimulationTest`, `ConnectQuarantineAndBridgeTest`, `PlaybackSurfaceRouterTest`, `SupabaseRealtimeClientTest`, `PlaybackGatewayAndWatchdogTest`, SQL tests `09/10/11`). The gaps:

| # | Missing test | Class | Seam required |
|---|---|---|---|
| U1 | **Heartbeat-vs-claim epoch race**: legacy heartbeat with differing track bumps epoch while a claim holds → assert claimant's checkpoints are *not* fenced out (currently fails: P0-1) | SQL (pgTAP-style, live-project like `supabase/sql/tests/11_*.sql`) | none — extend the existing harness |
| U2 | **Quarantine matrix**: every feature origin (VAULT, ListenTogether, Wrapped, local file, live radio) × every Connect role → assert no `STATE_SYNC` emission, no local pause echo while quarantined (currently fails for Wrapped: P0-3) | Unit (`ConnectQuarantineAndBridgeTest` extension) | fake `PlaybackOrigin` flow (exists) + fake player port (exists) |
| U3 | **Gateway exclusivity**: while `CONTROLLER`, every queue verb (`swap/move/remove/loadMore/addToQueue`) from every call site is inert locally (currently fails for the two bypass sites: P0-2) | Unit + a compile-time guard | centralize verbs on `PlaybackGateway` (in progress); add an archUnit-style test that greps `mediaPlayerHandler.` out of composeApp outside the gateway |
| U4 | **Two-writer interleavings**: Wrapped pause racing a remote `PLAY`; Vault quarantine entering during `HANDOFF_PENDING`; controller transfer during pre-buffer — assert single final owner and no leaked `startPreBuffer` handles | Unit (`ConnectSessionSimulationTest` extension — the harness already exists) | none |
| U5 | **Clock-drift dead reckoning**: inject ±N s offsets and jittered RTT into `NtpClockFilter`; assert projected `playheadMs` error bound (docs claim ±8 ms; nothing pins it) | Unit | `NtpClockFilter` is already injectable; add a property-based drift generator |
| U6 | **Plane G realtime client liveness**: half-open socket (server acks heartbeat, drops messages) → today `PlaneGRealtimeClient` never detects it (no watchdog, P0-5); test pins the gap, then the fix | Unit | extract the watchdog from `SupabaseRealtimeClient` into a shared `PhoenixChannelSession` |
| U7 | **JWT expiry mid-session**: token rotates while Plane G socket is joined → assert re-join with fresh token (currently: stale join forever) | Unit | same seam |
| U8 | **Trigger fan-out budget**: `push_playlist_ops` with a 200-op batch → count `realtime.send` invocations (currently up to 200; target 1/txn) — pins P1-1 after the statement-level coalescing lands | SQL | none |
| U9 | **Retention execution**: schedule check — `maintain_sync_v5_partitions` runs on cron; writes past the last pre-created partition land in a *named* partition created by the maintainer, never the DEFAULT one | SQL/infra | `pg_cron` schedule assertion in migration test |
| U10 | **Optimistic-rollback determinism**: `PendingMutation` overlay replay under out-of-order `stateSeq` (already partly covered); extend with `QUEUE_FULL_REQUEST` self-healing under a lying server | Unit | exists in simulation harness |
| I1 | **Two-device E2E**: controller transfer while speaker is mid-crossfade + provider hot-swap (ties to AUDIT-S06 U4) — the docs themselves flag "2-device E2E verification remain to be run" (S29, Known limits) | Instrumented | lab rig |
| I2 | **Reconnect storm**: airplane-mode toggling with both first-party fabrics live (S29 + Plane G) → assert single socket recovers, no duplicate joins (Plane G re-joins all topics per cycle today) | Instrumented / JVM integration | `PlatformNetworkMonitor` fake |

---

## 4. Pragmatic Strangler-Fig Migration Plan

Ordered by risk-per-line-of-diff; each phase is independently shippable and keeps all five shells (Android, Vivo, Desktop, Web, iOS) compiling. The continuity module is already pure KMP — most fixes are wiring, not rewrites.

**Phase 0 — Close the P0s with surgical PRs (days, not weeks)**
1. Server: heartbeat stops writing `user_playback_handoff` (or takes expected-epoch); schedule `maintain_sync_v5_partitions` via `pg_cron` + extend pre-creation horizon; regenerate `supabase/README.md` into a real migration ledger (`01_*.sql…` order + sha). One migration + one cron insert; guarded by SQL test U1/U9.
2. Client: add `PlaybackOrigin.WRAPPED` to the quarantine gate (`ConnectPlaybackBridge.kt:541-556` gains one branch; `WrappedSoundtrackCoordinator` exposes its session state as a flow). Test U2.
3. Client: route the two gateway bypasses (`LocalPlaylistViewModel.kt:1110`, `NowPlayingScreen.kt:787/791`) through `PlaybackGateway`; add the U3 arch guard so they cannot come back.
   None of these touch `core/`; all are no-ops for users not using Connect/Wrapped — minimal Vivo/Desktop/Web/iOS surface.

**Phase 1 — One realtime fabric (2–3 weeks)**
- Extract `PhoenixChannelSession` (join/heartbeat/watchdog/JWT-rotation/reconnect) from `SupabaseRealtimeClient`; make `PlaneGRealtimeClient` a thin topic-list consumer of it. Net deletion of code; Plane G inherits the 4s watchdog and in-band token rotation. Tests U6/U7.

**Phase 2 — Presence cutover (1 week)**
- Wire `PresenceLeaseClient` into the production lifecycle (replace the legacy V3 heartbeat at `StreamifySyncEngine.kt:2294-2296`), delete `StreamifySyncCoordinator.sendPresenceHeartbeat` dead code or make it the driver — pick one; today there are two half-drivers (P1-3). Acceptance: heartbeat traffic drops to the documented 25s/45s cadence and P0-1's server fix has exactly one client caller.

**Phase 3 — The bus convergence (depends on S06 Phase 2, ~2 weeks)**
- `ConnectPlaybackBridge`'s port methods (`ConnectPlaybackBridge.kt:140-401`) become command submissions to the S06 `PlaybackCommandGateway` with causal tokens; delete `inFlightRemoteMutations`/`observerResyncPending`; `moveQueueItemAfter` becomes one atomic `QUEUE_MOVE`. This is the payoff phase: local and remote planes finally share one arbitration model, and the echo-suppression heuristics (P1-5, P1-6) become token comparisons.
- Vivo/Desktop/Web/iOS: no interface changes — `MediaPlayerHandler` surface stays; only its internal writer discipline changes. Wasm keeps its stubs (`NoOpPlaylistRealtimeDoorbell` pattern).

**Phase 4 — Server-side scaling polish (parallel, low risk)**
- Statement-level `head_seq` coalescing trigger (P1-1) — `REFERENCING NEW TABLE` transition-table trigger emitting one `realtime.send` per transaction; test U8.
- Batch the telemetry doorbell: `activity_head_rev` bumps coalesced per flush (P1-2) — the client already coalesces uploads (`PlaybackEventPipeline` 30s windows); the trigger can sample at 1/flush instead of 1/row.
- Replace N+1 invite/trash counts with a lateral join or a materialized count (P1-9); move `_plane_g_rebalance_keys` out of the synchronous push path (P1-10) — rebalance as a deferred maintenance RPC with client retry on `STALE_MOVE`.
- Replace the `pg_get_functiondef` string-patch of `sync_push_v5` with a real function redefinition (P1-8).

**Phase 5 — Durable continuity (the last mile)**
- Persist the solo checkpoint outbox before send (the S29 doc already names this as "the known next step"); make handoff resume survive process death. Pair with I1 lab verification of the full transfer-mid-crossfade-mid-hot-swap matrix.

**Definition of done for S29/S11:** exactly one writer of the player (the bus), one writer of the lease row (the CAS), one first-party realtime fabric, one presence driver, one scheduled partitioner — and the wire transcript of a two-device session reads as commands in, states out, with no heuristic reconciliation frames in between.

---

*Cross-references: the local-writer half of this design (command gateway, causal tokens, PlayerSession) is specified in `AUDIT-S06-playback-engine.md` §2; the hot-swap behavior that a transfer can interrupt is audited in `AUDIT-S12-stream-resolution.md` §1.*
