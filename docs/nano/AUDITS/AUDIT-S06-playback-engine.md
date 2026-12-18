# AUDIT — S06 Playback Engine

**Repo:** `meraxes89/streamify-apk` @ `a1adf17` · **Submodule:** `maxrave-dev/core` @ `8413a25` + `patches/core/0001–0043` applied (43/43 clean; 74 files, +6,928/−905)
**Scope:** `core/media/media3/` (SimpleMediaService, CrossfadeExoPlayerAdapter, Media3ServiceModule), `core/data/src/androidMain/.../mediaservice/MediaServiceHandlerImpl.kt`, `core/domain/.../MediaPlayerHandler`, composeApp injection seams, `patches/core/` as a delivery mechanism.
**Lens:** Principal-engineer teardown. Every claim below was read out of the patched working tree; citations are `file:line` against that tree.

---

## 0. Executive Summary

S06 is two competent engines bolted onto an ownership model that cannot hold. The **crossfade automaton** (`CrossfadeExoPlayerAdapter`, 5,577 lines) and the **hot-swap/epoch machinery** are genuinely sophisticated — but they live as process-level Koin singletons, are mutated by at least six independent writer families (~75 direct call sites), and sit on a *shared* `CoroutineScope` that the first swipe-away (the default path) permanently cancels. The Android `Service` is a spectator to its own lifetime: it owns neither the player, nor the scope, nor the release. Meanwhile the whole differentiator — 43 ordered patches, 29,892 lines, over a pinned upstream submodule — has crossed the threshold where the patch series *is* the product and upstream is a liability.

The three systemic diseases:

1. **Scope inversion** — Application-scoped Koin singletons own Service-scoped resources; `MediaServiceHandlerImpl.release()` cancels a scope seven other components share, and nothing ever recreates it.
2. **Transport anarchy** — `play()`/`pause()` are `coroutineScope.launch { … }` fire-and-forget, violating Media3's synchronous Player contract; six writer families race around one `MediaPlayerHandler` with no arbiter, no command log, and no causal ordering.
3. **Lifecycle debt as a patch monoculture** — the S12 hot-swap, the DSP sink, the crossfade engine, and the Connect bridge all rendezvous *inside* `CrossfadeExoPlayerAdapter`, a class nobody can release, so every feature piles onto it.

---

## 1. Fragility & Anti-Engineering Inventory

### P0 — Correctness / liveness / data-integrity hazards

#### P0-1. `release()` cancels the shared Koin `SERVICE_SCOPE` singleton — one swipe-away bricks the whole playback stack until process death

- `core/media/media3/src/main/java/com/maxrave/media3/di/Media3ServiceModule.kt:123-127`
  ```kotlin
  single<CoroutineScope>(qualifier = named(SERVICE_SCOPE)) {
      CoroutineScope(Dispatchers.Main + SupervisorJob())
  }
  ```
  A process-level, Main-dispatcher scope named as if it were service-scoped. It is injected into at least seven graph nodes: `CrossfadeExoPlayerAdapter` (`Media3ServiceModule.kt:237-249`), `MergingMediaSourceFactory` (`:187`), `CoilBitmapLoader` (`:214`), `WaveformReader` (`:220`), `SimpleMediaSessionCallback` (`:263-275`), and the handler (`core/data/src/commonMain/kotlin/com/maxrave/data/di/MediaHandlerModule.kt:12-22`).
- `core/data/src/androidMain/kotlin/com/maxrave/data/mediaservice/MediaServiceHandlerImpl.kt:2767-2769`
  ```kotlin
  // Cancel coroutine scope
  coroutineScope.cancel()
  backgroundScope.cancel()
  ```
  `release()` cancels the *shared* scope. Koin keeps returning the same (now dead) instances.
- Trigger path is the **default**: `SimpleMediaService.kt:187-194` `onTaskRemoved` → `shouldReleaseOnTaskRemoved()` → `release()`; `:173-179` `onDestroy` → same. The gate defaults to kill (`core/data/src/commonMain/.../DataStoreManagerImpl.kt:1464` — `preferences[KILL_SERVICE_ON_EXIT] ?: TRUE`).

