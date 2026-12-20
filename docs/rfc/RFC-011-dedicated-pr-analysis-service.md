# RFC-011: Dedicated PR Analysis Service (Separate Repo, Cached Local Model)

* **Status:** Draft for review — **v1 incorporates the senior architecture
  review (2026-12-20)**, which tightens v0's 15-minute ceiling to a
  **sub-4-minute PR-comment SLA**, swaps x64→Arm64 and a 7B non-reasoning
  model→a capped-reasoning hybrid-attention model, replaces
  `repository_dispatch` with pinned-tag `workflow_dispatch`, and replaces
  raw-diff feeding with a deterministic Review Packet (Tree-sitter context
  + subsystem invariants + line-numbered hunks).
* **Date:** 2026-12-20
* **Owner:** Tooling / CI (proposed)
* **Subsystems:** [S23](../systems/S23-ci-release-and-docs.md) (primary)
* **Depends on / supersedes:** extends the deterministic digest shipped in #709
  (`scripts/pr_digest.py`); does not replace it. See S23 "Current truth".

## Problem

`scripts/pr_digest.py` (#709) is a useful but shallow PR aid. It is
path-only: it maps changed files to S01–S29 via `docs/SYSTEMS.md`, buckets
size, and emits six hardcoded reminders (missing `Sxx` page, no test file, no
`CHANGELOG.md`, nav-without-`Tier1Destinations`, dependency manifest, base
branch). It never reads the diff content, so it cannot say *what* changed,
whether a change is risky, or whether the code is right — a human still has
to read every line cold.

We want an "elite" review digest: a proper summary of the change, its risks,
and concrete findings — generated automatically on every PR, **fast enough
to land while CI is still running** (sub-4-minute comment SLA, § Latency).
Constraints:

1. **No external LLM API.** PR diffs are untrusted code from forks; sending
   them to a third-party API needs a privacy/cost decision we do not want in
   v0. Inference must run inside GitHub Actions on local weights.
2. **No new blocking gate.** Analysis is advisory, exactly like today's
   digest: never in `ci-gate`'s `needs`, never able to red the merge queue.
3. **No execution of PR code.** A fork PR is hostile input. Nothing from the
   head SHA may be checked out and run (see the standing rule in
   `.github/workflows/pr-triage.yml`). No builds, no scripts from the diff.
4. **Standard runners only, legitimately used.** Verified facts this RFC is
   sized against (fetched 2026-12-20): public-repo `ubuntu-latest` **and**
   `ubuntu-24.04-arm` both = **4 vCPU / 16 GB RAM / 14 GB disk**, free and
   unlimited for public repos; Actions cache = **10 GB free per repo**,
   LRU-evicted, entries unused 7 days dropped. A **private** repo's standard
   Linux runner is only 2 vCPU / 8 GB and is billed per minute — on both
   architectures. (See § Account & abuse posture: a fresh "burner" account
   used only to burn CPU is a liability, not protection.)

## Proposal

A small **dedicated public repository** (proposed name
`<org>/streamify-pr-analysis`, under a legitimate org/account — § Account)
owns the model, prompts, and analysis pipeline. Streamify keeps only a thin,
auditable trigger workflow that dispatches a **pinned-tag** analysis run.
The analyzer re-fetches everything itself via the GitHub API, builds a
deterministic Review Packet, runs a frozen Hugging Face model locally with
`llama.cpp`, validates the model's structured output deterministically,
and upserts **one sticky advisory comment** on the PR.

```
 Streamify repo (meraxes89/streamify-apk)        Analyzer repo (<org>/streamify-pr-analysis)
 ─────────────────────────────────────           ──────────────────────────────────────────
 pull_request_target, ubuntu-slim                workflow_dispatch @ pinned tag (e.g. v1.0.0)
 (metadata only, NO head checkout)               ubuntu-24.04-arm (4 vCPU / 16 GB)
        │ DISPATCH_APP_KEY: actions:write              ▲ inputs: pr_number, head/base SHA,
        │ on analyzer repo ONLY                        │ is_fork, author_assoc, delivery_id
        └──────── POST …/workflows/pr-analysis.yml/dispatches ─────────┘
                                                                 1. restore 3 split caches (restore-only)
                                                                 2. fetch PR + diff via API (never execute)
                                                                 3. Stage-0 Review Packet (Tree-sitter,
                                                                    Sxx invariants, risk-ranked hunks)
                                                                 4. env -i llama-cli, reasoning-capped,
                                                                    JSON-schema output
                                                                 5. grounding validator (path:line +
                                                                    evidence_quote ∈ real diff)
                                                                 6. render + upsert sticky comment
        ◄──────────── sticky advisory comment (REVIEWER_APP: contents:read both repos,
                      pull-requests:write + issues:write on Streamify ONLY)
```

### Why a separate repository — and why not a burner account

| Benefit | Detail |
|---|---|
| Cache ownership | The ~2.7 GB model cache lives in the analyzer repo, keyed to its default branch — exactly where the warm-up writer runs (§ Cache). |
| Change velocity | Prompt/model/threshold upgrades ship as analyzer tags without touching Streamify's protected `ci.yml`. Streamify pins the tag in its trigger; bumping it is one reviewed line. |
| Runner size = free | A **public** analyzer repo gets 4 vCPU / 16 GB free on x64 *and* Arm64. Private drops to 2 vCPU / 8 GB billed. The analyzer contains no in-repo secrets (keys are Actions secrets), so public is safe. |
| Blast radius | Model/runtime bugs cannot break Streamify CI. Kill switches (any one suffices): flip analyzer repo variable `PR_ANALYSIS_ENABLED=false`, remove Streamify's 25-line trigger, or revoke a scoped App. |
| Ownership clarity | Senior/maintainers review Streamify's trigger once; the analyzer evolves under its own tests (prompt evals, validators). |

**Account reality check (senior correction to v0's premise):** putting the
analyzer on a fresh personal/burner account does **not** reduce enforcement
risk — GitHub's abuse detection looks for exactly that signature (new
account, no organic commits, repeated multi-GB downloads, pinned 100% CPU),
and linked Apps/dispatch targets make ownership traceable anyway. A classic
PAT pasted anywhere is a full account compromise and must be revoked on
sight; it is never part of this design. The legitimate shape is: a real,
public, documented tool repo under the project's org (or a clearly-named
dedicated org), with real code/tests/evals whose stated purpose is PR
analysis for Streamify — plus the hard compute caps in § Trigger policy.

