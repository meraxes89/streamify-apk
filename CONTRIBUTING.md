# Contributing to Streamify

Thanks for your interest in contributing. Streamify is a free music streaming platform shipping premium-grade features to everyone — see [docs/PHILOSOPHY.md](docs/PHILOSOPHY.md) for why, and this document for how.

Reading time: 5 minutes. First PR checklist at the bottom.

## Before you start

1. Read [docs/PHILOSOPHY.md](docs/PHILOSOPHY.md) — every technical decision should trace back to it.
2. Read [docs/architecture/ARCHITECTURE.md](docs/architecture/ARCHITECTURE.md) — the system map and dependency rules.
3. Read [docs/playbooks/CODEBASE_GUIDE.md](docs/playbooks/CODEBASE_GUIDE.md) — folder-by-folder encyclopedia of the app module.
4. Skim [docs/playbooks/ADD_A_FEATURE.md](docs/playbooks/ADD_A_FEATURE.md) — playbooks for common changes.
5. Engine-specific manuals live in `docs/architecture/engines/01_…md` through `docs/architecture/engines/12_…md`. Touch an engine, read its manual.
6. Follow the [Code of Conduct](CODE_OF_CONDUCT.md). Blunt about code, kind about people.

**Security issues are not issues.** Report vulnerabilities privately per [SECURITY.md](SECURITY.md).

## Project layout (orientation)

```
composeApp/                          Compose Multiplatform UI (Android/JVM/wasmJs/iOS), namespace com.maxrave.simpmusic
androidApp/                          Thin Android shell (MainActivity, manifest, signing)
vivoAndroidApp/                       Vivo store variant (package identity, OAuth)
desktopApp/                          Compose Desktop entry (main(), Conveyor installers)
streamify-modules/                   KMP extension suite: media-hal, lyrics-slyr, supabase,
                                     home-brain, navigation, motion, notifications, sdui-*,
                                     search-core, amazon-catalog, streamify-graphics
core/                                Git submodule (maxrave-dev/core): data/domain/media +
                                     service modules incl. listenTogether, kotlinYtmusicScraper
tools/sdui-studio/                   SDUI Studio CLI
server-rs/                           Rust (tokio + axum) relay server — replaced Node `server/`
supabase/                            Schema, migrations, RLS, SQL test suite
docs/                                System pages S01–S27, ADRs, RFCs, playbooks (source of truth)
.github/workflows/                    ci.yml (Tier-1 preflight + spoke dispatch), _ci-android/
                                     _ci-desktop/_ci-graphics/_ci-ios/_ci-wasm, ci-server-rs,
                                     nightly-deep-matrix, release, codeql (advisory)
```

One product, mostly Kotlin. The audio pipeline is Kotlin-only
([ADR-009](docs/adr/ADR-009-kotlin-only-audio-pipeline.md)); the Rust/C++ native
core was retired (commit `50b937f7`) — only `server-rs/` and the `core/`
submodule remain cross-boundary surfaces. **The boundaries that remain matter
more than the interiors**: `composeApp` never calls `core/` internals except
through its published modules; `streamify-modules/*` never redefine upstream
Koin beans (ADR-004); `core/` is upstream and is patched via append-only
`patches/core/`, never edited in place. If you change an interface, change both
sides and their tests in the same PR.

## Development environment

Requirements: JDK 21 (what CI uses), Android SDK, Gradle wrapper
(`./gradlew`). The `core/` submodule is checked out with
`git clone --recurse-submodules` (or `git submodule update --init`) — the
build does not work without it. Rust is only needed for `server-rs/` work.

```bash
git clone --recurse-submodules https://github.com/meraxes89/streamify-apk.git && cd streamify-apk

# Default Supabase credentials ship in SupabaseConfig.kt (anon key, RLS-scoped).
# For your own backend, see docs/playbooks/BACKEND_DB_SYNC.md — never commit secrets.

./gradlew :androidApp:testDebugUnitTest   # Android JVM unit suite (what _ci-android runs)
./gradlew :composeApp:jvmTest \
  :streamify-home-brain:jvmTest \
  :streamify-sdui-contract:jvmTest \
  :streamify-sdui-core:jvmTest \
  :streamify-sdui-compose:jvmTest \
  :tools-sdui-studio:test                 # desktop/shared KMP suites (what _ci-desktop runs)
./gradlew :composeApp:compileKotlinWasmJs # wasmJs compile check (what _ci-wasm runs)
cd server-rs && cargo test --workspace --all-targets   # Rust relay tests (what ci-server-rs runs)
```

The SQL regression suite runs against a throwaway Postgres container — see
[supabase/sql/tests/README.md](supabase/sql/tests/README.md) for the exact
`docker run` + `psql` sequence CI replays. Doc integrity gates:
`python3 scripts/verify_docs.py`, `scripts/docs_ledger_check.py`,
`scripts/check_agent_skills.py` — all run on every PR event in
Tier-1 preflight; run them locally before pushing doc changes.

Run the emulator or a physical device for UI verification; the nightly lane
(`nightly-deep-matrix.yml`) runs the connected instrumented suite on an API-34
x86_64 emulator so you don't have to reproduce it locally.