**Failure mode:** user swipes the task away, then reopens from the launcher (process alive, service restartable). The Service `onCreate` re-injects the same singletons; every `coroutineScope.launch` in the adapter, the session callback, the bitmap loader, and the widgets is now a silent no-op on a cancelled scope. Audio may still "work" for the synchronous fraction of calls while every async behavior — focus requests (`CrossfadeExoPlayerAdapter.kt:1324`), crossfade transitions, hot-swap evaluation (`:1357-1359`), sleep-fade reset — is dead. This is a **class-wide time bomb**: it will manifest as intermittent "app randomly stops crossfading after reopening," unreproducible in any single-session test.

#### P0-2. `CrossfadeExoPlayerAdapter.release()` is unreachable on Android — ExoPlayers, audio focus, and effects leak past the Service

- `core/media/media3/.../service/SimpleMediaService.kt:153-157`
  ```kotlin
  // Release MediaSession (don't release player - CrossfadeExoPlayerAdapter manages player lifecycle)
  ...
  // Don't call this.player.release() - CrossfadeExoPlayerAdapter manages it
  ```
- The adapter *does* implement lifecycle management: `CrossfadeExoPlayerAdapter.kt:2284-2315` (`release()` releases players, abandons focus at `:2308`, cancels the scope at `:2309`) — but **grep shows zero Android call sites**. The desktop handler releases its player (`core/data/src/jvmMain/.../JvmMediaPlayerHandlerImpl.kt:2735` `runCatching { player.release() }`); `MediaServiceHandlerImpl.release()` (2709-2775) stops at cancelling jobs and the listener.

**Failure mode:** every swipe-away leak is bounded only by the OS. On a clean exit path the ExoPlayer pool (active + retained hot-swap + precache), the `AudioFocusRequest` (never abandoned — only `stop()`/Cast/`release()` abandon, `CrossfadeExoPlayerAdapter.kt:1443`, `:982`, `:2308`), and the pinned `sharedAudioSessionId` survive in a zombie process. Audio focus held by a dead-service process is the classic "ghost ducking" bug on Android.

#### P0-3. Async transport violates Media3's synchronous main-thread contract

- `CrossfadeExoPlayerAdapter.kt:1312-1361` — `play()` is `coroutineScope.launch { … requestAudioFocusInternal() … player.play() … }`; `:1363-1423` — `pause()` is `coroutineScope.launch { … cancelSaavnHotSwap(); … player.pause() … }`; same for `stop()` (`:1425-1447`) and `seekTo()` (`:1449-1489`).

The Media3 `Player` contract is synchronous, main-thread confined mutation: `MediaSession.onPlay → player.play()` must flip `playWhenReady` before returning, or the notification, the framework, and every listener observe stale state for one dispatch hop — and ordering is lost when callers chain mutations. Concrete, already-shipped proof this bites:

- `SimpleMediaService.release()` (`SimpleMediaService.kt:149-170`) calls `this.player.pause()` (line 155) — a *queued coroutine* — then `simpleMediaServiceHandler.release()` (line 161) which cancels the scope that coroutine was queued on (`MediaServiceHandlerImpl.kt:2768`). The pause can never run. Audio stops only because line 156 writes `playWhenReady = false` synchronously through the forwarding player. The adapter's internal `InternalState.PAUSED` transition, sleep-fade reset (`CrossfadeExoPlayerAdapter.kt:1411-1421`), hot-swap cancel (`:1379`), and crossfade commit (`:1385-1388`) are all skipped.
- Every fast UI sequence (`PlayPause` + immediate `Next`, slider scrub + play) serializes only by dispatch luck. The code's own history proves it: patch `0032-manual-track-change-silence-fix` exists because racing `clearMediaItems()`/`prepare()` from `MediaServiceHandlerImpl.addMediaItem`/`playMediaItemInMediaSource` produced the #606 silence bug.

#### P0-4. Six writer families, ~75 direct mutation sites, zero arbiter

The handler is a global mutable shared state hub. Inventory (verified):

