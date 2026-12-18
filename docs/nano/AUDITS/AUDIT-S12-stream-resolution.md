# AUDIT — S12 Stream Resolution (Provider Race, Hot-Swap, and Upstream Coupling)

**Repo:** `meraxes89/streamify-apk` @ `a1adf17` · **Submodule:** `maxrave-dev/core` @ `8413a25` + `patches/core/0001–0043` applied (43/43 clean)
**Scope:** `core/service/kotlinYtmusicScraper/` (YouTube client + jiosaavn package), `core/data/src/commonMain/.../repository/StreamRepositoryImpl.kt` (+ SingleFlightUpgrades, SaavnAttemptStore, SaavnResolutionStore, JioSaavnPolicy/UpgradePolicy), `core/media/media3/.../Media3ServiceModule.kt` (ResolvingDataSource, caches, LoadControl), `CrossfadeExoPlayerAdapter.kt` (hot-swap + precache + budgets), `server-rs/src/stream/` (local/wasm relay).
**Governing docs read:** ADR-023 (patch series + provider), ADR-024 (resolution store), ADR-025 (non-blocking race + hot-swap), ADR-026 → ADR-031, S12 system page.

---

## 0. Executive Summary

S12 is the most ambitious subsystem in the repo: a **first-past-the-post provider race** (YouTube vs. JioSaavn 320 kbps AAC) that never blocks first audio, a **persistent verdict store** that makes proven matches deterministic forever after, and a **mid-playback hot-swap** that splices a new codec into the playing timeline under a ~125 ms volume ramp. The determinism work (ADR-024/026: verdict store v3, origin-scoped stamps, epoch-scoped pins, single-flight per origin class) is genuinely careful — review-fix patches `0028–0030` show the team finding and closing real concurrency holes.

The teardown findings are nonetheless severe, in two main clusters:

1. **The hot-swap splices timelines across codecs and containers with ms-level assumptions.** Position mapping, drift correction (250 ms), and remaining-time math assume the Opus/WebM timeline and the AAC/MP4 timeline are the *same timeline*. They are not — container seek tables and encoder preroll guarantee systematic drift in a fraction of swaps.
2. **The race multiplies bandwidth consumers on degraded networks with zero arbitration.** Up to four live ExoPlayers (active, crossfade-incoming, hot-swap secondary, retained outgoing), a detached provider race, health probes, artwork, and precache metadata calls all share one unmanaged pipe; `bufferForPlaybackMs = 0` means playback starts on fumes; and the two providers run with **different DataSpec length contracts inside one cache** (uncapped Saavn vs. 5 MiB-capped YouTube opens).

And structurally: this subsystem is implemented as **14+ patches over three core modules** — the resolver (data), the player (media), and the domain types — a cross-cutting feature with no home of its own.

---

## 1. Fragility & Anti-Engineering Inventory

### P0 — Breakage-critical

#### P0-1. Hot-swap timeline splice: cross-container position mapping with ms-level assumptions

`CrossfadeExoPlayerAdapter.kt:4779-4899` (verified in full):

- `:4802-4809` — `startPos = oldPlayer.currentPosition`, `durationMs = oldPlayer.duration`, `targetPos = startPos + 4 s lead` (coerced to `durationMs − 1 s`): the incoming **MP4/AAC** player is seeked using the outgoing **WebM/Opus** player's timeline coordinates.
- `:4852-4861` — drift correction: `abs(newPlayer.currentPosition - livePos) > 250 ms` → re-seek and re-await READY. This assumes both timelines agree within 250 ms at the same nominal position.
- `:4864-4870` — the ~125 ms ramp (5 × 25 ms) sums both codecs at fractional gains; loudness normalization is rebound *after* promotion (`MEDIA_ITEM_TRANSITION_REASON_HOT_SWAP`), not at the ramp.
- The matcher tolerates **≤30 s** catalog duration drift between providers (`JioSaavnMatcher.kt:23` `DURATION_LIMIT_SEC = 30`; tight window is 3 s, `:20`): a "loose" match swaps a 30-s-longer AAC master onto the Opus timeline — every mapped position is then systematically biased, drift correction re-seeks forever inside its 250 ms tolerance, and the remaining-time guard (`:199-200`) fires early or late by the drift.
- Container mechanics guarantee drift: MP4 edit lists / encoder delay vs. WebM cue tables position the same nominal ms at different content; the codebase's own bug history is the receipt — the fake-EOF-on-capped-open bug (`Media3ServiceModule.kt:473-487`: "a capped length reports a false total to CacheDataSource and the parser… hits a fake EOF mid-file") was exactly a container-length-contract mismatch, fixed by giving Saavn **different** DataSpec semantics than YouTube (`:503` — YouTube keeps 5 MiB chunk caps). Two length contracts inside one `CacheDataSource` namespace graph is a standing invariant the rest of the system must remember (`SaavnCacheKeys` `saavn:` prefix, `SaavnUpgrade.kt:83-89`; `pinnedYouTubeMayServeRow`, `Media3ServiceModule.kt:467-470`; the strand-out branch `:967-1004`).

