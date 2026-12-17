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
from scipy.sparse import coo_matrix, csr_matrix, diags
from scipy.sparse.linalg import svds
from sklearn.linear_model import Ridge

from .config import BlendEngineConfig
from .models import TasteCapsuleV1, TrackSeedMeta


@dataclass(slots=True)
class GraphSvdArtifacts:
    regime: str  # "SMALL_N_B3_PARITY" | "GRAPH_SVD_OT"
    lambda_collab: float
    n_active_users: int
    n_tracks_df2: int
    n_edges: int
    dim: int
    user_id_to_idx: dict[str, int]
    track_id_to_idx: dict[str, int]
    artist_id_to_idx: dict[str, int]
    user_vecs_norm: np.ndarray | None  # float32 (N_U, D)
    track_vecs_norm: np.ndarray | None  # float32 (N_T, D)
    artist_vecs_norm: np.ndarray | None  # float32 (N_A, D)
    track_degree: dict[str, int]
    co_play_adj: dict[tuple[str, str], float]
    eligible_track_ids: list[str]
    eligible_catalog: dict[str, TrackSeedMeta]
    voyager_index: object | None


def compute_continuous_lambda_collab(n_active_users: int) -> float:
    """Continuous prior: works from N >= 2 and ramps smoothly toward 0.80 at scale."""
    if n_active_users < 2:
        return 0.0
    ratio = math.log(float(n_active_users) / 25.0 + 1.0) / math.log(20.0)
    return 0.25 + 0.55 * min(1.0, max(0.0, ratio))


def _l2_normalize_rows(mat: np.ndarray) -> np.ndarray:
    norms = np.linalg.norm(mat, axis=1, keepdims=True)
    norms = np.where(norms < 1e-12, 1.0, norms)
    return mat / norms


def _sigmoid(x: np.ndarray | float) -> np.ndarray | float:
    return 1.0 / (1.0 + np.exp(-np.clip(x, -20.0, 20.0)))