## Workflow

1. **Pick or file an issue.** Anything without a tracking issue should get one first. Label accordingly (`bug`, `engine:*`, `audit-*`).
2. **Branch from `main`:** `<type>/<issue-number>-<slug>` (e.g., `fix/45-jni-parity-check`). Types: `fix`, `feat`, `perf`, `refactor`, `docs`, `chore`.
3. **Small, single-purpose PRs.** Our house style, established by the audit-22 series: one finding → one titled PR → measurement gate if it claims a perf effect. "Perf" PRs without a before/after benchmark will be parked, not merged.
4. **Tests are part of the change.** New logic ships with tests. Changed interfaces ship with parity/differential tests on both sides of the boundary.
5. **Docs update in the same PR.** Use the [documentation decision table](docs/README.md#which-document-do-i-update) — behaviour changes update an `Sxx` page, irreversible choices get a new ADR, ideas get one row in `docs/IDEA_LOG.md`, shipped behaviour gets a `CHANGELOG.md` entry. Documentation is part of the definition of done.
6. **CI green → review → squash-merge.** Maintainers protect `main`; expect at least one review on non-trivial changes.

### Documentation contract

Start with the [subsystem index](docs/SYSTEMS.md) and the
[documentation contract](docs/README.md). Four types only: system page, ADR,
RFC, playbook. A document's directory is its type.

| You changed… | Update… |
|---|---|
| Behaviour of a subsystem | its `Sxx` page **and pin**, same PR |
| Dependency, schema, API contract, irreversible choice | **new ADR**; never edit an accepted one |
| Proposal needing review before commitment | **new RFC**; once accepted, follow with a new ADR |
| Build/test/release workflow | relevant playbook + CI doc |
| New idea, not committed | one row in `docs/IDEA_LOG.md` (append-only) |
| Superseded architecture | status flip + `HISTORICAL` banner + superseding ADR |

Subject-line scope uses the subsystem ID where one exists, e.g.
`docs(S08): add limiter refinement note`.

### Working with AI agents

Root [AGENTS.md](AGENTS.md) is the cross-agent entry point. The six Ponytail
minimal-change skills are vendored in `.claude/skills/ponytail*`; OpenCode and
Claude Code load them automatically, and other `AGENTS.md` agents read the
matching skill file directly. Run `python3 scripts/check_agent_skills.py` to
verify the set. The project rules above always win, and the no-auto-build rule
applies: write the tests and docs, but do not run Gradle or cargo unless the
user asks. See [docs/playbooks/PONYTAIL.md](docs/playbooks/PONYTAIL.md) for
precedence, commands, and the `shortcut:` marker convention.

### Commit message convention

We use conventional commits with scope:

```
fix(sync): reconcile Merkle root mismatch on late-join peers (#47)
perf(dsp): reduce limiter branch misses on snapdragon 8-series (#48)
docs(S08): document limiter refinement note
```

Subject ≤ 72 chars, imperative mood, issue reference in parentheses.

### Pull request template

GitHub auto-fills `.github/PULL_REQUEST_TEMPLATE.md`. Fill every section; "N/A" is acceptable where honest, empty is not.

## What we review hard

- **Subsystem boundaries** (see [S01–S27](docs/SYSTEMS.md)): contract parity and error handling across the KMP module boundaries (`composeApp` ↔ `core/` ↔ `streamify-modules/*`) and the `server-rs` relay contract. The former Rust/C++ JNI layer was retired (commit `50b937f7`, [ADR-009](docs/adr/ADR-009-kotlin-only-audio-pipeline.md)); re-introducing a native core requires a new RFC and ADR.
- **Consensus & wire formats:** byte-exactness, golden-vector fixtures, election-safety reasoning (now concentrated in the listen-together WebSocket protocol and sync-v5 contract).
- **Supabase migrations:** RLS policies reviewed like code; anon-key scoping verified.
- **Hot-path allocations:** no per-frame allocations in the Media3 `AudioProcessor` chain or the `server-rs` stream data plane.

## What we won't merge

- Features behind paywalls or ads (contradicts PHILOSOPHY.md §non-negotiables 1–2).
- Changes that weaken CI gating (e.g., adding `continue-on-error` to test jobs).
- Bulk reformatting mixed with behavior changes — split them.
- New dependencies without a documented rationale in the PR description.

## Getting help

- Open a `question`-labeled issue, or ask in the thread of the relevant engine's manual.
- Tag maintainers only when a PR has had zero response for 5+ business days.

## First-PR checklist

- [ ] Branch name follows `<type>/<issue>-<slug>`
- [ ] Builds locally (`assembleDebug` + relevant test suites pass)
- [ ] Tests added/updated for changed behavior and changed boundaries
- [ ] Docs updated per the decision table (Sxx page + pin / ADR / RFC / playbook / IDEA_LOG / CHANGELOG)
- [ ] No secrets, keystores, or tokens committed
- [ ] PR template filled completely
- [ ] One purpose per PR

Welcome aboard. 🎧
