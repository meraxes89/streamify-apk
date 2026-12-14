---
id: S28
title: Streamify Vault Storage
tier: feature
status: active
owner: core-engineering
sources: [supabase/migrations/20261214000000_s28_vault_v3.sql, workers/vault-gateway/src/index.ts, workers/vault-gateway/src/auth/jwt.ts, workers/vault-gateway/src/drivers/github-release.ts, workers/vault-gateway/src/supabase/postgrest.ts]
tests: [workers/vault-gateway/test/gateway.test.ts]
---

# S28 — Streamify Vault Storage

Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- **Control Plane (`supabase/migrations/20261214000000_s28_vault_v3.sql`):** Pure-relational metadata and keyring tables (`user_vault_keys`, `storage_releases`, `user_quotas`, `vault_folders`, `vault_files`, `vault_chunks`, `vault_sync_log`), forced RLS policies, atomic upload reservation/commit/pack-arena RPCs, recursive folder trash, orphan-safe restore, cryptographic-erasure `empty_vault_trash`, and the daily `pg_cron` 48-hour abandoned-upload reaper (`reap_abandoned_vault_uploads_daily`).
- **Edge Gateway (`workers/vault-gateway/`):** Cloudflare Worker (`streamify-vault-gateway`) authenticating Supabase `ES256`/`RS256` JWTs via JWKS, streaming `<= 64 MiB` chunks (`PUT /v2/ingest/chunk`) and `< 4 MiB` Packfiles (`PUT /v2/ingest/pack` with `X-Pack-Manifest`) zero-copy via `FixedLengthStream`, and batch-signing `302` CDN download URLs (`POST /v2/sign`) with dynamic `se=` expiry clamping.
- **Data Plane (3 Private GitHub Storage Repos):** Rolling private GitHub Releases (`asset_count < 940`) behind the `StorageDriver` interface (`gh_release`).

## Does not own

- Supabase Auth identity issuance/login UI (owned by S18/S22).
- Core music streaming, Room catalog, or audio playback pipelines (owned by S06, S07, S10).
- Client KMP engine (`streamify-modules/vault-storage`) and `composeApp` DI wiring (scheduled for Phases 2–5; UI is out of scope for this initiative).

## Current truth

- **Phase 1 Complete:** Supabase migration `20261214000000_s28_vault_v3.sql` is live on `dbgtvzgwixerhnwvhtil` with `pg_cron` reaper scheduled (`15 3 * * *`).
- Three isolated private GitHub storage repositories (`sireendrive1/streamify-vault-shard-01..03`) are provisioned and verified private by `GitHubReleaseDriver.ensurePrivateShard`.
- `workers/vault-gateway` is deployed to `https://streamify-vault-gateway.zephyr4289.workers.dev`, passing `6/6` Vitest unit/contract tests (`workers/vault-gateway/test/gateway.test.ts`) and the live end-to-end smoke test (`workers/vault-gateway/scripts/smoke-test.mjs` covering JWT verification, root `NULLS NOT DISTINCT` uniqueness, chunk ingest + commit, Packfile Arena ingest + commit, `POST /v2/sign` batch + `206` CDN Range thumbnail slicing, recursive trash, orphaned single-file restore re-homing, and `empty_vault_trash`).
- Note on `validate_vault_name`: PostgreSQL `TEXT` rejects NUL bytes at protocol input, so control characters are rejected via `v_clean ~ '[[:cntrl:]]'` rather than `chr(0)`.
- Note on CF Workers runtime: `fetch` wrapper defaults bind `(input, init) => fetch(input, init)` so `this` context never triggers `Illegal invocation` in Workerd.

## Interfaces

- `POST /v2/sign` (`{ file_id?, version?, chunk_indices? (<=8), include_thumb?, thumb_file_ids? (<=32) }`) → `{ file_id?, version?, urls?, thumb?, thumbs? }`.
- `PUT /v2/ingest/chunk` (`Content-Length` required, `1..67_112_960` bytes) → two-phase `get_writable_release` + `confirm_chunk_upload_v3` post-`201`.
- `PUT /v2/ingest/pack` (`X-Pack-Manifest` JSON/base64 header + binary pack body) → single-transaction `commit_pack_arena`.
- Supabase Authenticated RPCs: `ensure_user_quota`, `reserve_vault_upload`, `commit_vault_file`, `create_vault_folder`, `rename_vault_item`, `set_vault_starred`, `move_vault_items`, `touch_vault_file_opened`, `trash_folder_recursive`, `trash_vault_files`, `restore_vault_items`, `empty_vault_trash`.

## Decisions and specs

- [ADR-033: Streamify Vault V3 Zero-Cost Multi-Tenant Storage Architecture](../adr/ADR-033-vault-v3-storage-architecture.md)

## Known limits / debt

- Client KMP engine (`streamify-modules/vault-storage`), portable Argon2id + `1 MiB` XChaCha20-Poly1305 + BLAKE3 crypto, SQLDelight FTS5 mirror, and `composeApp` DI wiring are planned for Phases 2–5.
- Current shard credentials use a single secondary-account PAT across 3 private repos (`5,000 req/hr`); migrating to 3 separate org GitHub Apps (`45,000 req/hr`) requires only updating Worker `GH_STORAGE_CONFIG_JSON` secret with zero code changes.

<!-- doc-verified-against: d32098195ebc84ad54e94b5b0dbbd06e12ec69af -->
