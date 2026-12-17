# Subsystem B4 — Daily Global ML & Batch Refresh Engine (`tools/blend-engine/`)

Status: Implemented in `tools/blend-engine/` and `.github/workflows/blend-daily-engine.yml` (5-Stage CPU-Native Pipeline).

## 1. Architecture & Determinism

- **Single-thread C++ determinism:** Pins `OPENBLAS_NUM_THREADS=1`, `OMP_NUM_THREADS=1`, `MKL_NUM_THREADS=1`, `PYTHONHASHSEED=0`, `num_threads=1` in `voyager` and `lightgbm` (`deterministic=True`, `force_col_wise=True`), and fixed `v0 = np.ones(N) / sqrt(N)` in ARPACK `svds`, with all user/track/artist/genre indices canonical-sorted by ASCII ID.
- **Direct Supavisor TCP (`psycopg` v3):** Connects using `SUPABASE_DB_URL` with `prepare_threshold=None` so it works identically on Supavisor port `6543` (transaction pooler) and `5432` (session pooler).
- **Chunked CAS Commits:** Commits in chunks of 50 Blends via `SELECT private.apply_daily_blend_batch(%s::jsonb)` inside a transaction with `SET LOCAL statement_timeout = '30s'` and `SET LOCAL synchronous_commit = 'local'`.

## 2. Five-Stage CPU-Native Pipeline

1. **Stage 1 — Heterogeneous Graph SPPMI-SVD + BPR Veto Push (`graph_svd.py`):**
   - Builds a unified tripartite sparse graph (`users` + `tracks` + `artists` + `genres`) fusing `familiar_tracks`, `co_play_edges`, `discovery_candidates`, and entity priors, eliminating the `N < 25` cold-start cliff (`GRAPH_SVD_OT` activates at `N >= 2`).
   - Computes 2-hop smoothed SPPMI (`k=2`) + deterministic `svds` (`64D`), 5 epochs of NumPy BPR margin repulsion against `vetoed_video_ids` / `vetoed_artist_ids` / `blend_track_vetoes`, and a `Ridge(alpha=10.0)` acoustic cold-start head.
   - Indexes eligible tracks into `voyager` HNSW (`E4M3` when supported, `Float32` fallback).
2. **Stage 2 — Sub-Taste Clustering & OT Barycenters (`ot_matcher.py`):**
   - Extracts up to `K=3` sub-taste clusters per member (diagonal `GaussianMixture` / weighted `KMeans`), computes exact `ot.emd` Wasserstein Match % and Fréchet barycenters, and queries `voyager` for up to 350 hydrated candidates.
3. **Stage 3 — Self-Supervised `LightGBM` Ranker (`gbdt_ranker.py`):**
   - Trains `LGBMRanker(objective='lambdarank')` on a deterministic 20% leave-out over capsule positives (`liked`, `fast_share`, `norm_score`) vs. 2× weighted veto negatives using 22 latent, co-play, acoustic, and fatigue features (with a calibrated linear prior fallback when `n_active_users < 10`).
4. **Stage 4 — LinUCB + Nash Social Welfare Slate Selection (`slate_selector.py`):**
   - Adjusts member utilities with LinUCB exploration bonus and smooth `serve_streak` decay, then selects 50 tracks via Lazy Greedy Submodular Maximization of Nash Social Welfare + Facility Location sub-cluster coverage (`<= 2` tracks per artist).
5. **Stage 5 — Global Listening Arc Sequencing (`arc_sequencer.py`):**
   - Pins slot 0 to the highest-consensus anchor and sequences slots `1..49` using a deterministic Width-64 Beam Search TSP + 2-opt polish over a 4-phase energy curve $E^*(p)$, octave-invariant BPM distance, `co_play_edges` flow bonus, and contributor alternation.

## 3. Caching & Schedule

- **Active Blend Cutoff:** `status = 'active' AND (last_opened_at >= now() - interval '21 days' OR last_assembled_at IS NULL)`.
- **`actions/cache`:** Persists downloaded `{user_id}_{capsule_sha256}.json.gz` blobs (`storage_sync.py` verifies SHA-256 of decompressed canonical JSON matching B1's `CapsuleExportCoordinator`).
- **`ml-artifacts` Bucket:** Uploads `latest/model_bundle_v1.tar.zst` (`run_manifest.json`, `voyager_64d.hnsw`, `tracks_64d.parquet`, optional `lightgbm_ranker.txt`) well under the 50 MiB cap.
- **Workflow:** `.github/workflows/blend-daily-engine.yml` (`cron: "37 3 * * *"` UTC + `workflow_dispatch` with `dry_run`).