| # | Writer family | Evidence |
|---|---|---|
| 1 | MediaSession transport (notification, BT, Assistant, Auto) | lands directly on the adapter via `DelegatingForwardingPlayer` overrides — `CrossfadeExoPlayerAdapter.kt:918-937`; bypasses `PlayerEvent` entirely |
| 2 | MediaSession callbacks | `SimpleMediaSessionCallback.kt:112-131` (Next/Prev via `onPlayerEvent`), `:146-152` (**repeat mutates `session.player.repeatMode` directly**), `:211-225`, `:547+` (Auto `onSetMediaItems` does its own `setQueueData`+`loadMediaItem`) |
| 3 | UI / ViewModels | `SharedViewModel.onUIEvent` switch `:1578-1722` (e.g. PlayPause `:1608-1616`, UpdateProgress `:1571-1575`); `BaseViewModel.kt:124-125` `mediaPlayerHandler.reset(); setQueueData(...)` — **every** ViewModel can reset the global queue; ~60 `onUIEvent` call sites |
| 4 | Composables calling the handler directly | `NowPlayingScreen.kt:785-792` (`mediaPlayerHandler.swap(from, to)`, `removeMediaItem`), `AppleMusicQueueView.kt:208`, `ModalBottomSheet.kt:1063` (`loadMore()`) |
| 5 | Feature bridges | `ConnectPlaybackBridge.kt:159/177/343-344` (raw `handler.player.seekTo/volume`), `VaultPlaybackQuarantineCoordinator.kt:82-83` (`resetSongAndQueue` + `addMediaItem` hijacks the queue), `WrappedSoundtrackCoordinator.kt:34,40` (PlayPause), `ListenTogetherPlaybackBridge.kt:226-282` (`handler.player.seekTo(corrected)`) |
| 6 | Glance widgets | `TurntableWidget.kt:252/203/217`, `PlaylistsWidget.kt:259/276/288/333` — mutate via a **Koin-singleton `SharedViewModel`** from the launcher process |

Aggravators:
- **ViewModels as Koin singles:** `composeApp/.../di/ViewModelModule.kt:91,131,166` — `SharedViewModel`'s `viewModelScope` never dies, and it is injected into widgets.
- **Activity as a root Koin single:** `androidApp/.../MainActivity.kt:180-184` `loadKoinModules(module { single<AppCompatActivity> { this@MainActivity } })` — an Activity retained process-wide.
- **Mutable callback vars overwritten and never restored:** `MainActivity.kt:334-337` overwrites `mediaPlayerHandler.pushPlayerError/showToast` with Activity-capturing lambdas; `SimpleMediaService.kt:120-125` overwrites `onUpdateNotification` on every Service `onCreate` — after a release/recreate cycle, callbacks capture dead objects.

There is no command log, no causal tokens on this plane (S29 has them; S06 itself has none), no single chokepoint (`onPlayerEvent` is bypassed by writers 1, 2-partially, 4-partially, 5, and 6). This is the direct substrate for the S29 multi-writer problem audited in the companion report.

#### P0-5. 43-patch monoculture on a pinned upstream submodule is now a structural risk

- 43 ordered patches, 29,892 total lines; `0001-base-core.patch` alone is 5,691 lines; the hot-swap cluster (`0024`–`0030`) is ~5,300 more. Aggregate churn: `core/data` +6,996/−804 across 27 patches, `core/media` +8,227/−977 across 29, `core/domain` +1,312/−31, `core/service/kotlinYtmusicScraper` +2,654/−309.
- `CrossfadeExoPlayerAdapter.kt` is 5,577 lines and is touched by at least 11 patches (`0013, 0016, 0019, 0021, 0024, 0026-0030, 0032-0037, 0042`). Every fix batch since `0028` is a review-of-a-review-of-a-review (`0028` "review critical fixes", `0029` "review batch 2", `0030` "batch 3", `0032-0034` on-device re-fixes of `0033`) — the patch stack is growing by patching its own patches, the canonical late-stage symptom of a fork that refuses to admit it is a fork.
- ADR-023 itself concedes: *"Patch order is now load-bearing across files; renumbering a shipped patch requires a dedicated rebuild commit"* (`docs/adr/ADR-023`, Consequences). CI cost: every one of 7 workflows must apply 43 patches before a shard can compile.

**Verdict:** the submodule+patch mechanism has outlived its purpose. Streamify's differentiators (dual-player crossfade, hot-swap, DSP sink, epoch pins) are *permanent* local features, not upstream-mergeable deltas. The pin never moves and never will; you are paying rebase-on-everything rent for a merge you will never take.

### P1 — High-severity structural smells