**Residual, admitted:** ADR-025 Consequences — "a pin flip during prepare relies on the buffered chunk runway plus synchronous cancel-on-seek rather than an atomic interlock with loader threads (documented residual window)". The Opus/AAC byte-mixing guard (`Media3ServiceModule.kt:296` — "Opus and AAC bytes can never mix inside one playback") is a discipline protocol (first-writer-wins pins + one `forcePin` exception) spread across three modules, not an enforced invariant.

#### P0-2. Unarbitrated bandwidth fan-out on degraded mobile networks

During a worst case (crossfade window + late Saavn win + prefetch), the simultaneous network consumers are (all verified):

1. Active player chunked streaming (5 MiB caps, `Media3ServiceModule.kt:780-1025`, OkHttp 30s timeouts `:1193-1213`);
2. Crossfade incoming player buffering (`CrossfadeExoPlayerAdapter.kt:3296-3373`, readiness circuit-breaker 1–4 s `:3345-3351`);
3. Precache player for the track after next (`MAX_IDLE_PRECACHE_PLAYERS = 1`, `:309`; trigger `:5269-5343`, 100 ms stagger `:5335`);
4. Hot-swap secondary player, muted **parallel play** + 10 s retained-paused outgoing (`:4793-4813`, `:4877`, `:4964-4984`);
5. The detached Saavn race itself (api.php search + details, launched at `Media3ServiceModule.kt:537-552`, budget `FULL_MS = 2,500 ms`, `SaavnUpgrade.kt:104`);
6. Saavn metadata prefetch + ≥5-min library scan (`:5213-5267`);
7. Health HEAD probes, up to 3 per extractor tier × 3 tiers (`BraveNewPipeUtils.kt:34-53`, `StreamHealth.kt:12-23`);
8. Player-config + player-JS fetches (iframe_api, base.js up to 8 MiB, GitHub tables — `FaradayCipherEngine.kt:163-297`);
9. Artwork (Coil), lyrics, Spotify canvas;
10. Waveform reads deliberately sharing the player's chain (`Media3ServiceModule.kt:218-235`).

Nothing on the device arbitrates priority between these. The server-rs side has a controller — admission semaphores with `playback > seek > segment > prefetch` priorities (`admission.rs`, 501 lines), token-bucket pacer (`pacer.rs`), coalescer (`coalescer.rs`) — but the Android client (direct-to-CDN) has none. Aggravator: `Media3ServiceModule.kt:1216-1226` — `DefaultLoadControl.Builder().setBufferDurationsMs(DEFAULT_MIN_BUFFER_MS * 4, DEFAULT_MAX_BUFFER_MS * 4, 0, 0)`: `bufferForPlaybackMs = 0` and `bufferForPlaybackAfterRebufferMs = 0` mean playback starts/restarts with *whatever* is buffered — on a weak network the loader is asked to saturate the link from a standing start while the race's consumers compete. Patch `0020`'s very existence (the 5–20 s silent-start-on-poor-signal bug cured by unchapping Saavn opens) is the empirical proof that this fan-out starves real playback.

#### P0-3. The subsystem is a cross-module patch monoculture

