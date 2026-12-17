from __future__ import annotations

import io
import json
import math
import tarfile
from dataclasses import dataclass
from pathlib import Path

import numpy as np
import polars as pl
import zstandard as zstd
from scipy.sparse import csr_matrix

from .config import BlendEngineConfig
from .models import TasteCapsuleV1, TrackSeedMeta


@dataclass(slots=True)
class TrainedAlsArtifacts:
    regime: str  # "SMALL_N_B3_PARITY" | "HYBRID_ALS_OT"
    lambda_collab: float
    n_active_users: int
    n_tracks_df2: int
    n_edges: int
    track_id_to_idx: dict[str, int]
    track_vecs_norm: np.ndarray | None  # float32 (N_T, 64)
    eligible_track_ids: list[str]
    eligible_catalog: dict[str, TrackSeedMeta]
    voyager_index: object | None


def compute_lambda_collab(n_active_users: int) -> float:
    if n_active_users < 25:
        return 0.0
    ratio = math.log(float(n_active_users) / 25.0 + 1.0) / math.log(20.0)
    return 0.55 * min(1.0, max(0.0, ratio))


def train_als_and_voyager(
    capsules_by_user: dict[str, TasteCapsuleV1],
    config: BlendEngineConfig,
) -> TrainedAlsArtifacts:
    active_users = sorted(
        uid for uid, cap in capsules_by_user.items() if cap.familiar_tracks or cap.discovery_candidates
    )

    track_df: dict[str, int] = {}
    catalog: dict[str, TrackSeedMeta] = {}
    artist_ids_set: set[str] = set()
    nnz_edges = 0

    for uid in active_users:
        cap = capsules_by_user[uid]
        seen_tracks_u: set[str] = set()
        for vid, meta in cap.track_catalog.items():
            if vid not in catalog and meta.t.strip() and meta.d > 0:
                catalog[vid] = meta
        for ft in cap.familiar_tracks:
            if ft.id not in seen_tracks_u:
                track_df[ft.id] = track_df.get(ft.id, 0) + 1
                seen_tracks_u.add(ft.id)
            nnz_edges += 1
        for dc in cap.discovery_candidates:
            if dc.id not in seen_tracks_u:
                track_df[dc.id] = track_df.get(dc.id, 0) + 1
                seen_tracks_u.add(dc.id)
            nnz_edges += 1
        for ar in cap.top_artists:
            if ar.id.strip():
                artist_ids_set.add(ar.id)
            nnz_edges += 1

    all_tracks = sorted(catalog.keys())
    n_tracks_df2 = sum(1 for df in track_df.values() if df >= 2)
    n_active = len(active_users)

    if (
        n_active < config.min_als_users
        or n_tracks_df2 < config.min_als_tracks_df2
        or nnz_edges < config.min_als_edges
        or not all_tracks
    ):
        return TrainedAlsArtifacts(
            regime="SMALL_N_B3_PARITY",
            lambda_collab=0.0,
            n_active_users=n_active,
            n_tracks_df2=n_tracks_df2,
            n_edges=nnz_edges,
            track_id_to_idx={},
            track_vecs_norm=None,
            eligible_track_ids=[],
            eligible_catalog=catalog,
            voyager_index=None,
        )

    import implicit
    import voyager

    track_to_idx = {vid: i for i, vid in enumerate(all_tracks)}
    all_artists = sorted(artist_ids_set)
    n_tracks = len(all_tracks)
    artist_to_idx = {aid: n_tracks + i for i, aid in enumerate(all_artists)}
    n_cols = n_tracks + len(all_artists)

    rows: list[int] = []
    cols: list[int] = []
    vals: list[float] = []
    row_cursor = 0

    for uid in active_users:
        cap = capsules_by_user[uid]
        for ft in cap.familiar_tracks:
            col = track_to_idx.get(ft.id)
            if col is None:
                continue
            r_ut = math.log1p(max(0.0, ft.raw_weight)) * (1.0 + 0.20 * ft.fast_share + (0.10 if ft.liked else 0.0))
            if r_ut > 0.0:
                rows.append(row_cursor)
                cols.append(col)
                vals.append(r_ut)
        for dc in cap.discovery_candidates:
            col = track_to_idx.get(dc.id)
            if col is None:
                continue
            r_ut = 0.25 * max(0.0, dc.bridge_score)
            if r_ut > 0.0:
                rows.append(row_cursor)
                cols.append(col)
                vals.append(r_ut)
        for ar in cap.top_artists:
            col = artist_to_idx.get(ar.id)
            if col is None:
                continue
            r_ua = 1.35 * max(0.0, ar.norm_score) * (1.25 if ar.is_anchor else 1.0)
            if r_ua > 0.0:
                rows.append(row_cursor)
                cols.append(col)
                vals.append(r_ua)
        row_cursor += 1

    # Co-play virtual sessions
    for uid in active_users:
        cap = capsules_by_user[uid]
        for edge in cap.co_play_edges:
            ca = track_to_idx.get(edge.a)
            cb = track_to_idx.get(edge.b)
            if ca is None or cb is None:
                continue
            w = 0.5 * math.log1p(max(0.0, edge.w))
            if w > 0.0:
                rows.extend((row_cursor, row_cursor))
                cols.extend((ca, cb))
                vals.extend((w, w))
                row_cursor += 1

    mat = csr_matrix(
        (np.asarray(vals, dtype=np.float32), (np.asarray(rows, dtype=np.int32), np.asarray(cols, dtype=np.int32))),
        shape=(row_cursor, n_cols),
        dtype=np.float32,
    )

    model = implicit.cpu.als.AlternatingLeastSquares(
        factors=64,
        regularization=0.08,
        alpha=24.0,
        iterations=15,
        dtype=np.float32,
        random_state=config.random_seed,
        num_threads=1,
        calculate_training_loss=False,
    )
    model.fit(mat)

    raw_track_vecs = np.asarray(model.item_factors[:n_tracks], dtype=np.float32)
    norms = np.linalg.norm(raw_track_vecs, axis=1, keepdims=True) + 1e-12
    track_vecs_norm = (raw_track_vecs / norms).astype(np.float32)

    bridge_eligible = {
        dc.id
        for uid in active_users
        for dc in capsules_by_user[uid].discovery_candidates
        if dc.bridge_score >= 0.5
    }
    eligible_track_ids = [
        vid for vid in all_tracks if track_df.get(vid, 0) >= 2 or vid in bridge_eligible
    ]
    if not eligible_track_ids:
        eligible_track_ids = all_tracks

    eligible_vecs = np.vstack([track_vecs_norm[track_to_idx[vid]] for vid in eligible_track_ids]).astype(np.float32)
    index = voyager.Index(
        voyager.Space.Cosine,
        num_dimensions=64,
        M=16,
        ef_construction=200,
        random_seed=config.random_seed,
        storage_data_type=voyager.StorageDataType.Float32,
    )
    index.add_items(eligible_vecs, ids=np.arange(len(eligible_track_ids), dtype=np.int64), num_threads=1)

    return TrainedAlsArtifacts(
        regime="HYBRID_ALS_OT",
        lambda_collab=compute_lambda_collab(n_active),
        n_active_users=n_active,
        n_tracks_df2=n_tracks_df2,
        n_edges=nnz_edges,
        track_id_to_idx=track_to_idx,
        track_vecs_norm=track_vecs_norm,
        eligible_track_ids=eligible_track_ids,
        eligible_catalog=catalog,
        voyager_index=index,
    )


