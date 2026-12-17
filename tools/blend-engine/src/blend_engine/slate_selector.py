from __future__ import annotations

import math
from dataclasses import dataclass
from typing import Any

import numpy as np

from .models import ImpressionHistoryRow, TasteCapsuleV1, TrackSeedMeta
from .ot_matcher import UserSubClusters


@dataclass(frozen=True, slots=True)
class SelectedSlateTrack:
    video_id: str
    meta: TrackSeedMeta
    primary_contributor: str
    contributors: tuple[str, ...]
    attribution_reason: str
    group_utility: float
    member_scores: dict[str, float]


def _quantize1e6(val: float) -> int:
    return int(math.floor(val * 1_000_000.0 + 0.5))


def compute_linucb_adjusted_utilities(
    member_ids: list[str],
    capsules_by_user: dict[str, TasteCapsuleV1 | None],
    candidate_ids: list[str],
    s_hat: np.ndarray,  # (U, C)
    artifacts: Any,
    impression_map: dict[str, ImpressionHistoryRow],
    beta_ucb: float = 0.12,
    eta_fatigue: float = 0.22,
    ridge_lambda: float = 1.0,
) -> np.ndarray:
    """Adjusts predicted probabilities with LinUCB exploration bonus and smooth serve_streak decay."""
    n_u, n_c = s_hat.shape
    u_tilde = s_hat.copy()
    if n_c == 0:
        return u_tilde

    # Smooth impression fatigue across all members
    fatigue = np.zeros(n_c, dtype=np.float64)
    for c_idx, vid in enumerate(candidate_ids):
        imp = impression_map.get(vid)
        if imp is not None and imp.serve_streak > 0:
            fatigue[c_idx] = eta_fatigue * (1.0 - math.exp(-float(imp.serve_streak) / 2.0))

    has_vecs = getattr(artifacts, "track_vecs_norm", None) is not None and getattr(artifacts, "dim", 0) > 0
    if has_vecs:
        dim = int(artifacts.dim)
        cand_vecs = np.zeros((n_c, dim), dtype=np.float64)
        valid_vec = np.zeros(n_c, dtype=bool)
        for c_idx, vid in enumerate(candidate_ids):
            t_idx = artifacts.track_id_to_idx.get(vid)
            if t_idx is not None:
                cand_vecs[c_idx] = artifacts.track_vecs_norm[t_idx].astype(np.float64)
                valid_vec[c_idx] = True

        for u_i, uid in enumerate(member_ids):
            cap = capsules_by_user.get(uid)
            if cap is None:
                continue
            fam_ids = {ft.id for ft in cap.familiar_tracks}
            fam_indices = [
                artifacts.track_id_to_idx[ft.id]
                for ft in cap.familiar_tracks
                if ft.id in artifacts.track_id_to_idx
            ]
            sigma = ridge_lambda * np.eye(dim, dtype=np.float64)
            if fam_indices:
                f_vecs = artifacts.track_vecs_norm[fam_indices].astype(np.float64)
                sigma += f_vecs.T @ f_vecs
            sigma_inv = np.linalg.inv(sigma)

            # Vectorized quadratic form: v_i^T Sigma_u^-1 v_i
            quad = np.sum((cand_vecs @ sigma_inv) * cand_vecs, axis=1)
            ucb_std = np.sqrt(np.maximum(0.0, quad))
            novel_mask = np.asarray([vid not in fam_ids for vid in candidate_ids], dtype=np.float64) * valid_vec
            u_tilde[u_i] = np.clip(u_tilde[u_i] + beta_ucb * novel_mask * ucb_std - fatigue, 0.0, 1.2)
    else:
        u_tilde = np.clip(u_tilde - fatigue[None, :], 0.0, 1.2)

    return u_tilde


