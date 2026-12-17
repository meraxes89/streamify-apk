from __future__ import annotations

import hashlib
import math
from dataclasses import dataclass
from datetime import date
from typing import Any

import numpy as np

from .config import BlendEngineConfig
from .models import ImpressionHistoryRow, TasteCapsuleV1, TrackSeedMeta
from .ot_matcher import UserSubClusters

FEATURE_NAMES: tuple[str, ...] = (
    # Latent Geometry (6)
    "u_cos",
    "max_subtaste_cos",
    "bpr_margin",
    "track_deg_norm",
    "min_veto_l2",
    "artist_cos",
    # Co-Play & Graph Proximity (5)
    "max_coplay_w",
    "two_hop_score",
    "bridge_score",
    "artist_rank_score",
    "genre_overlap",
    # Acoustic & Trait Fit (6)
    "bpm_z",
    "en_delta",
    "loudness_compat",
    "explicit_fit",
    "trait_cos",
    "dur_norm",
    # Temporal & Fatigue Dynamics (5)
    "fast_share_align",
    "is_familiar",
    "serve_streak",
    "days_since_served",
    "idf_debias",
)


@dataclass(slots=True)
class GbdtRankerArtifacts:
    model: Any | None
    is_fallback: bool
    feature_names: tuple[str, ...] = FEATURE_NAMES

    def dump_model_bytes(self) -> bytes | None:
        if self.model is None:
            return None
        return self.model.booster_.model_to_string().encode("utf-8")


def _quantize1e6(val: float) -> float:
    return math.floor(val * 1_000_000.0 + 0.5) / 1_000_000.0


def _sigmoid(x: np.ndarray) -> np.ndarray:
    return 1.0 / (1.0 + np.exp(-np.clip(x, -20.0, 20.0)))


def _is_holdout_pair(uid: str, vid: str) -> bool:
    digest = hashlib.sha256(f"{uid}|{vid}".encode("utf-8")).digest()
    return (digest[0] % 5) == 0


def _build_user_context(
    uid: str,
    cap: TasteCapsuleV1,
    artifacts: Any,
) -> dict[str, Any]:
    top30_vids = [ft.id for ft in cap.familiar_tracks[:30]]
    artist_scores = {ar.id: ar.norm_score for ar in cap.top_artists}
    familiar_map = {ft.id: ft for ft in cap.familiar_tracks}
    disc_map = {dc.id: dc for dc in cap.discovery_candidates}
    explicit_rate = (
        sum(1.0 for ft in cap.familiar_tracks if ft.id in cap.track_catalog and cap.track_catalog[ft.id].ex)
        / max(1, len(cap.familiar_tracks))
    )
    veto_vecs: list[np.ndarray] = []
    if artifacts.track_vecs_norm is not None:
        for vid in cap.vetoed_video_ids:
            idx = artifacts.track_id_to_idx.get(vid)
            if idx is not None:
                veto_vecs.append(artifacts.track_vecs_norm[idx].astype(np.float64))
    veto_mat = np.vstack(veto_vecs) if veto_vecs else None
    mean_fast_share = (
        sum(ft.fast_share for ft in cap.familiar_tracks) / max(1, len(cap.familiar_tracks))
    )
    genre_set = {gr.genre.strip().lower() for gr in cap.top_genres if gr.genre.strip()}
    return {
        "top30_vids": top30_vids,
        "artist_scores": artist_scores,
        "familiar_map": familiar_map,
        "disc_map": disc_map,
        "explicit_rate": explicit_rate,
        "veto_mat": veto_mat,
        "mean_fast_share": mean_fast_share,
        "genre_set": genre_set,
    }