def train_graph_svd_and_voyager(
    capsules_by_user: dict[str, TasteCapsuleV1],
    config: BlendEngineConfig,
    session_vetoes_by_user: dict[str, set[str]] | None = None,
    embedding_dim: int = 64,
    alpha_co: float = 1.0,
) -> GraphSvdArtifacts:
    active_users = sorted(
        uid for uid, cap in capsules_by_user.items() if cap.familiar_tracks or cap.discovery_candidates
    )

    track_df: dict[str, int] = {}
    track_degree: dict[str, int] = {}
    catalog: dict[str, TrackSeedMeta] = {}
    artist_ids_set: set[str] = set()
    genre_ids_set: set[str] = set()
    co_play_adj: dict[tuple[str, str], float] = {}
    nnz_edges = 0

    for uid in active_users:
        cap = capsules_by_user[uid]
        seen_tracks_u: set[str] = set()
        for vid, meta in cap.track_catalog.items():
            if vid not in catalog and meta.t.strip() and meta.d > 0:
                catalog[vid] = meta
            if meta.aid and meta.aid.strip():
                artist_ids_set.add(meta.aid.strip())
        for ft in cap.familiar_tracks:
            if ft.id not in seen_tracks_u:
                track_df[ft.id] = track_df.get(ft.id, 0) + 1
                seen_tracks_u.add(ft.id)
            track_degree[ft.id] = track_degree.get(ft.id, 0) + 1
            nnz_edges += 1
        for dc in cap.discovery_candidates:
            if dc.id not in seen_tracks_u:
                track_df[dc.id] = track_df.get(dc.id, 0) + 1
                seen_tracks_u.add(dc.id)
            track_degree[dc.id] = track_degree.get(dc.id, 0) + 1
            nnz_edges += 1
        for ar in cap.top_artists:
            if ar.id.strip():
                artist_ids_set.add(ar.id.strip())
            nnz_edges += 1
        for gr in cap.top_genres:
            if gr.genre.strip():
                genre_ids_set.add(gr.genre.strip().lower())
            nnz_edges += 1

    # Pass 2: ingest co_play_edges after full catalog is populated
    for uid in active_users:
        cap = capsules_by_user[uid]
        for edge in cap.co_play_edges:
            if edge.a in catalog and edge.b in catalog and edge.a != edge.b and edge.w > 0.0:
                w = alpha_co * math.log1p(edge.w)
                co_play_adj[(edge.a, edge.b)] = co_play_adj.get((edge.a, edge.b), 0.0) + w
                co_play_adj[(edge.b, edge.a)] = co_play_adj.get((edge.b, edge.a), 0.0) + w
                track_degree[edge.a] = track_degree.get(edge.a, 0) + 1
                track_degree[edge.b] = track_degree.get(edge.b, 0) + 1
                nnz_edges += 1

    all_tracks = sorted(catalog.keys())
    all_artists = sorted(artist_ids_set)
    all_genres = sorted(genre_ids_set)
    n_active = len(active_users)
    n_tracks_df2 = sum(1 for df in track_df.values() if df >= 2)

    if n_active < 2 or len(all_tracks) < 4:
        return GraphSvdArtifacts(
            regime="SMALL_N_B3_PARITY",
            lambda_collab=0.0,
            n_active_users=n_active,
            n_tracks_df2=n_tracks_df2,
            n_edges=nnz_edges,
            dim=0,
            user_id_to_idx={},
            track_id_to_idx={},
            artist_id_to_idx={},
            user_vecs_norm=None,
            track_vecs_norm=None,
            artist_vecs_norm=None,
            track_degree=track_degree,
            co_play_adj=co_play_adj,
            eligible_track_ids=[],
            eligible_catalog=catalog,
            voyager_index=None,
        )

    n_u = len(active_users)
    n_t = len(all_tracks)
    n_a = len(all_artists)
    n_g = len(all_genres)
    n_nodes = n_u + n_t + n_a + n_g

    user_to_idx = {uid: i for i, uid in enumerate(active_users)}
    track_to_idx = {vid: i for i, vid in enumerate(all_tracks)}
    artist_to_idx = {aid: i for i, aid in enumerate(all_artists)}
    genre_to_idx = {g: i for i, g in enumerate(all_genres)}

    off_t = n_u
    off_a = n_u + n_t
    off_g = n_u + n_t + n_a

    rows: list[int] = []
    cols: list[int] = []
    vals: list[float] = []

    def add_sym(i: int, j: int, w: float) -> None:
        if w <= 0.0 or i == j:
            return
        rows.append(i)
        cols.append(j)
        vals.append(w)
        rows.append(j)
        cols.append(i)
        vals.append(w)

    for uid in active_users:
        u_node = user_to_idx[uid]
        cap = capsules_by_user[uid]
        for ft in cap.familiar_tracks:
            t_local = track_to_idx.get(ft.id)
            if t_local is None:
                continue
            base_w = math.log1p(max(0.0, ft.raw_weight))
            if base_w <= 0.0:
                base_w = max(0.05, ft.norm_score)
            w_ut = base_w * (1.0 + 1.25 * ft.fast_share + (0.50 if ft.liked else 0.0))
            add_sym(u_node, off_t + t_local, w_ut)

        for dc in cap.discovery_candidates:
            t_local = track_to_idx.get(dc.id)
            if t_local is None:
                continue
            w_ud = max(0.05, 0.55 * dc.bridge_score)
            add_sym(u_node, off_t + t_local, w_ud)
            if dc.seed_id and dc.seed_id in track_to_idx:
                s_local = track_to_idx[dc.seed_id]
                kind_w = 1.0 if "RDAMVM" in dc.edge_kind else 0.75
                add_sym(off_t + s_local, off_t + t_local, max(0.05, dc.bridge_score * kind_w))

        for ar in cap.top_artists:
            a_local = artist_to_idx.get(ar.id.strip())
            if a_local is not None:
                add_sym(u_node, off_a + a_local, max(0.05, ar.norm_score * (1.2 if ar.is_anchor else 1.0)))

        for gr in cap.top_genres:
            g_local = genre_to_idx.get(gr.genre.strip().lower())
            if g_local is not None:
                add_sym(u_node, off_g + g_local, max(0.05, gr.norm_score))

    for (a, b), w in sorted(co_play_adj.items()):
        if a < b:
            add_sym(off_t + track_to_idx[a], off_t + track_to_idx[b], w)

    for vid in all_tracks:
        aid = catalog[vid].aid
        if aid and aid.strip() in artist_to_idx:
            add_sym(off_t + track_to_idx[vid], off_a + artist_to_idx[aid.strip()], 1.0)

    adj = coo_matrix((vals, (rows, cols)), shape=(n_nodes, n_nodes), dtype=np.float64).tocsr()
    adj.sum_duplicates()
    adj.sort_indices()

    # 2-hop smoothed transition matrix W2 = P + 0.5 * P^2
    deg = np.asarray(adj.sum(axis=1)).ravel()
    inv_deg = np.where(deg > 0.0, 1.0 / np.maximum(deg, 1e-12), 0.0)
    p_mat = diags(inv_deg) @ adj
    w2 = (p_mat + 0.5 * (p_mat @ p_mat)).tocsr()
    w2.data = np.where(w2.data >= 1e-5, w2.data, 0.0)
    w2.eliminate_zeros()

    # SPPMI with shift k = 2
    row_sum = np.asarray(w2.sum(axis=1)).ravel()
    col_sum = np.asarray(w2.sum(axis=0)).ravel()
    total_mass = float(row_sum.sum())
    if total_mass <= 0.0:
        total_mass = 1.0

    w2_coo = w2.tocoo()
    denom = np.maximum(row_sum[w2_coo.row] * col_sum[w2_coo.col], 1e-12)
    pmi = np.log(np.maximum(w2_coo.data * total_mass / denom, 1e-12)) - math.log(2.0)
    keep = pmi > 0.0
    sppmi = csr_matrix(
        (pmi[keep], (w2_coo.row[keep], w2_coo.col[keep])),
        shape=(n_nodes, n_nodes),
        dtype=np.float64,
    )
    # Symmetrize SPPMI before spectral decomposition
    sppmi = (0.5 * (sppmi + sppmi.T)).tocsr()
    sppmi.sort_indices()

    raw_dim = min(embedding_dim, max(2, n_nodes - 2))
    if sppmi.nnz == 0:
        emb = np.zeros((n_nodes, raw_dim), dtype=np.float64)
        emb[:, 0] = 1.0
    elif n_nodes <= 128:
        dense_sym = sppmi.toarray()
        eigvals, eigvecs = np.linalg.eigh(dense_sym)
        order = np.argsort(-eigvals)[:raw_dim]
        u_svd = eigvecs[:, order]
        s_svd = np.maximum(eigvals[order], 0.0)
        emb = u_svd * np.sqrt(s_svd)[None, :]
    else:
        try:
            v0 = np.ones(n_nodes, dtype=np.float64) / math.sqrt(float(n_nodes))
            u_svd, s_svd, _ = svds(sppmi, k=raw_dim, v0=v0)
            order = np.argsort(-s_svd)
            u_svd = u_svd[:, order]
            s_svd = np.maximum(s_svd[order], 0.0)
            emb = u_svd * np.sqrt(s_svd)[None, :]
        except Exception:
            dense_sym = sppmi.toarray()
            eigvals, eigvecs = np.linalg.eigh(dense_sym)
            order = np.argsort(-eigvals)[:raw_dim]
            u_svd = eigvecs[:, order]
            s_svd = np.maximum(eigvals[order], 0.0)
            emb = u_svd * np.sqrt(s_svd)[None, :]

    if raw_dim < embedding_dim:
        padded = np.zeros((n_nodes, embedding_dim), dtype=np.float64)
        padded[:, :raw_dim] = emb
        emb = padded
    dim = embedding_dim

    emb = _l2_normalize_rows(emb)
    u_vecs = emb[:n_u].copy()
    u_base = u_vecs.copy()
    t_vecs = emb[off_t : off_t + n_t].copy()
    a_vecs = emb[off_a : off_a + n_a].copy() if n_a > 0 else np.zeros((0, dim), dtype=np.float64)

    # 5-epoch deterministic BPR + Margin Repulsion against vetoed tracks/artists
    pos_pairs_by_u: list[tuple[int, np.ndarray, np.ndarray]] = []
    for uid in active_users:
        u_idx = user_to_idx[uid]
        cap = capsules_by_user[uid]
        vetoed_vids = set(cap.vetoed_video_ids)
        if session_vetoes_by_user and uid in session_vetoes_by_user:
            vetoed_vids.update(session_vetoes_by_user[uid])
        vetoed_aids = set(cap.vetoed_artist_ids)
        for vid in all_tracks:
            meta = catalog[vid]
            if meta.aid and meta.aid in vetoed_aids:
                vetoed_vids.add(vid)

        pos_idx = np.asarray(
            [track_to_idx[ft.id] for ft in cap.familiar_tracks if ft.id in track_to_idx and ft.id not in vetoed_vids],
            dtype=np.int64,
        )
        veto_idx = np.asarray(
            [track_to_idx[vid] for vid in sorted(vetoed_vids) if vid in track_to_idx],
            dtype=np.int64,
        )
        if pos_idx.size > 0 or veto_idx.size > 0:
            pos_pairs_by_u.append((u_idx, pos_idx, veto_idx))

    lr = 0.05
    tau_repel = -0.15
    lambda_veto = 0.35
    lambda_reg = 0.05
    rng = np.random.default_rng(config.random_seed)

    for _epoch in range(5):
        for u_idx, pos_idx, veto_idx in pos_pairs_by_u:
            u_vec = u_vecs[u_idx]
            grad_u = lambda_reg * (u_vec - u_base[u_idx])

            if pos_idx.size > 0:
                if veto_idx.size > 0:
                    neg_idx = veto_idx[np.arange(pos_idx.size) % veto_idx.size]
                else:
                    neg_idx = rng.integers(0, n_t, size=pos_idx.size, dtype=np.int64)
                pos_vecs = t_vecs[pos_idx]
                neg_vecs = t_vecs[neg_idx]
                diff = np.sum(u_vec[None, :] * (pos_vecs - neg_vecs), axis=1)
                sig_neg = 1.0 - _sigmoid(diff)  # (P,)
                grad_u -= np.mean(sig_neg[:, None] * (pos_vecs - neg_vecs), axis=0)

            if veto_idx.size > 0:
                v_vecs = t_vecs[veto_idx]
                cos_v = v_vecs @ u_vec
                excess = np.maximum(0.0, cos_v - tau_repel)
                if np.any(excess > 0.0):
                    grad_u += (2.0 * lambda_veto / float(veto_idx.size)) * np.sum(
                        excess[:, None] * v_vecs, axis=0
                    )

            u_vecs[u_idx] = u_vec - lr * grad_u
        u_vecs = _l2_normalize_rows(u_vecs)

    # Cold-start Ridge Regression acoustic projection head
    bpms = np.asarray([float(catalog[v].bpm) if catalog[v].bpm else 115.0 for v in all_tracks], dtype=np.float64)
    bpm_mean, bpm_std = float(np.mean(bpms)), max(float(np.std(bpms)), 1.0)
    durs = np.asarray([float(catalog[v].d) for v in all_tracks], dtype=np.float64)
    dur_mean, dur_std = float(np.mean(durs)), max(float(np.std(durs)), 1.0)

    feat_rows = np.zeros((n_t, 4 + dim), dtype=np.float64)
    degs_t = np.zeros(n_t, dtype=np.float64)
    for idx, vid in enumerate(all_tracks):
        meta = catalog[vid]
        degs_t[idx] = float(track_degree.get(vid, 0))
        feat_rows[idx, 0] = ((float(meta.bpm) if meta.bpm else bpm_mean) - bpm_mean) / bpm_std
        feat_rows[idx, 1] = float(meta.en) if meta.en is not None else 0.60
        feat_rows[idx, 2] = 1.0 if meta.ex else 0.0
        feat_rows[idx, 3] = (float(meta.d) - dur_mean) / dur_std
        if meta.aid and meta.aid.strip() in artist_to_idx:
            feat_rows[idx, 4:] = a_vecs[artist_to_idx[meta.aid.strip()]]

    train_mask = degs_t >= 3.0
    if int(np.sum(train_mask)) >= 8:
        ridge = Ridge(alpha=10.0)
        ridge.fit(feat_rows[train_mask], t_vecs[train_mask])
        t_acoustic = _l2_normalize_rows(ridge.predict(feat_rows))
        gamma = (degs_t / (degs_t + 5.0))[:, None]
        t_vecs = _l2_normalize_rows(gamma * t_vecs + (1.0 - gamma) * t_acoustic)

    user_vecs_f32 = u_vecs.astype(np.float32)
    track_vecs_f32 = t_vecs.astype(np.float32)
    artist_vecs_f32 = a_vecs.astype(np.float32)

    import voyager

    bridge_eligible = {
        dc.id
        for uid in active_users
        for dc in capsules_by_user[uid].discovery_candidates
        if dc.bridge_score >= 0.45
    }
    eligible_track_ids = [
        vid for vid in all_tracks if track_df.get(vid, 0) >= 2 or vid in bridge_eligible or track_degree.get(vid, 0) >= 2
    ]
    if not eligible_track_ids:
        eligible_track_ids = all_tracks

    eligible_vecs = np.vstack([track_vecs_f32[track_to_idx[vid]] for vid in eligible_track_ids]).astype(np.float32)
    storage_type = getattr(voyager.StorageDataType, "E4M3", voyager.StorageDataType.Float32)
    index = voyager.Index(
        voyager.Space.Cosine,
        num_dimensions=dim,
        M=16,
        ef_construction=200,
        random_seed=config.random_seed,
        storage_data_type=storage_type,
    )
    index.add_items(eligible_vecs, ids=np.arange(len(eligible_track_ids), dtype=np.int64), num_threads=1)

    return GraphSvdArtifacts(
        regime="GRAPH_SVD_OT",
        lambda_collab=compute_continuous_lambda_collab(n_active),
        n_active_users=n_active,
        n_tracks_df2=n_tracks_df2,
        n_edges=nnz_edges,
        dim=dim,
        user_id_to_idx=user_to_idx,
        track_id_to_idx=track_to_idx,
        artist_id_to_idx=artist_to_idx,
        user_vecs_norm=user_vecs_f32,
        track_vecs_norm=track_vecs_f32,
        artist_vecs_norm=artist_vecs_f32,
        track_degree=track_degree,
        co_play_adj=co_play_adj,
        eligible_track_ids=eligible_track_ids,
        eligible_catalog=catalog,
        voyager_index=index,
    )


def build_graph_bundle_tar_zst(
    artifacts: GraphSvdArtifacts,
    utc_date_iso: str,
    applied_count: int,
    out_path: Path,
    extra_files: dict[str, bytes] | None = None,
) -> bytes:
    buf = io.BytesIO()
    with tarfile.open(fileobj=buf, mode="w") as tar:
        manifest = json.dumps(
            {
                "run_date": utc_date_iso,
                "regime": artifacts.regime,
                "dim": artifacts.dim,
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

        if extra_files:
            for name, data in sorted(extra_files.items()):
                e_info = tarfile.TarInfo(name)
                e_info.size = len(data)
                tar.addfile(e_info, io.BytesIO(data))

    compressed = zstd.ZstdCompressor(level=9).compress(buf.getvalue())
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_bytes(compressed)
    return compressed