def select_nash_welfare_slate(
    member_ids: list[str],
    candidate_ids: list[str],
    catalog: dict[str, TrackSeedMeta],
    s_hat: np.ndarray,  # (U, C)
    u_tilde: np.ndarray,  # (U, C)
    clusters_by_user: dict[str, UserSubClusters | None],
    artifacts: Any,
    target_size: int = 50,
    max_per_artist: int = 2,
    eps_nash: float = 0.25,
    lambda_joy: float = 0.35,
    lambda_misery: float = 0.45,
    tau_floor: float = 0.20,
    lambda_div: float = 0.40,
) -> list[SelectedSlateTrack]:
    """Greedy Submodular Maximization of Nash Social Welfare + Facility Location Coverage."""
    n_u, n_c = u_tilde.shape
    if n_u == 0 or n_c == 0:
        return []

    k_select = min(target_size, n_c)

    # Build Facility Location sub-taste medoids q_m (up to 3|G|)
    medoids: list[np.ndarray] = []
    medoid_weights: list[float] = []
    for uid in member_ids:
        cl = clusters_by_user.get(uid)
        if cl is not None and cl.centroids.shape[0] > 0:
            for c_row, w_m in zip(cl.centroids, cl.weights):
                medoids.append(c_row.astype(np.float64))
                medoid_weights.append(float(w_m))

    has_vecs = getattr(artifacts, "track_vecs_norm", None) is not None and len(medoids) > 0
    if has_vecs:
        medoid_mat = np.vstack(medoids)  # (M, D)
        medoid_w = np.asarray(medoid_weights, dtype=np.float64)
        sim_medoid = np.zeros((n_c, len(medoids)), dtype=np.float64)
        for c_idx, vid in enumerate(candidate_ids):
            t_idx = artifacts.track_id_to_idx.get(vid)
            if t_idx is not None:
                v_i = artifacts.track_vecs_norm[t_idx].astype(np.float64)
                sim_medoid[c_idx] = np.maximum(0.0, medoid_mat @ v_i)
        current_cov = np.zeros(len(medoids), dtype=np.float64)
    else:
        sim_medoid = None
        medoid_w = None
        current_cov = None

    cum_utility = np.zeros(n_u, dtype=np.float64)
    primary_counts = np.zeros(n_u, dtype=np.int32)
    artist_counts: dict[str, int] = {}
    selected_indices: list[int] = []
    available = np.ones(n_c, dtype=bool)
    soft_floor = max(1, (35 // n_u) if k_select >= 35 else (k_select // (2 * n_u)))

    artist_keys = [(catalog[vid].aid or catalog[vid].a).strip().lower() for vid in candidate_ids]
    owner_indices = np.argmax(u_tilde, axis=0)
    joy_vec = lambda_joy * np.max(u_tilde, axis=0)
    misery_vec = lambda_misery * np.sum(np.maximum(0.0, tau_floor - u_tilde) ** 2, axis=0)

    for step in range(k_select):
        base_nash = float(np.sum(np.log(eps_nash + cum_utility)))
        new_nash = np.sum(np.log(eps_nash + cum_utility[:, None] + u_tilde), axis=0)
        gains = (new_nash - base_nash) + joy_vec - misery_vec

        if sim_medoid is not None and current_cov is not None and medoid_w is not None:
            cov_gain = np.maximum(0.0, sim_medoid - current_cov[None, :])
            gains = gains + lambda_div * (cov_gain @ medoid_w)

        if step < k_select - 2:
            need_boost = np.where(primary_counts < soft_floor, 0.08, 0.0)
            gains = gains + need_boost[owner_indices]

        best_idx = -1
        best_key = (10**18, "")  # minimize (-quantize1e6(gain), video_id)
        for cap_limit in (max_per_artist, max_per_artist + 2):
            for c_idx in range(n_c):
                if not available[c_idx]:
                    continue
                akey = artist_keys[c_idx]
                if akey and artist_counts.get(akey, 0) >= cap_limit:
                    continue
                key = (-_quantize1e6(float(gains[c_idx])), candidate_ids[c_idx])
                if key < best_key:
                    best_key = key
                    best_idx = c_idx
            if best_idx >= 0:
                break

        if best_idx < 0:
            break

        available[best_idx] = False
        selected_indices.append(best_idx)
        cum_utility += u_tilde[:, best_idx]

        akey = artist_keys[best_idx]
        if akey:
            artist_counts[akey] = artist_counts.get(akey, 0) + 1

        primary_counts[int(owner_indices[best_idx])] += 1

        if sim_medoid is not None and current_cov is not None:
            current_cov = np.maximum(current_cov, sim_medoid[best_idx])

    out: list[SelectedSlateTrack] = []
    for c_idx in selected_indices:
        vid = candidate_ids[c_idx]
        meta = catalog[vid]
        u_col = u_tilde[:, c_idx]
        s_col = s_hat[:, c_idx]
        primary_idx = int(np.argmax(u_col))
        primary_uid = member_ids[primary_idx]

        multi = [uid for u_i, uid in enumerate(member_ids) if s_col[u_i] >= 0.72]
        if primary_uid not in multi:
            multi.insert(0, primary_uid)
        else:
            multi = [primary_uid] + [u for u in multi if u != primary_uid]

        reason = "MUTUAL_FAVORITE" if len(multi) >= 2 else "TASTE_BRIDGE"
        out.append(
            SelectedSlateTrack(
                video_id=vid,
                meta=meta,
                primary_contributor=primary_uid,
                contributors=tuple(multi),
                attribution_reason=reason,
                group_utility=float(np.mean(u_col)),
                member_scores={uid: float(s_col[u_i]) for u_i, uid in enumerate(member_ids)},
            )
        )
    return out