def extract_pair_features(
    uid: str,
    cap: TasteCapsuleV1,
    u_ctx: dict[str, Any],
    candidate_ids: list[str],
    catalog: dict[str, TrackSeedMeta],
    artifacts: Any,
    subclusters: UserSubClusters | None,
    impression_map: dict[str, ImpressionHistoryRow],
    utc_date_iso: str,
) -> np.ndarray:
    n_cands = len(candidate_ids)
    feats = np.zeros((n_cands, len(FEATURE_NAMES)), dtype=np.float32)

    u_idx = artifacts.user_id_to_idx.get(uid) if hasattr(artifacts, "user_id_to_idx") else None
    u_vec = (
        artifacts.user_vecs_norm[u_idx].astype(np.float64)
        if u_idx is not None and artifacts.user_vecs_norm is not None
        else None
    )

    mean_bpm = cap.acoustic_profile.mean_bpm or 115.0
    std_bpm = max(cap.acoustic_profile.std_bpm or 12.0, 8.0)
    mean_en = cap.acoustic_profile.mean_energy or 0.60
    mean_loud = cap.acoustic_profile.mean_loudness_db or -8.0
    n_users = max(1, artifacts.n_active_users)
    ref_date = date.fromisoformat(utc_date_iso)

    for row_i, vid in enumerate(candidate_ids):
        meta = catalog[vid]
        t_idx = artifacts.track_id_to_idx.get(vid) if artifacts.track_id_to_idx else None
        v_vec = (
            artifacts.track_vecs_norm[t_idx].astype(np.float64)
            if t_idx is not None and artifacts.track_vecs_norm is not None
            else None
        )

        # 1-6: Latent Geometry
        u_cos = float(u_vec @ v_vec) if (u_vec is not None and v_vec is not None) else 0.0
        max_sub_cos = (
            float(np.max(subclusters.centroids @ v_vec))
            if (subclusters is not None and v_vec is not None)
            else u_cos
        )
        bpr_margin = u_cos - (
            float(np.max(u_ctx["veto_mat"] @ u_vec)) if (u_ctx["veto_mat"] is not None and u_vec is not None) else 0.0
        )
        min_veto_l2 = (
            float(np.min(np.linalg.norm(u_ctx["veto_mat"] - v_vec[None, :], axis=1)))
            if (u_ctx["veto_mat"] is not None and v_vec is not None)
            else 2.0
        )
        a_cos = 0.0
        if meta.aid and hasattr(artifacts, "artist_id_to_idx") and artifacts.artist_vecs_norm is not None:
            a_idx = artifacts.artist_id_to_idx.get(meta.aid)
            if a_idx is not None and u_vec is not None:
                a_cos = float(u_vec @ artifacts.artist_vecs_norm[a_idx].astype(np.float64))

        # 7-11: Co-Play & Graph Proximity
        max_coplay = 0.0
        co_play_adj = getattr(artifacts, "co_play_adj", {})
        for seed_vid in u_ctx["top30_vids"]:
            w = co_play_adj.get((seed_vid, vid), 0.0)
            if w > max_coplay:
                max_coplay = w
        deg = float(getattr(artifacts, "track_degree", {}).get(vid, 0))
        two_hop = math.log1p(deg) / 5.0
        dc = u_ctx["disc_map"].get(vid)
        bridge_score = dc.bridge_score if dc is not None else 0.0
        artist_rank_score = u_ctx["artist_scores"].get(meta.aid or "", 0.0)
        genre_overlap = 1.0 if u_ctx["genre_set"] else 0.0

        # 12-17: Acoustic & Trait Fit
        bpm_z = abs((float(meta.bpm) if meta.bpm else mean_bpm) - mean_bpm) / std_bpm
        en_delta = abs((float(meta.en) if meta.en is not None else mean_en) - mean_en)
        loud_compat = max(0.0, 1.0 - abs(mean_loud + 8.0) / 12.0)
        explicit_fit = 1.0 - abs((1.0 if meta.ex else 0.0) - u_ctx["explicit_rate"])
        trait_cos = float(np.mean(cap.trait_vector)) if cap.trait_vector else 0.5
        dur_norm = min(2.0, float(meta.d) / 240.0)

        # 18-22: Temporal & Fatigue Dynamics
        ft = u_ctx["familiar_map"].get(vid)
        fast_share_align = 1.0 - abs((ft.fast_share if ft else 0.2) - u_ctx["mean_fast_share"])
        is_familiar = 1.0 if ft is not None else 0.0
        imp = impression_map.get(vid)
        serve_streak = float(imp.serve_streak) if imp is not None else 0.0
        days_since = 30.0
        if imp is not None and imp.last_served_date:
            try:
                days_since = float(max(0, (ref_date - date.fromisoformat(imp.last_served_date[:10])).days))
            except ValueError:
                days_since = 30.0
        idf_debias = math.log(float(n_users) / (1.0 + deg)) if deg >= 0 else 0.0
        track_deg_norm = min(1.0, math.log1p(max(0.0, deg)) / 6.0)

        row_vals = (
            u_cos,
            max_sub_cos,
            bpr_margin,
            track_deg_norm,
            min_veto_l2,
            a_cos,
            max_coplay,
            two_hop,
            bridge_score,
            artist_rank_score,
            genre_overlap,
            bpm_z,
            en_delta,
            loud_compat,
            explicit_fit,
            trait_cos,
            dur_norm,
            fast_share_align,
            is_familiar,
            serve_streak,
            days_since,
            idf_debias,
        )
        feats[row_i] = np.asarray([_quantize1e6(v) for v in row_vals], dtype=np.float32)

    return feats