- **P1-1. Manual audio focus coordinated by hope.** `CrossfadeExoPlayerAdapter.kt:487-572`: one app-level `AudioFocusRequest`; requested in `play()` (`:1324`), precache promotion (`:2593`), crossfade swap (`:3383`); abandoned only in `stop()`/Cast/`release()`. Pause **never** abandons (focus held while paused, forever, since `release()` is unreachable — see P0-2). Ducked volume writes `currentPlayer?.volume = internalVolume * duckGain` (`:507-539`) — a second, uncoordinated volume write path racing the hot-swap ramp (`:4862-4870`) and Connect `setVolumePercent` (`ConnectPlaybackBridge.kt:175-179`). `isCrossfading` skips duck handling (`:507-539`) — the only crossfade coordination, and it is a skip, not a plan.
- **P1-2. Handler = 47-method god-interface.** `core/domain/src/commonMain/.../handler/MediaPlayerHandler.kt:18-174`: 47 methods (11 suspend, 36 fire-and-forget), 14 properties including **three mutable callback vars** (`onUpdateNotification`, `pushPlayerError`, `showToast`). Every subsystem in the app compiles against all of it; nothing is testable in isolation.
- **P1-3. Service-locator inside DI.** `MediaServiceHandlerImpl.kt:137-139` — the constructor takes six injected repos, then pulls `context` and `player` via raw `getKoin().get()`. The dependency graph is a lie; no test can construct this class without a full Koin container.
- **P1-4. runBlocking on the main thread in lifecycle paths.** `MediaServiceHandlerImpl.kt:2700-2707` (`shouldReleaseOnTaskRemoved` → `runBlocking(Dispatchers.IO) { withTimeoutOrNull(500) { … } }`) called from `onTaskRemoved`/`onDestroy` (main thread); `SimpleMediaService.kt:151` wraps the whole `release()` in `runBlocking`.
- **P1-5. Widget collector stacking.** `androidApp/.../TurntableWidget.kt:94-105` — each `provideGlance` launches `controllerJob.join(); nowPlayingJob.join()` loops on the shared `SERVICE_SCOPE`; the joins never return, so every widget refresh stacks another pair of collectors until the (P0-1) scope death.
- **P1-6. Leaked, never-released `MediaController`.** `SimpleMediaService.kt:117-118` — builds a controller future, adds a listener whose body is `controllerFuture.get()`, discards the controller. A connected MediaController is created and never stored or released.
- **P1-7. Crossfade trigger math reads the outgoing player.** Trigger and fade sizing read the outgoing player's `duration − position` (`CrossfadeExoPlayerAdapter.kt:3205-3216`, `:3438-3450`); `SaavnHotSwapGuard` holds crossfading *before* the remaining-time check (`:193-198`) precisely because "mid-fade remaining/duration are read from the wrong player." The guard papers over a timeline-ownership defect instead of the timeline being owned by one authority.
- **P1-8. `ExoPlayerAdapter.kt` (604 lines) is dead code** — never constructed; still compiled, still reviewed, still confusing.

### P2 — Hygiene

- `SimpleMediaService.kt:47` — unused `exitProcess` import (a fossil of the removed kill-on-exit hack).
- `MediaServiceHandlerImpl.kt:1082-1086` — `stopBufferedUpdate()` documents a bug fix by comment; the loading-state semantics now live in three places.
- Handler holds a `Mutex`-free mix of `@Volatile` + StateFlow + direct player reads; `controlState` initial snapshot reads the player off whatever thread constructs the singleton (`:168-197`).
- `MusicBinder.setActivitySession` (`SimpleMediaService.kt:71-84`) is a public binder API that mutates session activity PendingIntent from any bound client.
- The only component with correct lifecycle hygiene is `ArtworkEnrichingPlayer` (own IO scope, cancelled in `releaseArtworkLoader`, `SimpleMediaService.kt:239, 432-436`) — use it as the internal style reference.

---

## 2. Target Architecture

### 2.1 Ownership: service-scoped `PlayerSession`

```mermaid
flowchart TB
    subgraph Process["Application process (Koin root)"]
        RepoLayer["Repositories / caches / sync (process singletons)"]
    end
    subgraph ServiceScope["Koin *scope* opened in SimpleMediaService.onCreate"]
        Session["PlayerSession (owner)"]
        Adapter["CrossfadeExoPlayerAdapter (lifecycle-managed)"]
        Players["ExoPlayer pool: active / precache / hotswap"]
        Focus["AudioFocusController"]
        SessionCallback["MediaSession callback"]
    end
    UI["composeApp UI / VMs"] --> Session
    Widgets["Widgets / OS / Auto"] -->|"MediaController"| SessionCallback
    Connect["S29 Connect bridge"] --> Session
    Session --> Adapter
    Adapter --> Players
    Session --- Focus
    Session -->|"state (StateFlow)"| UI
    Session -.->|"read-only"| RepoLayer
```