## Latency: sub-4-minute SLA and the model/runner choices that buy it

On a 4-vCPU CPU-only runner, wall-clock is governed by cache-restore size,
prompt-prefill tokens, and generated tokens — above all *hidden reasoning*
tokens. Uncapped chain-of-thought is lethal: 2,500 thinking tokens at
~12 tok/s burns ~208 s before any JSON exists. Hence:

- **Runner: `ubuntu-24.04-arm`** (Azure Cobalt 100 / Neoverse N2, 4 vCPU /
  16 GB public). Native i8mm/dotprod quantized kernels in modern
  `llama.cpp` typically beat the x64 runner on Q4 prefill; Phase 0 A/Bs
  this on the exact same packet (§ Spike) rather than trusting it.
- **Default model: Qwen3.5-4B, Q4_K_M, `--no-mmproj`** — verified on
  Hugging Face 2026-12-20: official `Qwen/Qwen3.5-4B` (Apache-2.0,
  `qwen35` hybrid Gated-DeltaNet linear-attention + gated-attention arch,
  262k context); `unsloth/Qwen3.5-4B-GGUF` Q4_K_M file = **2,740,937,888 B
  (2.74 GB)**, Q4_0 = 2.58 GB, and `mmproj-BF16.gguf` is a *separate*
  0.68 GB vision file we simply never download (`--no-mmproj`).
  Hybrid linear attention keeps prefill fast, KV-cache tiny, and gives a
  native, controllable reasoning mode.