- 14 of the S12 patches touch `StreamRepositoryImpl.kt`; the resolver race, pins, verdict store, hot-swap engine, badge authority, and cache semantics live in **three modules** (`core/data`, `core/media`, `core/domain`) wired by patch order (`0002`, `0008`, `0011`–`0030`, `0038`). `Media3ServiceModule.kt` (1,300 lines) is simultaneously: DI graph, cache policy, DataSpec policy, resolver orchestration (`ResolvingDataSource`, ~800-1025), the `SaavnSessionPins` implementation (`:304-398`), and precache triggers.
- The protocol that must be consistent across these pieces — `(mediaId → provider pin, epoch)`, `PendingHotSwap` tickets, `ActivePlaybackQuality` epochs, `SaavnPendingAcks` — is enforced by four cooperating stateful components (`Media3ServiceModule.kt:304-398`, `CrossfadeExoPlayerAdapter.kt:164-268` + `:4148-4167`, `ActivePlaybackQualityState.kt:25-122`) whose invariants exist only in KDoc and four review-fix patches (`0028`, `0029`, `0030`, and ADR-029/030/031's changelogs of found-then-fixed races: suspend-in-non-suspend, pinned-session IOException strand loop, badge stuck on RESOLVING, crossfade reading the outgoing player…).

This is exactly the "43 stacked patches as a load-bearing seam" risk flagged in AUDIT-S06 P0-5, in its most concentrated form.

### P1 — High severity

- **P1-1. Timeouts and budgets are magic numbers in three homes.** `SaavnUpgradeBudgets` (`SaavnUpgrade.kt:92-112`: `BLOCKING_MS = 0`, `FULL_MS = 2_500`, `GRACE_MS = 400`), scrape timeouts (`JioSaavnService.kt:151-155`: 6 s request / 4 s connect), adapter budgets (`SAAVN_HOT_SWAP_READY_TIMEOUT_MS` 8 s, watch 10 s, settle 1.5 s, TTL 90 s — `CrossfadeExoPlayerAdapter.kt:4148-4167`), and the race code in `StreamRepositoryImpl.kt:1186-1276` referencing them across module boundaries. No single place defines the latency SLO ("first audio ≤ X ms on cold play, cache hit, resume") that these numbers jointly implement.
- **P1-2. Won verdicts are permanent catalog facts.** `saavn_resolution` rows have no expiry for `WON` (ADR-024 Consequences: detection only via by-id disappearance or judged-bitrate change). A Saavn-side retitle/replacement is detected lazily; combined with the 30 s drift tolerance, a "proven" identity can silently become the wrong recording and then play forever via the by-id fast path (`getStreamById`, one round-trip).
- **P1-3. Desktop/iOS resolution determinism is session-scoped** — in-memory stores on JVM/iOS actuals (ADR-024): every desktop restart re-proves via cold races, wasting the entire verdict-store investment on two platforms, with different effective behavior per shell (violates the multiplatform parity rule the repo otherwise enforces hard).
- **P1-4. Server relay rotation points of its own.** `gateway.rs:150-156` pins SABR client versions (`"ANDROID" → (3, "21.26.364")`, …) in code; `resolver.rs:99-113` defaults a hardcoded `WEB_REMIX 1.20240101.01.00` resilient persona — both dormant rotation points behind the `ladder.json` override; the ladder file is hot-reloadable at boot only, not at runtime.
- **P1-5. Health probing adds latency and requests to the critical path.** Up to 9 HEAD probes per resolution (3 tiers × 3 candidates, `StreamHealth.kt:12-23`) — deterministic and capped, good — but they run inline with tier fallback and add round-trips on exactly the cold-start path the grace budget tries to keep under 400 ms.

### P2 — Hygiene

- `NewFormatEntity` row expiry is 1 h (`ADR-023`); `ExtractSource` labels are process-memory only (cached Saavn rows replayed in a later process lose provenance in the info sheet — known, cosmetic).
- `backgroundMisses` in-memory 30-min cache and `SingleFlightUpgrades` leader-wins semantics are documented well — keep.
- `Media3ServiceModule.kt` mixes `runBlocking(Dispatchers.IO) { withTimeoutOrNull(500) }` inside the Koin `single` for cache size (`:133-148`) — same main-thread-on-init pattern as S06's P1-4.
- `server-rs/src/stream/store.rs` (SQLite WAL persistence of PO tokens/visitor data) is good; `LruCache::new(500, 300s)` at `resolver.rs:292` is unbounded-ish by memory for large catalogs (fine at current scale, worth a metric).

---

## 2. Target Architecture

### 2.1 One resolution state machine, one home

Fold the protocol spread across `Media3ServiceModule` + `CrossfadeExoPlayerAdapter` + `StreamRepositoryImpl` into one first-party module (`streamify-modules/stream-resolution`) with an explicit machine:

```
ResolutionMachine (pure, testable)
  states:  IDLE → RESOLVING → SERVING(provider P, epoch E)
           SERVING --win(admitted)--> SWAPPING(secondary prepares, lead +4s)
           SWAPPING --ramp ok--> SERVING(P', E)   --drift>250ms/prepare fail--> retry|REVERT → SERVING(P, E)
  guards:  SaavnHotSwapGuard (current, keep)
  epochs:  one counter, owned here, consumed by ActivePlaybackQuality (keep ADR-028's single-writer badge)
```

- The pins (`SaavnSessionPins`), tickets (`PendingHotSwapStore`), guard (`SaavnHotSwapGuard`), and quality state (`ActivePlaybackQualityState`) already behave like this machine's pieces — the change is *ownership and addressability*, not semantics: they move out of `Media3ServiceModule`/adapter into the new module behind one interface, so the 14-patch cross-module coupling (P0-3) collapses into one reviewable place.
- **Explicit timeline re-anchoring on swap:** keep the 30s matcher and mid-song hot-swaps untouched, and treat the swap as a timeline splice with explicit reconciliation (re-derive remaining-time from the new player's duration, rebind loudness *before* the ramp, log `driftMs` telemetry) rather than silently assuming both timelines are identical.
- Add a client-side `NetworkBudget` (token bucket per purpose) for the direct-to-CDN paths so precache, library scans, and probes cannot starve active playback (P0-2).

### 2.2 Fork/absorb guidance (S12-specific)

- Absorb `core/service/kotlinYtmusicScraper` changes into first-party when ready — the Saavn side is a stable, small, fully-tested package (`jiosaavn/` is 1,439 lines of commonMain with 510 lines of tests — small enough to be a normal module), while the YouTube multi-tier client extractor (QuickJS → PipePipe → NewPipe) remains 100% client-side.

---

## 3. Missing Unit & Integration Test Matrix

Existing coverage is real but concentrated on pure decisions (`SaavnHotSwapGuardTest`, `SaavnTrackStartDecisionTest`, `SaavnSessionPinsTest`, `SaavnPendingSwapStoreTest`, `JioSaavnMatcherTest`, `StreamHealthTest`, `SaavnStoreMigrationTest`). The gaps cluster around the *bindings*:

| # | Missing test | Class | Seam required |
|---|---|---|---|
| U1 | **Rotation drill**: canned player-JS revisions — table hit, table miss + fresh base.js solved locally, table miss + solver null → assert tier-2 fallback | JVM unit | `PlayerConfigStore` + `CipherSolver` interfaces (exists implicitly — extract and fake) |
| U2 | **Budget SLO end-to-end**: cold play / warm cache / resume each return first audio ≤ budget under a simulated 200 kbps link with the full consumer fan-out (today only the budgets are unit-tested, never the composition) | JVM integration | `FakeNetwork` (bandwidth-shaped `OkHttp` interceptor or DataSource fake) + virtual clock |
| U3 | **Hot-swap drift matrix**: inject `|Δduration| ∈ {0, 2s, 30s}` and PTS offsets `∈ {0, 150ms, 400ms}` between fake players → assert remaining-time re-anchored and loudness rebound timing | JVM unit | `PlayerTransport` fake with per-player timeline control (AUDIT-S06 U2 seam) |
| U4 | **Byte-mixing invariant**: `SaavnSessionPins` vs. loader interleavings — chunk-0 open racing a `forcePin`; mid-stream open under flipped pin (the ADR-025 "documented residual window") — property-based, random schedules | JVM unit | extract the pin check out of `Media3ServiceModule` into the ResolutionMachine (2.1); fake `CacheDataSource` |
| U5 | **Provider-race settlement matrix**: grace-expiry, FULL_MS expiry, single-flight origin class, detached completion after caller cancellation, ack timeout (7 s/20 s holds) | JVM unit | `StreamRepositoryImpl` against fake `YouTube`/`JioSaavnService` (interfaces exist) + virtual time |
| U6 | **Verdict-lifecycle**: WON staleness (by-id disappearance, bitrate change, catalog retitle simulation) — today only currency/expiry of *rejections* is tested | JVM unit | fake resolution store (exists) |
| I1 | **Degraded-network soak**: 200 kbps / 1% loss, crossfade + race + precache live → assert no playback stall > X ms, no fake-EOF (regression class of patch `0020`) | Instrumented / lab | netem rig |
| I2 | **Swap-under-transfer**: Saavn win arriving during an S29 handoff pre-buffer (`startPreBuffer` + `evaluatePendingSwap` interleavings) | JVM integration | composeApp simulation harness (S29's `ConnectSessionSimulationTest` pattern) |

The single most leveraged seam is U3/U4's `PlayerTransport` + extracted ResolutionMachine — it converts the repo's four review-fix patches' worth of found races into a regression-testable transition table, exactly as was done for `SaavnHotSwapGuard`.

---

## 4. Pragmatic Strangler-Fig Migration Plan

Each phase is shippable behind a flag, keeps all five shells compiling, and does not freeze feature velocity.

**Phase 0 — Instrument, don't guess (1 week)**
- Add drift telemetry to the swap (log `|Δduration|`, `driftMs` at ramp, re-seek counts) and consumer fan-out counters (active/precache/swap/race bytes). No behavior change; this data drives every later decision and would already be triaging #606-class bugs faster than on-device Bluetooth log archaeology (`0034`'s three-log-session diagnosis is the counter-example).

**Phase 1 — Client budget & arbitration (1–2 weeks)**
- Introduce the client `NetworkBudget`: precache + library-scan + health probes + player-JS fetches get starvation-safe lower priorities vs. active playback. Revisit `bufferForPlaybackMs = 0` — make it a policy (e.g., 500 ms after rebuffer on metered/degraded links, 0 on known-good Wi-Fi), driven by the Phase-0 telemetry.
- U2's fake-network test suite lands here as the acceptance gate.

**Phase 2 — ResolutionMachine extraction (2–3 weeks, mostly mechanical)**
- Move pins/guard/store/quality/epochs out of `Media3ServiceModule` + adapter into `streamify-modules/stream-resolution` (§2.1), behind the existing public seams; the S06 adapter keeps only the *effects* (build secondary player, ramp, promote). Lands as patch consolidation *or* as the first module of the S06 Phase-3 absorb — do them together to avoid paying the patch-rebase tax twice.
- Re-anchor remaining-time and pre-bind loudness at ramp start for accepted swaps. U3/U4 tests gate the merge.

**Phase 3 — Upstream hygiene (parallel, low risk)**
- Externalize the SABR client-version map into `ladder.json` (P1-4) + runtime reload in `server-rs` (for wasmJs); publish drift/demotion metrics.

**Phase 4 — Fork formally (tie to S06 Phase 3)**
- Once the machine is extracted, the remaining `kotlinYtmusicScraper` patches (0002, 0017, 0021, 0029, 0038-class) squash into a first-party `streamify-modules/jiosaavn` module (1,439 source lines + 510 test lines — trivially portable). The `core/` patch series shrinks by ~7,000 lines; the scraper submodule (still volatile) is the last thing tracked upstream, on purpose.

**Definition of done for S12:** every swap re-anchors its timeline explicitly and pre-binds loudness without blocking 30s matches; client-side bandwidth arbitration prevents race/precache fan-out from starving active playback; and one component owns resolution state with an exhaustive transition test table.

---

*Cross-references: the hot-swap execution seam (`PlayerTransport`), the player-pool ownership fix, and the absorb-the-core decision are specified in `AUDIT-S06-playback-engine.md` §2/§4; the transfer-during-swap interleaving (I2) depends on the S29 command-bus convergence in `AUDIT-S29-S11-continuity-and-sync.md` §2.*