Key moves:

- **`single` → `scope`:** `SimpleMediaService.onCreate` opens `koinScope = getKoin().createScope("player")`; the handler, adapter, session callback, bitmap loader are `scoped { }` inside it; `onDestroy` closes the scope, which cancels a scope-owned `SupervisorJob`. Reopening the service = fresh, clean graph. No shared `SERVICE_SCOPE` singleton.
- **Widgets stop touching `SharedViewModel` and the handler.** Widgets speak `MediaController` to the session — the only sanctioned IPC for out-of-process UI. Kill the `single<AppCompatActivity>` and the handler callback vars (P0-4) in the same PR.

### 2.2 Fork or absorb `core/`?

**Absorb. Formally.** Recommendation: create `streamify-modules/player-engine` (or move into `core/` as a first-party fork with vendored history) by replaying the 43 patches into a single squashed import, then delete the submodule pin. Rationale:

- The pin has never moved and the patch series only grows; the "we can still track upstream" option is theoretical while the cost is paid daily (7 CI workflows × 43-patch application, `--ignore-whitespace` fragility, review-of-review batches `0028`–`0030`, `0032`–`0034`).
- Three of the four patch clusters (Saavn provider, hot-swap/epochs, DSP sink + player pool) are product differentiators that will never be upstreamed to a Metrolist-lineage repo.
- Keep *mechanical* upstream cherry-picks as a one-way `git cherry-pick`/rebase flow from the (now explicit) fork, instead of a 43-step apply-on-top-of-pinned-SHA dance.

---

## 3. Missing Unit & Integration Test Matrix

What exists is genuinely good for pure decisions (`SaavnHotSwapGuardTest`, `PlayerPoolPolicyTest`, `StreamifyDspAudioSinkTest`, `ManualTrackSwitchFixTest`) but *everything bound to ExoPlayer is explicitly untested* — the docs admit it: "No unit harness exists for the swap itself (ExoPlayer-bound)" (S06 page, line 37); "No unit harness exists for the ticker or adapter getters" (line 42). The missing seams:

| # | Missing test | Class | Why it needs a seam | Seam to extract |
|---|---|---|---|---|
| U1 | **Scope-death determinism**: after `release()`, every public entry point is a no-op or throws a typed `PlayerReleasedException` — never silently does half the work | Unit (JVM) | P0-1 is *exactly* this bug and has no test | `PlayerSession` gets an explicit `Released` terminal state; inject `scopeFactory` so tests can cancel and probe |
| U2 | **Transport ordering**: `play();pause();play()` interleavings produce the same final player state as the synchronous contract requires (no lost pause, no stuck `InternalState.PLAYING`) | Unit | P0-3 | Extract `PlayerTransport` interface (play/pause/seek/prepare/swapDelegate) behind a scripted fake; the adapter's `coroutineScope.launch` bodies move behind it |
| U3 | **Release-vs-transport race**: `release()` concurrently with in-flight commands — currently the `SimpleMediaService.release()` path queues a pause then cancels the scope | Unit | P0-1/P0-3 combined | Same `PlayerTransport` seam + virtual time (`runTest` + `TestDispatcher`) |
| U4 | **Hot-swap end-to-end with fake players**: lead/seek/ramp/promote sequence, incl. `READY` timeout, drift re-seek, mid-ramp abort restores volume | Unit (JVM) | S12 interlock | `PlayerTransport` + `FakeClock` (no `SystemClock` in logic — inject `monoClock`) |
| U5 | **Audio focus × crossfade × hot-swap matrix**: focus loss during `SWAPPING` ramp; duck during `CROSSFADING`; abandon on release | Unit | P1-1 | `AudioFocusPort` expect/actual (request/abandon/duck events as a flow) |
| U6 | **Multi-writer arbitration**: two writers (UI + Connect + widget command) issuing overlapping mutations resolve in command order with causal-token echo suppression | Integration (JVM) | P0-4 | `PlaybackCommandGateway` with a fake `PlayerSession` |
| U7 | **Queue serialization determinism**: `SET_QUEUE` window slicing vs local queue ops (S29 `PlaybackGateway` staged queue) | Unit | P0-4/S29 | Existing `PlaybackGatewayAndWatchdogTest` extended to assert *local* player never mutated while `CONTROLLER` |
| U8 | **Media3 contract conformance**: a robot test that after every public transport call returns, `playWhenReady`/state are already consistent (no one-dispatch-hop staleness) | Unit | P0-3 | Same `PlayerTransport` seam, asserting synchronicity via a main-thread probe |
| I1 | **Service lifecycle integration**: swipe-away → reopen → playback still fully functional (crossfade + focus + hot-swap) — catches P0-1/P0-2 regressions end-to-end | Instrumented (CI, `LaunchSmokeTest` extension) | P0-1/2 | None — this is the acceptance test for the scope fix |
| I2 | **Audio-focus soak**: background/foreground/loss-transient cycles over a crossfade-heavy playlist; assert focus is not held after `stop` | Instrumented | P1-1 | — |