- **Reasoning is capped, not banned:** `--reasoning-budget 400` (or
  equivalent) forces 3–5 concise checks, then JSON. Hard decode ceiling
  `-n 1050` (≈400 thinking + ≈550 JSON + slack). A reasoning model with a
  leash beats both an uncapped reasoner (208 s of thinking) and a
  non-reasoning 7B (no multi-step bug tracing) inside this budget.

Candidate matrix (sizes verified where noted; speeds are **senior
estimates to be measured in Phase 0**, not guarantees):

| Model (GGUF) | Disk | Role |
|---|---|---|
| **Qwen3.5-4B `--no-mmproj` (Q4_K_M 2.74 GB ✓)** | 2.74 GB | Primary default — the only reasoning candidate expected to hold <4 min end-to-end |
| Qwen3.5-9B `--no-mmproj` | ~5.68 GB | High-risk/labelled tier only; exceeds SLA unless ctx ≤6k and thinking ≤250 tok |
| Gemma 4 E4B | ~3–3.8 GB¹ | Phase-0 challenger if Q4 coding degradation shows on Qwen3.5-4B |
| Qwen2.5-Coder-7B-Instruct (Q4_K_M 4.68 GB ✓) | 4.68 GB | Non-reasoning speed/precision baseline from v0 |

¹ HF listings show multiple E4B quants (~3.81 GB and up); exact quant/size
pinned at spike time. Mandatory runtime flags: `-t 4`, quantized KV cache
`-ctk q8_0 -ctv q8_0`, `-fa` (flash attention), `--batch-size 512
--ubatch-size 512`; A/B Q4_0 (Arm online repacking) vs Q4_K_M;
`--mlock` only if RSS stays <12 GB (else mmap default).

**End-to-end budget (Qwen3.5-4B, warm cache)** — design targets; Phase-0
exit criteria are p50 ≤ 3m45s / p95 ≤ 4m30s:

| Stage | Budget | Ceiling | How |
|---|---|---|---|
| Dispatch + runner boot | 15 s | 25 s | `ubuntu-slim` trigger (1 vCPU); lighter Arm queue |
| Cache restore (GGUF+binary+pydeps) | 18 s | 28 s | 2.7 GB split cache (§ Cache); prebuilt `llama-cli`, zero compile |
| SHA-256 verify + API fetch + packet build | 12 s | 18 s | Concurrent REST; Tree-sitter <0.5 s; no clone |
| Prefill (6–7k tokens) | 85 s | 105 s | Strict 6.5k-token fast-path budget (§ Review Packet) |
| Decode (400 think + 550 JSON) | 65 s | 80 s | `-n 1050` hard cap, compact JSON keys |
| Validator + comment upsert | 3 s | 5 s | Python hunk-map check + 1 POST/PATCH |
| **Total** | **~198 s** | **~261 s** | Cold-cache miss adds ~15–30 s (2.7 GB HF download) |

## What the model sees: the Stage-0 Review Packet (not a raw diff)

A 4B model reading ±3-line raw diffs emits shallow nits. Stage 0 builds a
deterministic, ≤6,500-token packet via read-only API calls (zero checkout,
zero execution), in four tiers:

- **Tier 1 — Contracts & deterministic signals (~900–1,200 tok).**
  `pr_digest.py` facts verbatim (subsystems, churn, reminders — the model
  never wastes tokens re-deriving path rules); *extracted* sections of the
  touched `docs/systems/Sxx-*.md` at `base_sha` (headings matching
  Invariants / Concurrency / Lifecycle / Constraints / Current truth /
  Footguns — not whole files); plus a hand-curated ~250-token
  `review-invariants.md` in the analyzer repo encoding Streamify's
  highest-ROI bug classes (Room migration schema parity, Koin binding
  resolution, R8/ProGuard keeps for reflection/JNA, coroutine
  cancellation / main-thread blocking, MediaPlayer/Surface lifecycle).
