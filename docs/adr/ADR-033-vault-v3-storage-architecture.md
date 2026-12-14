# ADR-033: Streamify Vault V3 Zero-Cost Multi-Tenant Storage Architecture

* Status: Accepted
* Date: 2026-12-14
* Verified against: 0ffdd4e013cc43f65f5e6a2228dd0ee93eb639af

## Context

Streamify users requested private, per-user S3-like cloud storage (`S28`) without server or egress costs (**0 Rs/month**). Evaluating Telegram-backed gateways (`tg-s3`) and an earlier streaming-capable Vault V2 draft revealed three core constraints:

1. **API & Complexity Cost of Live Streaming:** Supporting mid-stream `206` video/audio seeking (`Media3VaultDataSource`, desktop loopback HTTP range servers, L0 seek caches, and speculative `moov`/EOF double-signing) multiplies Cloudflare Worker and GitHub API read calls by 4x–10x on scrubbing and replays.
2. **Zero-Binary Database Tier:** Supabase Free Tier provides 500 MB Postgres and 1 GB Storage; keeping 100% of binary bytes—including `~20 KB` encrypted WebP thumbnails—out of Supabase Storage preserves the entire Supabase tier for relational metadata, keyring rows, and delta sync logs.
3. **Hard Free-Tier Invariants:** GitHub Release `302` pre-signed CDN URLs (`se=`) expire in ~60s (requiring dynamic clamping below 45s instead of static 3-minute caching), `asset_count` must be incremented only after GitHub `201 Created` (two-phase rollover at soft cap 940), uploads require `FixedLengthStream` to preserve `Content-Length` without buffering `64 MiB` in Worker RAM, and storage repositories must be strictly `private`.

## Decision

Adopt **Streamify Vault V3** — a three-tier, non-streaming, zero-knowledge encrypted drive architecture built around resumable `64 MiB` chunked uploads, `< 4 MiB` Packfile Arenas (including encrypted thumbnails), chunked downloads, and inline previews.

### Architecture & Scalability Topology

```mermaid
flowchart TB
    subgraph App["composeApp (DI Consumer Only)"]
        DI["VaultKoinModule + AuthBridge"]
    end

    subgraph Mod["streamify-modules/vault-storage (Modular KMP Engine)"]
        API["api/ — VaultApi, VaultModels, VaultEvents, VaultCapabilities"]
        SPI["spi/ — StorageGatewayPort, CryptoEnginePort, LocalCatalogPort, TransferPlatformPort"]
        DOM["domain/ — UseCases, QuotaPolicy, KeyringManager"]
        DATA["data/ — Crypto (Argon2id + XChaCha20 + BLAKE3), SQLDelight FTS5 + DiskCache,<br/>PackfileArena, ChunkSlicer, DeltaSync, ChainedTransferManager"]
    end

    subgraph Edge["workers/vault-gateway (Cloudflare Worker Free)"]
        GW["Auth (JWKS) · PUT /v2/ingest/chunk · PUT /v2/ingest/pack · POST /v2/sign"]
        DRV["StorageDriver Seam (gh_release | future b2_s3 / hf_lfs)"]
    end

    subgraph Ctrl["Supabase Free Tier (Postgres Only — 0 B Storage)"]
        PG["7 Tables + RLS + Atomic RPCs + pg_cron 48h Reaper"]
    end

    subgraph GH["3 Private GitHub Storage Repos/Orgs"]
        REL["Rolling Releases (<=940 assets) · CDN 302 SAS Downloads"]
    end

    DI --> API
    API --> DOM --> SPI
    DATA -.implements.-> SPI
    DATA -->|"JWT + Metadata/Sync"| PG
    DATA -->|"FixedLengthStream PUT / Batch Sign"| GW
    GW --> DRV --> REL
    GW <-->|"Two-Phase Slot & Ownership Check"| PG
    DATA <-->|"Direct 206 Range / CDN Pull"| REL
```