def _linear_prior_score(feats: np.ndarray) -> np.ndarray:
    """Calibrated fallback when N < 10 users (deterministic linear combination)."""
    raw = (
        1.45 * feats[:, 0]  # u_cos
        + 1.35 * feats[:, 1]  # max_subtaste_cos
        + 0.40 * feats[:, 2]  # bpr_margin
        + 0.35 * feats[:, 5]  # artist_cos
        + 0.65 * feats[:, 6]  # max_coplay_w
        + 0.55 * feats[:, 8]  # bridge_score
        + 0.70 * feats[:, 9]  # artist_rank_score
        - 0.25 * feats[:, 11]  # bpm_z
        - 0.40 * feats[:, 12]  # en_delta
        + 0.45 * feats[:, 18]  # is_familiar
        - 0.30 * feats[:, 19]  # serve_streak
    )
    return _sigmoid(raw)


def train_self_supervised_ranker(
    capsules_by_user: dict[str, TasteCapsuleV1],
    artifacts: Any,
    clusters_by_user: dict[str, UserSubClusters | None],
    utc_date_iso: str,
    config: BlendEngineConfig,
) -> GbdtRankerArtifacts:
    active_users = sorted(uid for uid, cap in capsules_by_user.items() if cap.familiar_tracks)
    if len(active_users) < 10 or artifacts.track_vecs_norm is None:
        return GbdtRankerArtifacts(model=None, is_fallback=True)

    x_blocks: list[np.ndarray] = []
    y_blocks: list[np.ndarray] = []
    w_blocks: list[np.ndarray] = []
    groups: list[int] = []

    for uid in active_users:
        cap = capsules_by_user[uid]
        u_ctx = _build_user_context(uid, cap, artifacts)
        veto_set = set(cap.vetoed_video_ids)
        veto_aids = set(cap.vetoed_artist_ids)

        cands: list[str] = []
        labels: list[int] = []
        weights: list[float] = []

        for ft in cap.familiar_tracks:
            if ft.id not in artifacts.eligible_catalog or not _is_holdout_pair(uid, ft.id):
                continue
            cands.append(ft.id)
            if ft.liked and ft.norm_score >= 0.7:
                labels.append(4)
            elif ft.fast_share > 0.4:
                labels.append(3)
            else:
                labels.append(2)
            weights.append(1.0)

        for dc in cap.discovery_candidates[:20]:
            if dc.id in artifacts.eligible_catalog and dc.id not in veto_set:
                cands.append(dc.id)
                labels.append(1)
                weights.append(1.0)

        for vid in sorted(veto_set)[:30]:
            if vid in artifacts.eligible_catalog:
                cands.append(vid)
                labels.append(0)
                weights.append(2.0)

        vetoed_artist_tracks = [
            vid
            for vid, meta in sorted(cap.track_catalog.items())
            if vid in artifacts.eligible_catalog and meta.aid and meta.aid in veto_aids and vid not in veto_set
        ][:40]
        for vid in vetoed_artist_tracks:
            cands.append(vid)
            labels.append(0)
            weights.append(2.0)

        if len(cands) < 4 or len(set(labels)) < 2:
            continue

        # Prevent target leakage: mask holdout tracks from familiar_map during training feature extraction
        train_u_ctx = dict(u_ctx)
        holdout_set = set(cands)
        train_u_ctx["familiar_map"] = {
            k: v for k, v in u_ctx["familiar_map"].items() if k not in holdout_set
        }
        x_u = extract_pair_features(
            uid=uid,
            cap=cap,
            u_ctx=train_u_ctx,
            candidate_ids=cands,
            catalog=artifacts.eligible_catalog,
            artifacts=artifacts,
            subclusters=clusters_by_user.get(uid),
            impression_map={},
            utc_date_iso=utc_date_iso,
        )
        x_blocks.append(x_u)
        y_blocks.append(np.asarray(labels, dtype=np.int32))
        w_blocks.append(np.asarray(weights, dtype=np.float32))
        groups.append(len(cands))

    if len(groups) < 5:
        return GbdtRankerArtifacts(model=None, is_fallback=True)

    import lightgbm as lgb

    x_train = np.vstack(x_blocks)
    y_train = np.concatenate(y_blocks)
    w_train = np.concatenate(w_blocks)

    ranker = lgb.LGBMRanker(
        objective="lambdarank",
        n_estimators=150,
        max_depth=4,
        num_leaves=15,
        min_child_samples=10,
        learning_rate=0.05,
        num_threads=1,
        deterministic=True,
        force_col_wise=True,
        random_state=config.random_seed % 100_000,
        verbose=-1,
    )
    ranker.fit(x_train, y_train, sample_weight=w_train, group=groups)
    return GbdtRankerArtifacts(model=ranker, is_fallback=False)


