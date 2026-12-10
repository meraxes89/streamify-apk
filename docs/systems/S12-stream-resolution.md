---
id: S12
title: Stream resolution
tier: feature
status: active
owner: resolver
sources: [core/service/kotlinYtmusicScraper/, server-rs/src/stream/]
tests: [core/service/kotlinYtmusicScraper/src/commonTest/]
---

# S12 — Stream resolution

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- YouTube Music extraction tiers, cipher solving, SABR/progressive stream handling and the range gateway client.

## Does not own

- Catalog metadata (S13), playback (S06).

## Current truth

- Client and server share the resolver contract; server owns the gateway and cache.
- JioSaavn 320 kbps AAC provider (#541, `patches/core/0002-jiosaavn-stream-provider.patch`, [ADR-023](../adr/ADR-023-core-patch-series-jiosaavn.md)): `StreamRepositoryImpl.getStream` races a JioSaavn resolution against `youTube.player` under a 2.5 s bound (sequential on the player response's metadata when no local `SongEntity` row exists to race at keypress time). The catalogue client, pure-Kotlin DES/ECB decrypt of `encrypted_media_url` and the collision-guarded matcher subset live in `kotlinYtmusicScraper/.../jiosaavn/`; the `_320` CDN rewrite fires only when the catalogue reports `320kbps == "true"`.
- Swap policy (`core/data/.../JioSaavnPolicy.kt`, BitChord's rule): a matched stream replaces the YouTube format only when it reports `> 96` kbps and gains at least 96 kbps over the format YouTube actually served — 320 AAC displaces ~160 kbps Opus, never Premium 256 kbps Opus, and unknown-bitrate renditions never win. Any miss, timeout or ambiguous catalogue collision (conflicting albums with no uniquely fullest credit) falls back to the unchanged YouTube path. On a win the JioSaavn `NewFormatEntity` (`audio/mp4`, `mp4a.40.2`, 1 h expiry) is inserted before the URL is emitted and `ExtractSource` records `JioSaavn · N kbps AAC`, so the main player's quality label follows the stream actually playing.
- `*.saavncdn.com` URLs bypass the `is403Url` HEAD probe in `StreamRepositoryImpl` — a refused HEAD there reads as a dead URL and would discard playable streams.
- Cache/source audit (#551, `patches/core/0006-jiosaavn-cache-audit.patch`): an unknown rendition bitrate is stored as null instead of a guessed 320 kbps (the `ExtractSource` label claims kbps only when known); `StreamRepository.racingVideoIds` tracks in-flight JioSaavn resolutions and clears on settlement, failure and cancellation (the player badge's "Upgrading quality" signal); and a one-time purge (`DatabaseDao.deleteYouTubeNewFormats`, gated by `JioSaavnPolicy.shouldPurgeYouTubeCache` + the `jioSaavnCachePurged` DataStore flag, run from `SharedViewModel` init) deletes pre-JioSaavn YouTube rows so a cached serve cannot pin a track to a stale ~150 kbps stream it would never re-race. JioSaavn rows (itag 0) always survive.
- Saavn-first cached-track upgrade (#557, `patches/core/0007/0008/0009-*.patch`): cached tracks no longer pin to their incumbent provider — a warm YouTube row triggers a direct Saavn attempt on first hit (Saavn-only against the row's known bitrate when local song metadata exists, else the shared `getStream` race), joining the detached single-flight attempt for at most 1200 ms before falling back to the warm cache while the race settles to its 2500 ms cap. Providers are namespaced in the player cache (`saavn:$mediaId` vs `$mediaId`, `SaavnCacheKeys` in `domain`) so codec provenance survives format-row expiry and the two encodings can never mix under one key; attempt throttling lives in a standalone `saavn_attempt.db` (no `new_format` schema change) with split TTLs (no-match 4h, bitrate-rejected 24h, transient 15m + 3-strike/5m circuit breaker, offline unstamped) behind the `jioSaavnCacheUpgradeEnabled` kill switch. Covered by `JioSaavnUpgradePolicyTest`, `SaavnAttemptStoreTest` and `SingleFlightUpgradesTest`.
- Scored matcher parity (`patches/core/0017-saavn-matcher-scoring-parity.patch`, [ADR-024](../adr/ADR-024-saavn-resolution-store-determinism.md)): the matcher subset now ports BitChord's `score()` — duration is scored (tight ≤3s, loose ≤30s, ≤90s with a credited artist) instead of vetoing past ±3s, title cores rescue by containment, an exact title+runtime (≤2s, never for video targets) may stand in for a disagreeing credit, and album-carried version markers complete a row in the two safe directions; explicit-mismatch and conflicting-album vetoes are unchanged, romaji/NFKC remain deferred. `resolve()` opens up to 3 ranked candidates per query (thin/unlabelled renditions refuse their own row, not the query) and logs per-reason refusal counts (`JioSaavn matcher rejects for '…': {TITLE=…, …}`; never URLs).
- Persistent resolution store (`patches/core/0018-saavn-resolution-store.patch`, ADR-024): `saavn_attempt.db` v2 adds `saavn_resolution(video_id, saavn_id, kbps, verdict, judged_against_bps, matched_at)` — the catalogue **id**, never the URL. Every win records `WON`; bitrate rejections record the row bitrate judged against and stand only while it is unchanged. Upgrade attempts consult the store before the gate: a `WON` resolution resolves by id (`YouTube.resolveSaavnById`, one `getDetails` round-trip) judged fresh against the warm row, a stale mapping is deleted and falls through to search, and no resolution on a fully cached play serves the warm copy immediately with detached discovery (S06). Android serves both stores from one shared instance; JVM/iOS actuals are in-memory (session-scoped).
- Library convergence scan (`patches/core/0019-saavn-library-scan.patch`): `StreamRepository.scanCachedForSaavn` sweeps fully cached ids sequentially, metadata only — verdict-current tracks cost one store read, the rest join the single-flight attempt a play would start. Triggered from the precache path in `CrossfadeExoPlayerAdapter` at most once per 5 minutes (S06), so an existing YouTube-cached library converges to proven Saavn identities without replays; byte fetching stays with playback/precache.
- Uncapped Saavn network opens (`patches/core/0020-saavn-network-opens-uncapped.patch`): resolver *network* opens for provider-native rows (itag 0, upgrade pass on — `servesSaavnUncapped`) no longer subrange-cap to the 5MiB chunk, so `CacheDataSource` reports the true length to the parser and a weak-network stall pauses inside one continuous stream instead of hitting a fake mid-file EOF and loader/adapter retry churn (the reported 5–20s silent starts on poor signal, cured by seeking; ~1MiB Saavn chunks at 50–200KB/s match the window exactly). Cache-hit opens keep the cap (mid-play eviction re-check) and YouTube opens keep theirs (googlevideo paces unbounded reads); toggle-off remains byte-identical. Pinned by `SaavnNetworkOpenTest`.
- Stale-row refresh guard (#561, `patches/core/0011-update-format-conditional-refresh.patch`): `updateFormat`'s player()-response write is now a conditional `refreshNewFormatIfUnchanged` update (`expired_time` + `cpn` + the three playback-tracking URLs, gated on `videoId` + the snapshot's `expired_time` + `audioUrl IS :oldUrl`) instead of a full-row `@Update` of the pre-call snapshot, so a JioSaavn upgrade row inserted during the `player()` window (detached attempt past the blocking budget, in-flight prefetch) can no longer be overwritten by the stale YouTube snapshot with a fresh expiry. Unchanged-row behaviour is identical; a changed row updates 0 rows and is logged. Covered by `NewFormatConditionalRefreshTest` (real Room database). `invalidateFormat`'s full-row write is unchanged (no network window).
- Deterministic stream-health probes (#562, `patches/core/0012-deterministic-stream-health.patch`): extractor tier health (`checkStreamHealth`, android + jvm `BraveNewPipeUtils`) and `YouTube.newPipePlayer` no longer decide on one `randomOrNull()` HEAD probe — candidates are the required-itag (`ITAG.AUDIO`/`VIDEO`), de-duplicated URLs in list order, probed sequentially (cap 3, early exit on 2xx) and folded by the commonMain `streamHealthVerdict` (any 2xx healthy; `REJECTED_BY_CDN` only when every probe is 401/403; mixed/network/empty stays `NETWORK_ERROR`), so one stale URL among healthy ones can neither reject the tier nor trigger the local tier's `faradayDecoder.invalidate()` cipher-solver eviction, and a stray 403 no longer fails the whole `newPipePlayer` call. Same URL list always yields the same verdict; pinned by `StreamHealthTest` (`commonTest`).
- Session-pin stability (#564, `patches/core/0013-saavn-session-pin-stability.patch`): `SaavnSessionPins` are first-writer-wins — a position-0 re-open (non-fast-start M4A, seek-to-start, retry) or a concurrent precache/loader resolution of the same mediaId can no longer flip the pinned provider after chunks were served under it (mid-stream Opus/AAC byte mixing), and position-0 opens with a pin route by that pin instead of re-deciding. A `BlockingBudgetExceeded` upgrade pins YOUTUBE like a settled non-win — chunk 0 serves from the warm YouTube cache immediately, so the provider is decided by what is served and the detached race's Saavn row applies from the next play — with position-0 decisions serialized per mediaId (striped locks) so racing chunk-0 opens cannot both re-decide, the null-pin branch preferring YouTube when both namespaces have bytes at the position, and the adapter clearing the pin at each fresh load/precache starting at 0 so repeat plays re-decide instead of inheriting a previous play's fallback. The cross-track global `lastKnownUpgradeOn` flag is gone — the null-pin branch reads the Saavn preferences fresh. Covered by `SaavnSessionPinsTest`.
- Single-flight settled-entry replacement (#565, `patches/core/0014-singleflight-completed-replacement.patch`): `SingleFlightUpgrades.execute` treats a completed entry as absent under the mutex and replaces it synchronously, so a call arriving after settlement — before the launched cleanup coroutine removes the entry — starts a fresh attempt with fresh gate/TTL/online evaluation instead of rejoining the completed deferred and being served the leader's stale outcome (e.g. an offline prefetch leader's instant skip served to an immediately-following online play). Concurrent in-flight joiners still share the leader's result and its captured gate inputs (leader-wins, now documented in the class KDoc; splitting the key by online state would double-stamp concurrent attempts). Covered by `SingleFlightUpgradesTest` — the former `delay(200)` cleanup workaround is gone.

## Interfaces

- Query → resolver tier → signed stream URL → S06 data source.

## Decisions and specs

- Spec: [01_stream_resolution.md](../architecture/engines/01_stream_resolution.md)

## Known limits / debt

- Retry policy has no backoff/jitter historically; upstream YouTube churn is constant.

## Refinement backlog

- Add one shared retry schedule and document tier fallback order.

<!-- doc-verified-against: 152606a67d2df0f4a0117a6520c1528136599277 -->
