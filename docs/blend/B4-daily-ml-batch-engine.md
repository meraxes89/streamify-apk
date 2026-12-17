# Subsystem B4 — Daily Global ML & Batch Refresh Engine (`tools/blend-engine/`)

Status: Implemented in `tools/blend-engine/` and `.github/workflows/blend-daily-engine.yml`.

## 1. Architecture & Determinism

- **Single-thread C++ determinism:** Pins `OPENBLAS_NUM_THREADS=1`, `OMP_NUM_THREADS=1`, `MKL_NUM_THREADS=1`, `PYTHONHASHSEED=0`, and `num_threads=1` in both `implicit` ALS and `voyager` HNSW, with all user/track/artist indices canonical-sorted by ASCII ID.
- **Direct Supavisor TCP (`psycopg` v3):** Connects using `SUPABASE_DB_URL` with `prepare_threshold=None` so it works identically on Supavisor port `6543` (transaction pooler) and `5432` (session pooler).
- **Chunked CAS Commits:** Commits in chunks of 50 Blends via `SELECT private.apply_daily_blend_batch(%s::jsonb)` inside a transaction with `SET LOCAL statement_timeout = '30s'` and `SET LOCAL synchronous_commit = 'local'`.

## 2. Two-Regime Smooth Gate

- **`SMALL_N_B3_PARITY`:** Active when `n_active_users < 25` or `n_tracks_df2 < 150` or `n_edges < 1000`. Runs the exact Python port of B3's 5-modal `TasteMatchScorer`, `AffinityEvaluator`, 3-day fatigue, Sainte-Laguë `QuotaAllocator`, and `AcousticSequencer`.
- **`HYBRID_ALS_OT`:** Trains a 64D joint Track+Artist `implicit` ALS (`factors=64`, `regularization=0.08`, `alpha=24.0`, `iterations=15`), builds a `voyager` Cosine HNSW index (`M=16`, `ef_construction=200`), computes per-user weighted `KMeans` sub-clusters + exact Wasserstein distance (`ot.emd`), retrieves top-4 OT cluster midpoint bridges from `voyager`, and blends smoothly using:
  $$\lambda_{\text{collab}} = 0.55 \cdot \min\left(1.0, \frac{\ln(N_{\text{users}} / 25 + 1)}{\ln(20)}\right)$$

## 3. Caching & Schedule

- **Active Blend Cutoff:** `status = 'active' AND (last_opened_at >= now() - interval '21 days' OR last_assembled_at IS NULL)`.
- **`actions/cache`:** Persists downloaded `{user_id}_{capsule_sha256}.json.gz` blobs (`storage_sync.py` verifies SHA-256 of decompressed canonical JSON matching B1's `CapsuleExportCoordinator`).
- **`ml-artifacts` Bucket:** Uploads `latest/model_bundle_v1.tar.zst` (`run_manifest.json`, `voyager_64d.hnsw`, `tracks_64d.parquet`).
- **Workflow:** `.github/workflows/blend-daily-engine.yml` (`cron: "37 3 * * *"` UTC + `workflow_dispatch` with `dry_run`).

<!-- doc-verified-against: b9d7ed89d46e6dec95afd4bf7dfab882106b98e3 -->
