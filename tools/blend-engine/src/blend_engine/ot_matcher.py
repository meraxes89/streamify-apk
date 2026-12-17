from __future__ import annotations

from dataclasses import dataclass

from typing import Any

import numpy as np
import ot
from sklearn.cluster import KMeans
from sklearn.mixture import GaussianMixture

from .b3_parity import (
    EvaluatedPool,
    aggregate_group_match_pct,
    calibrate_match_pct,
    compute_b3_pair_raw_and_meta,
)
from .models import BlendPairwiseMatchV1, TasteCapsuleV1, TrackSeedMeta


@dataclass(slots=True)
class UserSubClusters:
    centroids: np.ndarray  # (K_u, 64) L2-normalized float64
    weights: np.ndarray  # (K_u,) summing to 1.0


def extract_user_subclusters(
    capsule: TasteCapsuleV1,
    artifacts: Any,
    random_seed: int,
) -> UserSubClusters | None:
    if artifacts.track_vecs_norm is None:
        return None
    vecs: list[np.ndarray] = []
    masses: list[float] = []
    for ft in capsule.familiar_tracks:
        idx = artifacts.track_id_to_idx.get(ft.id)
        if idx is None:
            continue
        vecs.append(artifacts.track_vecs_norm[idx].astype(np.float64))
        masses.append(max(1e-6, ft.norm_score * (1.0 + 0.15 * ft.fast_share)))

    if len(vecs) < 4:
        return None

    x = np.vstack(vecs)
    m = np.asarray(masses, dtype=np.float64)
    k_u = min(3, max(1, len(vecs) // 4))
    if k_u == 1:
        centroid = np.average(x, axis=0, weights=m)
        centroid = centroid / (np.linalg.norm(centroid) + 1e-12)
        return UserSubClusters(centroids=centroid.reshape(1, -1), weights=np.asarray([1.0], dtype=np.float64))

    if len(vecs) >= 12:
        gmm = GaussianMixture(
            n_components=k_u,
            covariance_type="diag",
            reg_covar=1e-4,
            n_init=3,
            random_state=random_seed,
        )
        labels = gmm.fit_predict(x)
    else:
        km = KMeans(n_clusters=k_u, n_init=5, random_state=random_seed)
        labels = km.fit_predict(x, sample_weight=m)

    centroids = np.zeros((k_u, x.shape[1]), dtype=np.float64)
    weights = np.zeros(k_u, dtype=np.float64)
    for c in range(k_u):
        mask = labels == c
        if not np.any(mask):
            continue
        c_vec = np.average(x[mask], axis=0, weights=m[mask])
        centroids[c] = c_vec / (np.linalg.norm(c_vec) + 1e-12)
        weights[c] = float(np.sum(m[mask]))

    keep = weights > 0.0
    centroids = centroids[keep]
    weights = weights[keep]
    weights = weights / (np.sum(weights) + 1e-12)
    return UserSubClusters(centroids=centroids, weights=weights)


def compute_ot_pair_similarity_and_plan(
    cu: UserSubClusters,
    cv: UserSubClusters,
) -> tuple[float, np.ndarray]:
    dots = np.clip(cu.centroids @ cv.centroids.T, -1.0, 1.0)
    cost = np.clip((1.0 - dots) * 0.5, 0.0, 1.0)
    plan = ot.emd(cu.weights, cv.weights, cost)
    d_ot = float(np.sum(plan * cost))
    d_ot = max(0.0, min(1.0, d_ot))
    s_ot = (1.0 - d_ot) ** 1.35
    return s_ot, plan


def retrieve_voyager_bridges(
    clusters_by_user: dict[str, UserSubClusters | None],
    artifacts: Any,
    existing_ids: set[str],
    vetoed_track_ids: set[str],
    vetoed_artist_ids: set[str],
    k_per_barycenter: int = 40,
) -> list[tuple[str, TrackSeedMeta, str | None, float]]:
    if artifacts.voyager_index is None or not artifacts.eligible_track_ids:
        return []

    active_uids = sorted(uid for uid, cl in clusters_by_user.items() if cl is not None)
    if len(active_uids) < 2:
        return []

    candidate_midpoints: list[tuple[float, str, np.ndarray]] = []
    # Full-group Fréchet barycenter over each member's dominant sub-taste
    group_vec = np.zeros_like(clusters_by_user[active_uids[0]].centroids[0], dtype=np.float64)
    for uid in active_uids:
        cl = clusters_by_user[uid]
        assert cl is not None
        dom_idx = int(np.argmax(cl.weights))
        group_vec += float(cl.weights[dom_idx]) * cl.centroids[dom_idx]
    group_norm = float(np.linalg.norm(group_vec))
    if group_norm > 1e-12:
        candidate_midpoints.append((2.0, active_uids[0], (group_vec / group_norm).astype(np.float32)))

    for i in range(len(active_uids)):
        for j in range(i + 1, len(active_uids)):
            u, v = active_uids[i], active_uids[j]
            cu, cv = clusters_by_user[u], clusters_by_user[v]
            assert cu is not None and cv is not None
            _, plan = compute_ot_pair_similarity_and_plan(cu, cv)
            for c_idx in range(cu.centroids.shape[0]):
                for m_idx in range(cv.centroids.shape[0]):
                    mass = float(plan[c_idx, m_idx])
                    if mass <= 1e-6:
                        continue
                    mid = cu.centroids[c_idx] + cv.centroids[m_idx]
                    mid = (mid / (np.linalg.norm(mid) + 1e-12)).astype(np.float32)
                    candidate_midpoints.append((mass, u, mid))

    candidate_midpoints.sort(key=lambda item: (-item[0], item[1]))
    top_midpoints = candidate_midpoints[:5]

    out: list[tuple[str, TrackSeedMeta, str | None, float]] = []
    seen_vids = set(existing_ids)
    k_query = min(k_per_barycenter, len(artifacts.eligible_track_ids))
    for _, owner_uid, mid in top_midpoints:
        neighbors, distances = artifacts.voyager_index.query(mid, k=k_query, query_ef=100)
        for idx, dist in zip(neighbors.tolist(), distances.tolist()):
            if idx < 0 or idx >= len(artifacts.eligible_track_ids):
                continue
            vid = artifacts.eligible_track_ids[idx]
            if vid in seen_vids or vid in vetoed_track_ids:
                continue
            meta = artifacts.eligible_catalog.get(vid)
            if meta is None or (meta.aid is not None and meta.aid in vetoed_artist_ids):
                continue
            seen_vids.add(vid)
            sim = max(0.0, min(1.0, 1.0 - float(dist)))
            out.append((vid, meta, owner_uid, sim))
    return out


def score_group_and_fuse_affinities(
    pool: EvaluatedPool,
    artifacts: Any,
    clusters_by_user: dict[str, UserSubClusters | None],
) -> tuple[int, bool, list[BlendPairwiseMatchV1]]:
    members = pool.sorted_member_ids
    track_by_id = {t.video_id: t for t in pool.tracks}
    is_ml_regime = artifacts.regime in ("HYBRID_ALS_OT", "GRAPH_SVD_OT") and artifacts.track_vecs_norm is not None

    # Fuse S_B4(u, i) into pool.tracks when latent vectors are active.
    if is_ml_regime:
        lam = artifacts.lambda_collab
        for t in pool.tracks:
            idx = artifacts.track_id_to_idx.get(t.video_id)
            if idx is None:
                continue
            v_i = artifacts.track_vecs_norm[idx].astype(np.float64)
            for uid in pool.active_member_ids:
                cl = clusters_by_user.get(uid)
                if cl is None:
                    continue
                max_dot = float(np.max(cl.centroids @ v_i))
                l_ui = max(0.0, min(1.0, (max_dot - 0.15) / 0.85))
                s_b3 = t.affinity_by_user.get(uid, 0.0)
                t.affinity_by_user[uid] = max(s_b3, (1.0 - lam) * s_b3 + lam * 0.88 * l_ui)

    pairwise: list[BlendPairwiseMatchV1] = []
    active_pair_scores: list[int] = []

    for i in range(len(members)):
        for j in range(i + 1, len(members)):
            u, v = members[i], members[j]
            if u not in pool.active_member_ids or v not in pool.active_member_ids:
                pairwise.append(BlendPairwiseMatchV1(user_a=u, user_b=v, match_pct=None))
                continue

            raw_b3, shared_artists, anchor = compute_b3_pair_raw_and_meta(u, v, pool, track_by_id)
            cu, cv = clusters_by_user.get(u), clusters_by_user.get(v)
            if is_ml_regime and cu is not None and cv is not None:
                s_ot, _ = compute_ot_pair_similarity_and_plan(cu, cv)
                raw_final = (1.0 - artifacts.lambda_collab) * raw_b3 + artifacts.lambda_collab * s_ot
            else:
                raw_final = raw_b3

            pct = calibrate_match_pct(raw_final)
            active_pair_scores.append(pct)
            pairwise.append(
                BlendPairwiseMatchV1(
                    user_a=u,
                    user_b=v,
                    match_pct=pct,
                    shared_artist_names=shared_artists,
                    anchor_track_id=anchor,
                )
            )

    group_pct, provisional = aggregate_group_match_pct(len(pool.active_member_ids), active_pair_scores)
    return group_pct, provisional, pairwise
