---
id: ADR-024
title: Persistent JioSaavn resolution store and scored matcher parity
status: Accepted
date: 2026-12-10
verified: 152606a67d2df0f4a0117a6520c1528136599277
---

# ADR-024: Persistent JioSaavn resolution store and scored matcher parity

## Context

1. **Hit-rate gap vs BitChord (#541/#557 follow-up):** the #541 kang ported
   BitChord's JioSaavn client and win policy but only a strict subset of its
   matcher (exact title core, ±3 s duration hard filter, single candidate
   per query), so tracks BitChord proves were refused — notably YouTube
   runtimes drifting 3–30 s from the Saavn album cut.
2. **No durable identity:** every play re-ran search-and-match. A miss
   stamped `NO_MATCH` (24 h) or `BITRATE_REJECTED` (7 d) froze the track,
   the 1 h format row expired under a days-old cache, and a cached YouTube
   copy waited up to the 1200 ms blocking budget before serving.
3. **BitChord's determinism is session-scoped** (`StreamChoice`, 15 min TTL
   in-memory) plus provider-namespaced cache bytes. Streamify can do
   strictly better with the standalone `saavn_attempt.db` from #557 — no
   Room schema change, no submodule pin move.

## Decision

1. **Scored matcher parity (`0012`):** `JioSaavnMatcher` ports BitChord's
   `score()` semantics minus romaji/NFKC (still deferred, commonMain has no
   `Normalizer`): title containment rescue for cores >3 chars, version
   markers completable from the candidate album in the two safe directions,
   duration scored (tight ≤3 s, loose ≤30 s, ≤90 s with a credited artist),
   credits-disagree override at exact title + ≤2 s runtime (never for video
   targets), credited rows ranked above override rows. Explicit-mismatch
   and conflicting-album vetoes are unchanged. `JioSaavnService.resolve`
   opens up to 3 ranked candidates per query, skipping thin/unlabelled
   renditions per row instead of abandoning the query, and logs per-reason
   matcher refusal counts.
2. **Persistent resolution store (`0013`):** `saavn_attempt.db` v2 gains
   `saavn_resolution(video_id, saavn_id, kbps, verdict,
   judged_against_bps, matched_at_ms)`. The **id** is stored, never the URL.
   Every win path (cold `getStream`, Saavn-only, by-id) records `WON`;
   bitrate rejections record the row bitrate they were judged against and
   stand only while that row bitrate is unchanged. Upgrade attempts consult
   the store first: a `WON` resolution resolves by id in one `getDetails`
   round-trip, judged fresh against the warm row; a stale/deleted mapping
   falls through to search. Android backs both stores with one shared
   instance; JVM/iOS are in-memory (session-scoped, like the attempt store).
3. **Non-blocking cached plays (`0013`):** in the Media3 resolver, a fully
   cached YouTube copy with **no** stored resolution serves immediately and
   discovers Saavn on the detached single-flight — the session pins to
   YouTube, so providers never flip mid-track. A stored resolution keeps
   the existing bounded blocking path, now by-id instead of by-search.
4. **Library convergence + shorter retries (`0014`):**
   `StreamRepository.scanCachedForSaavn` sweeps already-cached ids
   sequentially (metadata only; verdict-current tracks cost one store read),
   triggered from the precache path at most once per 5 minutes. Attempt
   TTLs shorten to no-match 4 h / bitrate 24 h / transient 15 min (circuit
   breaker unchanged); an offline skip is still never stamped.

   *Series numbering note (added on renumbering, decision unchanged): the patches above shipped as `0017`–`0020` after main landed `0011`–`0016`, with `0021` carrying post-review fixes (by-id gate parity, row-less by-id wins, sweep eligibility/timing, matcher comment accuracy).*

## Consequences

- Positive: a track proven once plays Saavn deterministically thereafter —
  by-id resolution, no matcher variance, no stamp freezes, no 1 h row
  expiry in the way. Cached libraries converge in the background without
  replays, and first-byte latency on a cache hit never waits on discovery.
- Positive: matcher refusals are now counted by reason in logs, so any
  remaining hit-rate gap is attributable instead of anecdotal.
- Negative: patch number `0011` is reserved by another in-flight branch;
  this series ships as `0012`–`0014` and its hunks must rebase-check if
  `0011` lands first touching the same files.
- Negative: resolutions are catalogue facts with no expiry — a catalogue
  row that is retitled/replaced server-side is detected only when its
  by-id stream disappears or drops below the floor (then deleted and
  re-searched), or when the judged bitrate changes.
- Negative: desktop/iOS resolutions are session-scoped (in-memory actuals),
  so cross-restart determinism there relies on the cold race re-proving.

## Compliance

- Matcher behaviour is pinned by `JioSaavnMatcherTest` (drift scoring,
  containment, credits override, album markers, collision guard) and
  `JioSaavnServiceParseTest` (candidate attempts); store behaviour by
  `SaavnResolutionStoreTest` and the verdict-currency cases in
  `JioSaavnUpgradePolicyTest`.
- The series applies cleanly in order on pristine `core@8413a25`
  (`git apply --check` per `patches/core/README.md`); toggle-off legacy
  flow remains byte-identical (both prefs gate every new path).

---

<!-- doc-verified-against: 5a576f8b164e74af77dd3e02087f953d48aac584 -->