def score_member_candidates(
    member_ids: list[str],
    capsules_by_user: dict[str, TasteCapsuleV1 | None],
    candidate_ids: list[str],
    catalog: dict[str, TrackSeedMeta],
    artifacts: Any,
    clusters_by_user: dict[str, UserSubClusters | None],
    ranker_artifacts: GbdtRankerArtifacts,
    impression_map: dict[str, ImpressionHistoryRow],
    utc_date_iso: str,
) -> np.ndarray:
    """Returns quantized (len(member_ids), len(candidate_ids)) affinity matrix in (0, 1)."""
    scores = np.zeros((len(member_ids), len(candidate_ids)), dtype=np.float64)
    if not candidate_ids:
        return scores

    for u_i, uid in enumerate(member_ids):
        cap = capsules_by_user.get(uid)
        if cap is None:
            scores[u_i, :] = 0.25
            continue
        u_ctx = _build_user_context(uid, cap, artifacts)
        feats = extract_pair_features(
            uid=uid,
            cap=cap,
            u_ctx=u_ctx,
            candidate_ids=candidate_ids,
            catalog=catalog,
            artifacts=artifacts,
            subclusters=clusters_by_user.get(uid),
            impression_map=impression_map,
            utc_date_iso=utc_date_iso,
        )
        if ranker_artifacts.is_fallback or ranker_artifacts.model is None:
            probs = _linear_prior_score(feats)
        else:
            raw_pred = np.asarray(ranker_artifacts.model.predict(feats), dtype=np.float64)
            mean_r = float(np.mean(raw_pred))
            std_r = max(float(np.std(raw_pred)), 1e-6)
            z_pred = np.clip((raw_pred - mean_r) / std_r, -4.0, 4.0)
            probs = _sigmoid(1.5 * z_pred)

        scores[u_i, :] = np.asarray([_quantize1e6(float(p)) for p in probs], dtype=np.float64)

    return scores