### Key Architectural Commitments & Future-Engineer Upgrade Seams

1. **Zero-Proxy CDN Reads & Two-Phase Writes (`workers/vault-gateway`):**
   * `vault-gateway` verifies Supabase `ES256`/`RS256` JWTs via JWKS and pipes chunks (`<= 64 MiB`) using `FixedLengthStream` (`~64 KB` Worker RAM).
   * `POST /v2/sign` signs up to 8 chunks or 32 batch thumbnails (`thumb_file_ids`, deduplicated by backing pack asset) and caches the `302` CDN redirect URL under a user-scoped Edge Cache key with TTL `min(45, se - now - 10)` seconds (skipped if `< 5s`).
   * `storage_releases` stores `driver` (`gh_release` initially) so future backends (`b2_s3`, `hf_lfs`, `r2`) can be added behind `StorageDriver` without migrating user file metadata.
2. **Pure-Metadata Control Plane (`supabase/migrations/20261214000000_s28_vault_v3.sql`):**
   * 7 RLS-enforced tables (`user_vault_keys`, `storage_releases`, `user_quotas`, `vault_folders`, `vault_files`, `vault_chunks`, `vault_sync_log`) with `NULLS NOT DISTINCT` active uniqueness, `FOR UPDATE` monotonic `last_sync_seq`, recursive folder trash, orphan-safe restore, cryptographic erasure on `empty_vault_trash`, and daily `pg_cron` 48h upload lease reclamation.
   * `vault_files.crypto_version` (`1` = `1 MiB` sequential sub-frame `XChaCha20-Poly1305` with `is_eof_frame` AAD and single-pass `BLAKE3` Merkle root) allows future cipher or seek-frame upgrades without breaking existing files.
3. **Client Module & KMP Capability Boundary (`streamify-modules/vault-storage`, Phases 2–5):**
   * Exposes only `VaultApi`, immutable models, and `VaultCapabilities` via Koin into `composeApp/`.
   * `androidMain` and `jvmMain` ship full crypto, transfer, and offline catalog engines; `wasmJsMain` and `iosMain` compile cleanly with explicit `UNSUPPORTED` capability stubs until future phases implement them.
4. **Approved Dependencies for `:streamify-vault-storage` (Isolated from Existing Modules):**
   * **SQLDelight** (plugin scoped strictly to `:streamify-vault-storage`): provides full SQL control for local FTS5 full-text search, pack-offset joins, and delta-sync transactions without touching existing Room databases in `core/data` or `composeApp`.
   * **Libsodium bindings (`multiplatform-crypto-libsodium-bindings` / `lazysodium`)**: provides audited native Argon2id KDF and `XChaCha20-Poly1305` AEAD for the portable `user_vault_keys` keyring and `1 MiB` sub-frame encryption.
   * **BLAKE3**: provides fast single-pass chunk and Merkle-root integrity verification during slicing and assembly.

## Consequences

* **Positive:** Zero monthly hosting cost; 75%–90% fewer read API calls vs. live streaming; zero binary bloat in Supabase; clean `StorageDriver` and `crypto_version` seams for future expansion.
* **Negative:** First-time media playback requires downloading the file to local offline storage; relies on private GitHub Releases for blob durability (mitigated by client-side zero-knowledge encryption and the pluggable `StorageDriver` abstraction).

## Compliance

* Enforced via Postgres RLS (`FORCE ROW LEVEL SECURITY`) + `SECURITY DEFINER` RPCs with `SET search_path = public, pg_temp`.
* Worker invariants verified by `workers/vault-gateway/test/gateway.test.ts` and `workers/vault-gateway/scripts/smoke-test.mjs`.
* Client module boundaries (`api/` vs `spi/` vs `data/`) and DI closure verified via Koin `Module.verify()` in Phase 5.

<!-- doc-verified-against: 0ffdd4e013cc43f65f5e6a2228dd0ee93eb639af -->