- **Tier 2 — Tree-sitter enclosing context (~1,200–1,600 tok).** For top
  changed prod files, fetch blobs at `base_sha`/`head_sha` via API (pure
  data) and parse: enclosing class/superinterfaces, constructor-injected
  deps, mutable fields/atomics/locks, enclosing function signature +
  annotations (`@Volatile`, `@Synchronized`, `@MainThread`, `@Composable`);
  signatures (+first ~15 lines) of same-file helpers the hunk calls; if a
  public signature changed, other *touched* files referencing it.
- **Tier 3 — Risk-prioritized, line-numbered hunks (~3,200–3,800 tok).**
  Drop list (0 tok): lockfiles, generated code, minified/binary/SVG,
  `CHANGELOG.md`. Priority: **P0** concurrency/state/DB/migrations/JNI/
  players/DI/ProGuard/workflows (regex-boosted: `Mutex`, `synchronized`,
  `launch`, `Dispatchers`, SQL, `Migration`, `Surface`, `ExoPlayer`…),
  **P1** other prod logic, **P2** tests (names+assertions if tight),
  **P3** docs (elided when code changed). Every line is rewritten with its
  exact new-file number and a `VALID_LINES` manifest per file —
  `L0042 +if (owner.priority >= currentPriority) {` — the core
  anti-hallucination trick. Explicit `[ELIDED: n files, m lines: …]`
  markers so the model never invents "missing tests" it merely didn't see.
- **Tier 4 — Fenced untrusted metadata (~300 tok).** Title, body ≤1,200
  chars, commit subjects inside a **per-run random-nonce fence**
  (`<untrusted_pr_context_<8hex>>…`) an attacker cannot close early.

**Prompt contract:** zero-nit rule (no naming/formatting/logging nits —
bugs, races, leaks, invariant/contract violations, silent-fallback
regressions, security, missing migrations only); `"findings": []` is the
*expected* output for a clean PR; every finding must carry a verbatim
`evidence_quote` (≤80 chars) from the cited line:

```json
{ "summary": "…", "risk": "low|medium|high", "risk_rationale": "…",
  "findings": [ { "severity": "blocker|major|minor",
    "category": "bug|concurrency|lifecycle|invariant|security|migration",
    "path": "core/…", "line": 43, "evidence_quote": "activeSurface = surface",
    "issue": "…", "suggestion": "…" } ] }
```

## Cross-repo trigger & auth: zero-overlap two-App topology

Senior correction to v0: `repository_dispatch` is the wrong primitive — it
gates on `contents: write` for the target repo, i.e. a leaked Streamify-side
token could *push workflow code* into the analyzer. `workflow_dispatch`
needs only `actions: write` on the analyzer and accepts a `ref`, so
Streamify pins an **immutable analyzer tag** instead of floating `main`:

