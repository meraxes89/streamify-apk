from __future__ import annotations

import math
from typing import Any

import numpy as np

from .slate_selector import SelectedSlateTrack


def _quantize1e6(val: float) -> int:
    return int(math.floor(val * 1_000_000.0 + 0.5))


def target_energy_curve(pos: int, total: int) -> float:
    """Continuous 4-phase DJ/radio listening arc: Hook -> Build -> Peak -> Cool-down."""
    if total <= 1:
        return 0.65
    frac = float(pos) / float(total - 1)
    if frac <= 0.10:  # Slots 0-5: Hook & Handshake
        return 0.65
    if frac <= 0.48:  # Slots 6-24: Rising wave (0.65 -> 0.85)
        t = (frac - 0.10) / 0.38
        return 0.65 + 0.20 * t
    if frac <= 0.76:  # Slots 25-37: Peak momentum
        return 0.85
    # Slots 38-49: Smooth melodic landing (0.85 -> 0.40)
    t = (frac - 0.76) / 0.24
    return 0.85 - 0.45 * t


def _octave_bpm_dist(b_i: float, b_j: float) -> float:
    diff = min(abs(b_i - b_j), abs(2.0 * b_i - b_j), abs(b_i - 2.0 * b_j))
    return min(1.5, diff / 120.0)


def sequence_arc_beam_tsp(
    selected: list[SelectedSlateTrack],
    artifacts: Any,
    beam_width: int = 64,
    w_emb: float = 0.90,
    w_bpm: float = 0.45,
    w_en: float = 0.50,
    w_turn: float = 0.30,
    w_co: float = 0.65,
    w_same_artist: float = 1.50,
) -> list[SelectedSlateTrack]:
    """Deterministic Width-64 Beam Search TSP + 2-opt polish over the 50-track listening arc."""
    m = len(selected)
    if m <= 2:
        return list(selected)

    # Pin slot 0 to highest-consensus anchor (max min_u s_hat[u, i], tie-break video_id)
    slot0_idx = min(
        range(m),
        key=lambda i: (
            -_quantize1e6(min(selected[i].member_scores.values()) if selected[i].member_scores else 0.0),
            selected[i].video_id,
        ),
    )

    energies = np.asarray(
        [float(t.meta.en) if t.meta.en is not None else 0.60 for t in selected],
        dtype=np.float64,
    )
    bpms = np.asarray(
        [float(t.meta.bpm) if t.meta.bpm is not None else 115.0 for t in selected],
        dtype=np.float64,
    )
    owners = [t.primary_contributor for t in selected]
    artists = [(t.meta.aid or t.meta.a).strip().lower() for t in selected]
    vids = [t.video_id for t in selected]

    has_vecs = getattr(artifacts, "track_vecs_norm", None) is not None and getattr(artifacts, "dim", 0) > 0
    if has_vecs:
        dim = int(artifacts.dim)
        vecs = np.zeros((m, dim), dtype=np.float64)
        for i, t in enumerate(selected):
            t_idx = artifacts.track_id_to_idx.get(t.video_id)
            if t_idx is not None:
                vecs[i] = artifacts.track_vecs_norm[t_idx].astype(np.float64)
        emb_dist = np.clip(1.0 - (vecs @ vecs.T), 0.0, 2.0)
    else:
        emb_dist = np.zeros((m, m), dtype=np.float64)

    co_play_adj = getattr(artifacts, "co_play_adj", {})
    pair_cost = np.zeros((m, m), dtype=np.float64)
    for i in range(m):
        for j in range(m):
            if i == j:
                continue
            c = w_emb * emb_dist[i, j]
            c += w_bpm * _octave_bpm_dist(bpms[i], bpms[j])
            if owners[i] == owners[j]:
                c += w_turn
            if artists[i] and artists[i] == artists[j]:
                c += w_same_artist
            co_w = co_play_adj.get((vids[i], vids[j]), 0.0)
            if co_w > 0.0:
                c -= w_co * math.log1p(co_w)
            pair_cost[i, j] = c

    # Beam state: (cost, last_idx, used_mask_int, path_tuple)
    init_cost = w_en * abs(energies[slot0_idx] - target_energy_curve(0, m))
    beams: list[tuple[float, int, int, tuple[int, ...]]] = [
        (init_cost, slot0_idx, 1 << slot0_idx, (slot0_idx,))
    ]

    for pos in range(1, m):
        e_target = target_energy_curve(pos, m)
        en_penalties = w_en * np.abs(energies - e_target)
        next_candidates: dict[tuple[int, int], tuple[float, int, int, tuple[int, ...]]] = {}

        for cost, last_idx, mask, path in beams:
            row_c = pair_cost[last_idx] + en_penalties
            for nxt in range(m):
                if mask & (1 << nxt):
                    continue
                new_cost = cost + float(row_c[nxt])
                new_mask = mask | (1 << nxt)
                state_key = (new_mask, nxt)
                existing = next_candidates.get(state_key)
                if existing is None or (_quantize1e6(new_cost), vids[nxt]) < (
                    _quantize1e6(existing[0]),
                    vids[existing[1]],
                ):
                    next_candidates[state_key] = (new_cost, nxt, new_mask, path + (nxt,))

        sorted_beams = sorted(
            next_candidates.values(),
            key=lambda b: (_quantize1e6(b[0]), vids[b[1]], tuple(vids[x] for x in b[3])),
        )
        beams = sorted_beams[:beam_width]

    best_path = list(beams[0][3])

    # Deterministic 1-pass 2-opt local polish (keeping slot 0 fixed)
    slot_targets = np.asarray([target_energy_curve(p, m) for p in range(m)], dtype=np.float64)

    def _total_cost(order: list[int]) -> float:
        tot = w_en * abs(float(energies[order[0]]) - float(slot_targets[0]))
        for p in range(1, m):
            tot += float(pair_cost[order[p - 1], order[p]]) + w_en * abs(
                float(energies[order[p]]) - float(slot_targets[p])
            )
        return tot

    cur_cost = _total_cost(best_path)
    improved = True
    while improved:
        improved = False
        for i in range(1, m - 1):
            for j in range(i + 1, m):
                cand = best_path[:i] + list(reversed(best_path[i : j + 1])) + best_path[j + 1 :]
                cand_cost = _total_cost(cand)
                if _quantize1e6(cand_cost) < _quantize1e6(cur_cost):
                    best_path = cand
                    cur_cost = cand_cost
                    improved = True
                    break
            if improved:
                break

    return [selected[i] for i in best_path]