---

## 4. Pragmatic Strangler-Fig Migration Plan

Guiding constraints: no feature freeze; Android/Vivo/Desktop/Web/iOS keep compiling at every step; each phase lands independently valuable and is revertible behind a flag or a small diff.

**Phase 0 — Harness before surgery (1–2 weeks, parallel-safe)**
- Land seams U2 (`PlayerTransport`) and U5 (`AudioFocusPort`) behind the *existing* public API — zero behavior change.
- Backfill tests U1–U8 against the current implementation; expect failures that document today's bugs (P0-1, P0-3) as red tests, then use them as the acceptance criteria for Phases 1–2.

**Phase 1 — Fix the two liveness bombs without moving anything (≤1 week)**
1. `MediaServiceHandlerImpl.release()` stops cancelling the shared scope: cancel only the handler's own jobs; open a service-owned `SupervisorJob` in `SimpleMediaService` and pass it in (temporary bridge: Koin named scope `"playerSessionScope"` created in `Service.onCreate`).
2. Call `CrossfadeExoPlayerAdapter.release()` from `SimpleMediaService.onDestroy` (guarded by the same `shouldReleaseOnTaskRemoved` gate), and make `release()` idempotent.
3. Route the two `runBlocking` paths (P1-4) through a cached `StateFlow` of the preference read at startup.
4. Fix the `MainActivity` memory leak (remove `single<AppCompatActivity>` and mutable callback vars).
- Ship as patch `0044` under the existing series discipline (or, if Phase 3 has landed, directly in-tree). Acceptance: U1/I1 green.

**Phase 2 — One chokepoint for writers (2–3 weeks, incremental by writer family)**
- Promote `PlaybackGateway` into `core/domain` as `PlaybackCommandGateway`; extend it with the verbs the bypass writers need.
- Migrate writers in order of blast radius: (a) composables `NowPlayingScreen.kt:787/791`, `ModalBottomSheet.kt:1063`; (b) session-callback direct writes (`SimpleMediaSessionCallback.kt:146-152`); (c) `BaseViewModel`/`SharedViewModel` queue surgery; (d) feature bridges (Vault, Wrapped, ListenTogether) behind quarantine-aware commands; (e) widgets → `MediaController`.
- Each family migration is one small PR with a U6-style test. No big-bang: the gateway passes through to the handler until that family's commands are converted.
- Delete the three mutable callback vars; replace with an events flow on the state (the S06 state flow already carries everything the UI needs).

**Phase 3 — Absorb the player engine (1 week of mechanics + tail of history)**
- `git subtree`/squash-import the patched `core/media` + relevant `core/data`/`core/domain` files into `streamify-modules/player-engine` (or fork `core/` in-tree); `settings.gradle.kts` includes the module directly; submodule pin deleted for these paths.
- CI stops applying ~30 of the 43 patches (the media/data ones); the patch README shrinks to the scraper cluster.

**Definition of done for S06:** swipe-away/reopen is invisible to the user; `CrossfadeExoPlayerAdapter.release()` and audio focus abandonment run reliably on service destruction; `MainActivity` is not leaked in Koin; and `git log` in `core/` is empty because `core/` is absorbed natively.

---

*Cross-references: multi-writer arbitration with S29 is audited in `AUDIT-S29-S11-continuity-and-sync.md` §1/§2; the provider hot-swap's codec/timeline risks in `AUDIT-S12-stream-resolution.md` §1.*