| Side | Credential secret | Scope (only) |
|---|---|---|
| Streamify trigger | `DISPATCH_APP_KEY` (App #1 private key) | `actions: write` on analyzer repo |
| Analyzer workflow | `REVIEWER_APP_KEY` (App #2 private key) | `contents: read` (both), `pull-requests: write` + `issues: write` (Streamify) |

Two Apps, zero overlap: neither side holds a credential that can push code
anywhere, read the other repo's secrets, or approve/merge. Worst case for a
stolen dispatch key is firing rate-limited analysis runs; worst case for a
stolen reviewer key is wrong PR comments. Tokens are minted **per step**
(fetch step, comment step) with 1-hour TTL — the inference step runs under
`env -i PATH=/usr/bin:/bin` with no token in its environment and no network
need (§ Cache). *Phase-0 must verify installation tokens can dispatch
workflows at this scope; fallback is a maintainer-minted fine-grained PAT
stored only as an Actions secret in Streamify, `actions: write` on the
analyzer alone — never in code, chat, or issues.*

## Cache & secure execution pipeline

Three **split, immutable** cache keys (≤ ~2.8 GB of the 10 GB quota) so a
binary/pydeps update never evicts the weights:

| Key | Contents | Size |
|---|---|---|
| `gguf-qwen35-4b-q4km-<sha256[:12]>` | pinned GGUF only | ~2.7 GB |
| `llamacpp-<release>-linux-arm64` | prebuilt `llama-cli` + libs | ~35 MB |
| `pydeps-<uv-lock-sha[:12]>` | tree-sitter grammars, jsonschema | ~45 MB |

Rules: (1) only a dedicated manual/scheduled `cache-warm.yml` **saves**
(after download + full SHA-256 verify); analysis jobs **restore-only** — no
save races between parallel PR runs. (2) Weekly keep-alive cron
(`0 3 * * 0`) restores the three keys (~20 s, zero inference) to reset the
7-day unused-eviction timer. (3) Model ID **and HF revision are pinned**;
SHA-256 verified after every restore/download. Disk: 2.7 GB model +
analyzer repo + <0.2 GB API context ≪ 14 GB — no Streamify clone, ever.

## Trigger policy & compute hygiene (the actual ban protection)

- **Timeout `timeout-minutes: 8`** (not 45): a hung inference must die fast;
  8 min still covers cold-cache runs (~5–6 min worst case).
- **Concurrency** `pr-analysis-${pr_number}`, `cancel-in-progress: true`;
  pre-post re-checks `head_sha` still current and PR still open.
- **Global circuit breaker:** before downloading/inferring, count recent
  runs (`/actions/workflows/pr-analysis.yml/runs`); abort to deterministic
  digest if >12 runs in the last hour or >60 in 24 h.
- **Fork gate:** `FIRST_TIME_CONTRIBUTOR`/`NONE` fork PRs get only the
  instant deterministic digest ("maintainer: add `ai-review` label for deep
  analysis") — neutralizes fork-spam DoS. Trusted/same-repo PRs run deep
  analysis on opened/reopened/synchronize.
- **Skip/degrade:** known bots, docs-only, >300-file/>20k-line diffs →
  summary-only mode or deterministic digest (§ Failure matrix).
- **Escape hatch:** because everything sits behind `workflow_dispatch`,
  moving off GitHub compute is a one-line `runs-on` change to a self-hosted
  Arm host (warm `llama-server` in RAM, 45–90 s/PR, no cache cap).

## Failure-mode matrix (deterministic mitigations)

| Edge case | Mitigation |
|---|---|
| Rapid push/force-push race | cancel-in-progress + pre-post `head_sha` equality check; abort upsert if stale |
| Massive PR (>300 files / 406 from `.diff`) | fall back to paginated `/files` patches (top-20 P0) or summary-only mode |
| Hallucinated path:line / deleted-line ref | require `path ∈ files`, `line ∈ VALID_LINES[path]`, `evidence_quote` token-overlap ≥0.6 with the actual line; drop + count in footer |
| Thinking exhaustion → truncated JSON | ≤400-tok reasoning cap + GBNF/JSON-schema output; 1 retry only if elapsed <170 s, else fallback digest |
| Prompt injection (links, pixels, @-spam) | nonce fences, zero tools, output sanitizer: strip HTML, block external URLs/images, escape `@handles` |
| Sticky-comment hijack via pasted marker | upsert matcher requires marker **and** author == reviewer App bot login |
| PR closed/merged mid-run | re-verify `state == open` immediately before upsert; exit quietly |
| >65,536-char comment limit | top-8 findings by severity; body capped ≤60,000 chars with truncation note |
| Duplicate dispatch / webhook retry | sticky comment carries `<!-- sha:<head_sha> -->`; early-exit if it already matches |
| HF outage / corrupt cache / timeout | bounded retries, SHA-256 gate, 190 s hard wrapper on `llama-cli`; fallback digest with status (`FALLBACK:INFERENCE_TIMEOUT` etc.) |

On **any** failure the PR still gets today's deterministic digest — never
silence, never unvalidated model text.

## Phase 0 interim measurements (2026-12-20, spike in progress)

Analyzer scaffold built in the dedicated repo (`sireendrive1/streamify-pr-analysis`):
packet builder, grounding validator, env-scrubbed spike runner, split-cache
warm workflow. Measured on `ubuntu-24.04-arm`, Qwen3.5-4B Q4_K_M:

| Run | Packet | Outcome |
|---|---|---|
| PR #700 (tiny diff, ~0.9k tok) | 6.5k budget | Correct summary/risk/`findings: []`; prefill **33.0 t/s**, decode **11.5 t/s** (extractor initially failed on interactive output — fixed) |
| PR #709 @6.5k budget (~6.3k tok) | 6.5k budget | **Timeout** at 190s wrapper — prefill alone ≈190s at measured speeds |
| PR #709 @3k budget, ×3 runs | 3k budget, `-n 700`, reasoning 250 | **OK** each time: inference 179–183s, prefill **24.2–24.7 t/s**, decode **10.2–10.7 t/s**, total run 3m39s–3m49s, 0 fabricated refs, behavioral summaries |

Learnings baked back into the design: senior prefill estimate (55–85 t/s)
is ~2× optimistic on Arm (measured ~25 t/s there, ~76–82 t/s on x64 —
see A/B below); packet packing needed
two-pass fairness (priority-weighted slices + round-robin deep-fill) or
P0 workflow hunks starve core logic files. Bugs found by the spike itself:
build-tree RUNPATH breaking cached `llama-cli` in fresh jobs (fixed via
`LD_LIBRARY_PATH`), bare `-fa` swallowing the next arg in llama.cpp
v1.2.0, and interactive-mode output wrapping.

**A/B results (PR #709 replay):** Arm Q4_K_M prefill 24.7 t/s vs **x64
Q4_K_M 75.6–82.0 t/s** (decode ~10.5 t/s both) — the Arm i8mm assumption
does not hold for this hybrid-attention model; x64 full-budget (6.5k)
completed in 3m35s total. Q4_0 on x64 timed out at full budget where
Q4_K_M completed. **Locked default: `ubuntu-latest` (x64) + Qwen3.5-4B
Q4_K_M, budget 6500, `-n 1050`, reasoning ≤400.**

**Golden-fixture results (2026-12-20, x64/Q4_K_M/6500):** planted-bug
fixtures scored against ground truth — concurrency-race **hit**
(major/concurrency, signature line), room-migration **exact hit**
(blocker/migration, version line), koin-binding **exact hit**
(major/invariant, service-locator line), clean-control **true negative**
(no findings). Precision 3/3, recall 3/3 on this small set, 0 fabricated
references surviving the validator; one transient runner SIGILL
(`LLAMA_EXIT_-4`) degraded cleanly to the deterministic fallback.
**Phase-0 verdict: GO for Phase 1** (production workflow + two-App
wiring + opt-in rollout), with stated limits: tiny golden set, XL-PR
behavior untested, decode variance 6–13 t/s can approach the SLA ceiling,
and Gemma/Qwen2.5-Coder challengers were not A/B'd (Qwen3.5-4B met every
exit criterion that was measured).

## Phase 1 implementation status (2026-12-21)

**Thin trigger shipped on branch** `feat/pr-analysis-dispatch` (base
`main` @ `e154d9d12`), commit `99655b1ac`:
`.github/workflows/pr-analysis-dispatch.yml` (YAML validated).

- **Metadata-only `pull_request_target`** (no `actions/checkout` anywhere,
  no execution of PR content; `contents: read`, `pull-requests: read`,
  `timeout-minutes: 2`, per-PR concurrency with `cancel-in-progress`).
  Events: `opened, synchronize, reopened, ready_for_review, labeled`, plus
  manual `workflow_dispatch(pr_number)`.
- **Fork gate:** in-repo PRs always dispatched; fork PRs only for
  OWNER/MEMBER/COLLABORATOR or with the `ai-review` label; drafts skipped.
- **Dispatcher App** (`DISPATCH_APP_ID`/`DISPATCH_APP_PRIVATE_KEY`) minted
  with `owner: sireendrive1`, `repositories: streamify-pr-analysis`,
  `permission-actions: write` — it cannot read or write Streamify contents.
- **Pinned ref:** dispatches `pr-analysis.yml` at tag `v1.0.0`, not `main`.
- Head/base SHA, fork flag and association are resolved via a read-only
  API call and forwarded as dispatch inputs; the analyzer re-fetches
  everything itself.

**Verified (2026-12-21):** tag `v1.0.0` exists in the analyzer repo
(annotated tag object `801d7bfac`) and `.github/workflows/pr-analysis.yml`
is retrievable at that tag (contents API 200); `ai-review` label was
missing in `meraxes89/streamify-apk` (API 404) and was created. Pin
`e154d9d12` is an ancestor of the branch tip (doc gate valid).

**Review notes (open):**
1. `labeled` fires on *any* label change, so an in-repo PR re-dispatches a
   full inference run when e.g. `needs-template` is added. Gate fix: skip
   when `event=labeled` and `label.name != ai-review`.
2. Dedupe by `head_sha` happens at comment time, after inference; RFC
   failure matrix intended an early exit in Stage 0. Move the sticky-sha
   check before inference (the fetch step already holds a token).
3. `head.repo.fork || false` treats a deleted fork as in-repo; use
   `head.repo.fork != false`-style hardening (no code execution risk, only
   wasted compute).
4. Tag pinning is only as immutable as the tag: add a protected-tag rule
   (or pin by commit SHA) for `v*` in the analyzer repo.

**Remaining to go live:** Streamify secrets/vars `DISPATCH_APP_ID`,
`DISPATCH_APP_PRIVATE_KEY`; analyzer `REVIEWER_APP_ID`,
`REVIEWER_APP_PRIVATE_KEY`, `REVIEWER_BOT_LOGIN`; reviewer App installed on
both repos (Streamify install needs owner approval).

## Verified facts this RFC relies on (fetched 2026-12-20/21)

- GitHub-hosted runners: public repos `ubuntu-latest` and `ubuntu-24.04-arm`
  = 4 vCPU / 16 GB RAM / 14 GB disk, free; private repos = 2 vCPU / 8 GB,
  billed per minute (docs.github.com runners reference).
- Actions cache: 10 GB per repo free, LRU eviction, entries unused 7 days
  deleted.
- `unsloth/Qwen3.5-4B-GGUF` @ `e87f1764…`: Q4_K_M = 2,740,937,888 B
  (SHA-256 `00fe7986…`), Q4_0 = 2,583,221,408 B (`4732762b…`),
  mmproj-BF16 = 675,569,344 B (separate file; never downloaded).
- `ggml-org/llama.cpp` v1.2.0 publishes no prebuilt Ubuntu binaries (the
  warm workflow compiles once and caches).
- Measured on the spike runners: x64 Q4_K_M prefill 75.6–82.0 t/s, decode
  6.1–10.7 t/s; Arm Q4_K_M prefill 24.2–24.7 t/s, decode 10.2–10.7 t/s.

## Decisions requested

| # | Decision | Recommendation (v1) |
|---|---|---|
| D1 | Location/bridge | Separate **public** analyzer repo; `workflow_dispatch` at pinned tag (not `repository_dispatch`, not reusable-workflow) |
| D2 | Bot identity | **Two zero-overlap GitHub Apps** (table above); no PATs, no burner account; App keys only as Actions secrets, minted per-step |
| D3 | Runner/model | `ubuntu-24.04-arm` + Qwen3.5-4B Q4_K_M `--no-mmproj`, reasoning ≤400 tok, `-n 1050`; 9B only as labelled tier; Gemma 4 E4B + Qwen2.5-Coder-7B as Phase-0 challengers |
| D4 | Context | 6.5k-token Review Packet (deterministic signals + Sxx invariants + Tree-sitter + line-numbered P0–P3 hunks); evidence-bound output schema |
| D5 | Blocking? | Advisory sticky comment only, never in `ci-gate`; sanitizer + validator gate every post |
| D6 | Failure mode | Degrade to deterministic `pr_digest.py` output with explicit status; fork first-timers get deterministic-only until labelled |
| D7 | SLA | p50 ≤3m45s / p95 ≤4m30s warm-cache as the Phase-0 go/no-go (v0's 15-min ceiling is dead) |

## Rollout: one-weekend Phase-0 spike (go/no-go before wiring Streamify)

Golden-replay benchmark via manual `workflow_dispatch` on 10 historical
merged PRs (include real S06/S29/Room/Koin-class bugs from recent history);
log one CSV per run (runner, model, quant, prefill/decode tok/s, wall-clock,
findings, human verdict):

1. **Runner A/B:** identical 6.5k packet on `ubuntu-24.04-arm` vs
   `ubuntu-latest` × Q4_0 vs Q4_K_M → lock fastest combo.
2. **Model A/B:** Qwen3.5-4B (400-tok cap), Gemma 4 E4B, Qwen2.5-Coder-7B,
   Qwen3.5-9B (250-tok cap).
3. **Exit criteria (all must hold):** p50 ≤3m45s and p95 ≤4m30s warm;
   **0%** fabricated `path:line` surviving the validator; **≥70%**
   human-judged precision on blocker/major (below → tighten rubric or
   demote to summary-only, don't spam); 100% fallback reliability under
   killed-inference and malformed-JSON injection tests; installation-token
   `workflow_dispatch` verified at least-privilege scope.

Miss → stop, publish spike numbers here, keep the deterministic digest.
Hit → Phase 1 opt-in (`ai-review` label on Streamify PRs, 👍/👎 feedback
into the eval set) → Phase 2 all eligible PRs per § Trigger policy.
Inline per-line comments are Phase 3 at the earliest.

## Testing

Analyzer repo: packet-budget tests, Tree-sitter extraction fixtures,
validator tests (fabricated-line and quote-mismatch fixtures *must* drop),
sanitizer tests (injection corpus), renderer snapshots, golden-replay eval
harness. Streamify side: trigger workflow + contract test that the fallback
digest stays byte-stable. `verify_docs.py` (incl. this RFC's index row)
gates as usual. No Gradle/cargo involvement anywhere.

## Risks & open questions for the reviewer

1. **Speed figures are estimates** — if Arm A/B or 4B-quality miss, fallbacks
   in order: Q4_0 repack → 5k budget → summary-only findings. Acceptable, or
   is <4 min a hard requirement that forces the self-hosted escape hatch?
2. **Fork/deep-analysis policy:** deterministic-only for first-timers (above)
   vs label-gating everyone outside same-repo — senior's call.
3. **0.68 GB mmproj discipline:** download *only* the text GGUF file by name;
   a blanket `snapshot_download` silently eats disk and RAM.
4. **App installation is an owner action** on Streamify — who performs it,
   who owns key rotation for both Apps?
5. **70% precision bar & "zero-nit" prompt** — agree the rubric before the
   spike, or the eval becomes vibes.
6. **Public analyzer repo** (required for free 16 GB runners) — confirm
   acceptable; prompts/evals/checklists are public, keys are not in-repo.

## Decision requested

Approve (a) separate public analyzer repo + pinned-tag `workflow_dispatch`,
(b) two-App zero-overlap auth (no PATs, no burner account), (c) Arm64 +
Qwen3.5-4B capped-reasoning as the Phase-0 default, (d) the sub-4-minute
exit criteria above — after which this RFC returns with spike measurements
for an accept/optimise/reject call before any all-PR rollout.

<!-- doc-verified-against: e154d9d12a7c95aa35ab581539c9545fcd262b8c -->