def build_model_bundle_tar_zst(
    artifacts: TrainedAlsArtifacts,
    utc_date_iso: str,
    applied_count: int,
    out_path: Path,
) -> bytes:
    buf = io.BytesIO()
    with tarfile.open(fileobj=buf, mode="w") as tar:
        manifest = json.dumps(
            {
                "run_date": utc_date_iso,
                "regime": artifacts.regime,
                "lambda_collab": artifacts.lambda_collab,
                "n_users": artifacts.n_active_users,
                "n_tracks_df2": artifacts.n_tracks_df2,
                "n_edges": artifacts.n_edges,
                "applied_count": applied_count,
            },
            sort_keys=True,
        ).encode("utf-8")
        info = tarfile.TarInfo("run_manifest.json")
        info.size = len(manifest)
        tar.addfile(info, io.BytesIO(manifest))

        if artifacts.voyager_index is not None and artifacts.track_vecs_norm is not None:
            hnsw_bytes = artifacts.voyager_index.as_bytes()
            h_info = tarfile.TarInfo("voyager_64d.hnsw")
            h_info.size = len(hnsw_bytes)
            tar.addfile(h_info, io.BytesIO(hnsw_bytes))

            df_tracks = pl.DataFrame(
                {
                    "video_id": artifacts.eligible_track_ids,
                    "title": [artifacts.eligible_catalog[v].t for v in artifacts.eligible_track_ids],
                    "artist_name": [artifacts.eligible_catalog[v].a for v in artifacts.eligible_track_ids],
                }
            )
            pq_buf = io.BytesIO()
            df_tracks.write_parquet(pq_buf)
            pq_bytes = pq_buf.getvalue()
            p_info = tarfile.TarInfo("tracks_64d.parquet")
            p_info.size = len(pq_bytes)
            tar.addfile(p_info, io.BytesIO(pq_bytes))

    compressed = zstd.ZstdCompressor(level=6).compress(buf.getvalue())
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_bytes(compressed)
    return compressed
