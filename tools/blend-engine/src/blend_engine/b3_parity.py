from __future__ import annotations

import math
from dataclasses import dataclass
from datetime import date

from .crypto_seed import quantize_1e6, track_jitter
from .models import (
    BlendMemberStatV1,
    BlendOverlayV1,
    BlendPairwiseMatchV1,
    BlendSlateTrackPayload,
    BlendStoryPayloadV1,
    ImpressionHistoryRow,
    TasteCapsuleV1,
    TrackSeedMeta,
)

CO_ATTRIBUTION_THRESHOLD = 0.38
SECONDARY_BRIDGE_THRESHOLD = 0.22
TARGET_SLATE_SIZE = 50
MAX_CONSENSUS_SLOTS = 14
MAX_PER_ARTIST = 2
MAX_BRIDGE_PER_SEED_OWNER = 2


def is_active_member(capsule: TasteCapsuleV1 | None) -> bool:
    return capsule is not None and (bool(capsule.familiar_tracks) or bool(capsule.discovery_candidates))


@dataclass(slots=True)
class EvaluatedTrack:
    video_id: str
    meta: TrackSeedMeta
    direct_by_user: dict[str, float]
    affinity_by_user: dict[str, float]
    is_in_any_top40_familiar: bool
    is_discovery_or_bridge: bool
    seed_owner_user_id: str | None


@dataclass(slots=True)
class EvaluatedPool:
    sorted_member_ids: list[str]
    capsules_by_user: dict[str, TasteCapsuleV1 | None]
    active_member_ids: set[str]
    tracks: list[EvaluatedTrack]


def evaluate_pool(
    capsules_by_user: dict[str, TasteCapsuleV1 | None],
    server_vetoed_track_ids: set[str],
    extra_bridge_tracks: list[tuple[str, TrackSeedMeta, str | None, float]] | None = None,
) -> EvaluatedPool:
    """
    extra_bridge_tracks: list of (video_id, TrackSeedMeta, seed_owner_user_id, bridge_score).
    """
    sorted_ids = sorted(capsules_by_user.keys())
    active_ids = {uid for uid in sorted_ids if is_active_member(capsules_by_user[uid])}

    vetoed_tracks = set(server_vetoed_track_ids)
    vetoed_artists: set[str] = set()
    for uid in sorted_ids:
        cap = capsules_by_user[uid]
        if cap is None:
            continue
        vetoed_tracks.update(cap.vetoed_video_ids)
        vetoed_artists.update(cap.vetoed_artist_ids)

    catalog: dict[str, TrackSeedMeta] = {}
    familiar_by_user: dict[str, dict[str, tuple[float, float, bool]]] = {}
    top40_ids: set[str] = set()
    discovery_by_user: dict[str, dict[str, float]] = {}
    artist_by_user: dict[str, dict[str, float]] = {}
    co_play_adj: dict[str, list[tuple[str, float]]] = {}
    discovery_set: set[str] = set()
    seed_owner_by_vid: dict[str, str] = {}

    for uid in sorted_ids:
        cap = capsules_by_user[uid]
        if cap is None:
            familiar_by_user[uid] = {}
            discovery_by_user[uid] = {}
            artist_by_user[uid] = {}
            continue

        for vid, meta in cap.track_catalog.items():
            if vid not in catalog and meta.t.strip() and meta.d > 0:
                catalog[vid] = meta

        fam_map: dict[str, tuple[float, float, bool]] = {}
        for idx, entry in enumerate(cap.familiar_tracks):
            fam_map[entry.id] = (entry.norm_score, entry.fast_share, entry.liked)
            if idx < 40:
                top40_ids.add(entry.id)
        familiar_by_user[uid] = fam_map

        disc_map: dict[str, float] = {}
        for entry in cap.discovery_candidates:
            disc_map[entry.id] = entry.bridge_score
            discovery_set.add(entry.id)
            seed_owner_by_vid.setdefault(entry.id, uid)
        discovery_by_user[uid] = disc_map

        art_map: dict[str, float] = {}
        for artist in cap.top_artists:
            art_map[artist.id] = max(art_map.get(artist.id, 0.0), artist.norm_score)
            if artist.name and artist.name.strip():
                nkey = f"name:{artist.name.strip().lower()}"
                art_map[nkey] = max(art_map.get(nkey, 0.0), artist.norm_score)
        artist_by_user[uid] = art_map

        for edge in cap.co_play_edges:
            co_play_adj.setdefault(edge.a, []).append((edge.b, edge.w))
            co_play_adj.setdefault(edge.b, []).append((edge.a, edge.w))

    ext_bridge_map: dict[str, tuple[str | None, float]] = {}
    if extra_bridge_tracks:
        for vid, meta, owner_uid, b_score in extra_bridge_tracks:
            if not meta.t.strip() or meta.d <= 0:
                continue
            catalog.setdefault(vid, meta)
            ext_bridge_map.setdefault(vid, (owner_uid, b_score))
            discovery_set.add(vid)
            if owner_uid is not None:
                seed_owner_by_vid.setdefault(vid, owner_uid)

    eligible_vids = sorted(
        vid
        for vid, meta in catalog.items()
        if vid not in vetoed_tracks and (meta.aid is None or meta.aid not in vetoed_artists)
    )

    evaluated: list[EvaluatedTrack] = []
    for vid in eligible_vids:
        meta = catalog[vid]
        direct_map: dict[str, float] = {}
        affinity_map: dict[str, float] = {}
        neighbors = co_play_adj.get(vid, ())

        for uid in sorted_ids:
            fam = familiar_by_user[uid].get(vid)
            disc = discovery_by_user[uid].get(vid)
            ext = ext_bridge_map.get(vid)

            if fam is not None:
                norm_score, fast_share, liked = fam
                direct = min(1.0, norm_score * (1.0 + 0.18 * fast_share + (0.08 if liked else 0.0)))
            elif disc is not None:
                direct = 0.62 * disc
            elif ext is not None and ext[0] == uid:
                direct = 0.62 * ext[1]
            else:
                direct = 0.0

            art_scores = artist_by_user[uid]
            artist_score = (
                art_scores.get(meta.aid, 0.0)
                if meta.aid
                else art_scores.get(f"name:{meta.a.strip().lower()}", 0.0)
            )
            if artist_score == 0.0 and meta.a.strip():
                artist_score = art_scores.get(f"name:{meta.a.strip().lower()}", 0.0)

            user_fam = familiar_by_user[uid]
            max_coplay = 0.0
            for neighbor_id, edge_w in neighbors:
                n_entry = user_fam.get(neighbor_id)
                if n_entry is not None:
                    prod = edge_w * n_entry[0]
                    if prod > max_coplay:
                        max_coplay = prod

            indirect = 0.72 * artist_score + 0.28 * max_coplay
            s_val = min(1.0, max(0.0, max(direct, 0.78 * indirect)))
            direct_map[uid] = direct
            affinity_map[uid] = s_val

        evaluated.append(
            EvaluatedTrack(
                video_id=vid,
                meta=meta,
                direct_by_user=direct_map,
                affinity_by_user=affinity_map,
                is_in_any_top40_familiar=vid in top40_ids,
                is_discovery_or_bridge=vid in discovery_set,
                seed_owner_user_id=seed_owner_by_vid.get(vid),
            )
        )

    return EvaluatedPool(
        sorted_member_ids=sorted_ids,
        capsules_by_user=capsules_by_user,
        active_member_ids=active_ids,
        tracks=evaluated,
    )


def weighted_jaccard(x: dict[str, float], y: dict[str, float]) -> float:
    if not x or not y:
        return 0.0
    keys = set(x.keys()) | set(y.keys())
    num = sum(min(x.get(k, 0.0), y.get(k, 0.0)) for k in keys)
    den = sum(max(x.get(k, 0.0), y.get(k, 0.0)) for k in keys)
    return num / (den + 1e-9)


def _concave_jaccard(j: float) -> float:
    j_clamped = min(1.0, max(0.0, j))
    return 1.0 - (1.0 - j_clamped) ** 2.4


def _trait_cosine(zu: list[float], zv: list[float]) -> float:
    if len(zu) != 6 or len(zv) != 6:
        return 0.5
    dot = sum(a * b for a, b in zip(zu, zv))
    nu = sum(a * a for a in zu)
    nv = sum(b * b for b in zv)
    if nu <= 1e-9 or nv <= 1e-9:
        return 0.5
    cos = max(-1.0, min(1.0, dot / (math.sqrt(nu) * math.sqrt(nv))))
    return (1.0 + cos) / 2.0


def _acoustic_gaussian(u: TasteCapsuleV1, v: TasteCapsuleV1) -> float:
    bu, bv = u.acoustic_profile.mean_bpm, v.acoustic_profile.mean_bpm
    eu, ev = u.acoustic_profile.mean_energy, v.acoustic_profile.mean_energy
    bpm_part = math.exp(-((bu - bv) ** 2) / (2.0 * 28.0 * 28.0)) if (bu is not None and bv is not None) else 0.5
    en_part = math.exp(-((eu - ev) ** 2) / (2.0 * 0.25 * 0.25)) if (eu is not None and ev is not None) else 0.5
    return 0.5 * bpm_part + 0.5 * en_part


def compute_b3_pair_raw_and_meta(
    u: str,
    v: str,
    pool: EvaluatedPool,
    track_by_id: dict[str, EvaluatedTrack],
) -> tuple[float, list[str], str | None]:
    cap_u = pool.capsules_by_user[u]
    cap_v = pool.capsules_by_user[v]
    assert cap_u is not None and cap_v is not None

    def artist_map(c: TasteCapsuleV1) -> dict[str, float]:
        out: dict[str, float] = {}
        for a in c.top_artists:
            key = a.id if a.id.strip() else f"name:{(a.name or '').strip().lower()}"
            out[key] = max(out.get(key, 0.0), a.norm_score)
        return out

    au, av = artist_map(cap_u), artist_map(cap_v)
    s_art = _concave_jaccard(weighted_jaccard(au, av))

    fu = {e.id: e.norm_score for e in cap_u.familiar_tracks}
    fv = {e.id: e.norm_score for e in cap_v.familiar_tracks}
    top20 = {e.id for e in cap_u.familiar_tracks[:20]} | {e.id for e in cap_v.familiar_tracks[:20]}
    if top20:
        cross = sum(
            min(
                track_by_id[vid].affinity_by_user.get(u, 0.0),
                track_by_id[vid].affinity_by_user.get(v, 0.0),
            )
            for vid in top20
            if vid in track_by_id
        ) / float(len(top20))
    else:
        cross = 0.0
    s_trk = _concave_jaccard(weighted_jaccard(fu, fv)) * 0.55 + 0.45 * cross

    gu = {g.genre: g.norm_score for g in cap_u.top_genres}
    gv = {g.genre: g.norm_score for g in cap_v.top_genres}
    has_genres = len(gu) >= 2 and len(gv) >= 2
    s_gen = _concave_jaccard(weighted_jaccard(gu, gv)) if has_genres else 0.0

    s_trait = _trait_cosine(cap_u.trait_vector, cap_v.trait_vector)
    s_aco = _acoustic_gaussian(cap_u, cap_v)

    if has_genres:
        raw = 0.36 * s_art + 0.26 * s_trk + 0.14 * s_gen + 0.12 * s_trait + 0.12 * s_aco
    else:
        raw = (0.36 + 0.14 * 0.75) * s_art + 0.26 * s_trk + 0.12 * s_trait + (0.12 + 0.14 * 0.25) * s_aco

    shared_candidates: dict[str, tuple[str, float]] = {}
    for a in cap_u.top_artists:
        if not a.name or not a.name.strip():
            continue
        partner = av.get(a.id)
        if partner is None:
            partner = av.get(f"name:{a.name.strip().lower()}")
        if partner is None:
            continue
        lname = a.name.strip().lower()
        score = min(a.norm_score, partner)
        if lname not in shared_candidates or score > shared_candidates[lname][1]:
            shared_candidates[lname] = (a.name.strip(), score)

    shared_artists = [
        name
        for name, _ in sorted(
            shared_candidates.values(),
            key=lambda item: (-quantize_1e6(item[1]), item[0]),
        )[:3]
    ]

    anchor_track = None
    best_anchor_key: tuple[int, str] | None = None
    for t in pool.tracks:
        su = t.affinity_by_user.get(u, 0.0)
        sv = t.affinity_by_user.get(v, 0.0)
        if su >= CO_ATTRIBUTION_THRESHOLD and sv >= CO_ATTRIBUTION_THRESHOLD:
            q = quantize_1e6(min(su, sv))
            if best_anchor_key is None or q > best_anchor_key[0] or (q == best_anchor_key[0] and t.video_id < best_anchor_key[1]):
                best_anchor_key = (q, t.video_id)
                anchor_track = t.video_id

    return raw, shared_artists, anchor_track


def calibrate_match_pct(raw_score: float) -> int:
    val = 18.0 + 80.0 * (max(0.0, raw_score) ** 0.78)
    return int(math.floor(max(12.0, min(99.0, val)) + 0.5))


def aggregate_group_match_pct(active_count: int, active_pair_scores: list[int]) -> tuple[int, bool]:
    if active_count <= 1:
        return 50, True
    if len(active_pair_scores) == 1:
        return active_pair_scores[0], False
    mean_sqrt = sum(math.sqrt(float(s)) for s in active_pair_scores) / float(len(active_pair_scores))
    pct = int(math.floor(mean_sqrt * mean_sqrt + 0.5))
    return max(12, min(99, pct)), False


def resolve_contributors(track: EvaluatedTrack, sorted_ids: list[str]) -> list[str]:
    qualified = sorted(
        (uid for uid in sorted_ids if track.affinity_by_user.get(uid, 0.0) >= CO_ATTRIBUTION_THRESHOLD),
        key=lambda uid: (-quantize_1e6(track.affinity_by_user.get(uid, 0.0)), uid),
    )
    if qualified:
        return qualified

    owner = track.seed_owner_user_id if track.seed_owner_user_id in sorted_ids else None
    if owner is not None:
        out = [owner]
        sec_candidates = [
            uid
            for uid in sorted_ids
            if uid != owner and track.affinity_by_user.get(uid, 0.0) >= SECONDARY_BRIDGE_THRESHOLD
        ]
        if sec_candidates:
            sec_candidates.sort(key=lambda uid: (-quantize_1e6(track.affinity_by_user.get(uid, 0.0)), uid))
            out.append(sec_candidates[0])
        return out

    best = min(
        sorted_ids,
        key=lambda uid: (-quantize_1e6(track.affinity_by_user.get(uid, 0.0)), uid),
    )
    return [best]


def _build_fatigue_map(history: tuple[ImpressionHistoryRow, ...], utc_date_iso: str) -> dict[str, float]:
    if not history:
        return {}
    try:
        today = date.fromisoformat(utc_date_iso)
    except ValueError:
        return {}
    out: dict[str, float] = {}
    for row in history:
        try:
            served = date.fromisoformat(row.last_served_date)
        except ValueError:
            continue
        age = (today - served).days
        if not (0 <= age <= 3):
            continue
        if row.serve_streak <= 0:
            out[row.track_id] = 1.00
        elif row.serve_streak == 1:
            out[row.track_id] = 0.78
        elif row.serve_streak == 2:
            out[row.track_id] = 0.48
        else:
            out[row.track_id] = 0.22
    return out


@dataclass(slots=True)
class SelectedTrack:
    track: EvaluatedTrack
    contributors: list[str]
    consensus_score: float
    selection_rank: int


def allocate_and_sequence(
    pool: EvaluatedPool,
    impression_history: tuple[ImpressionHistoryRow, ...],
    utc_date_iso: str,
    epoch_seed_u64: int,
) -> list[SelectedTrack]:
    if not pool.tracks:
        return []

    sorted_ids = pool.sorted_member_ids
    active_ids = [uid for uid in sorted_ids if uid in pool.active_member_ids]
    fatigue_by_track = _build_fatigue_map(impression_history, utc_date_iso)
    jitter_by_track = {t.video_id: track_jitter(epoch_seed_u64, t.video_id) for t in pool.tracks}

    consensus_by_track: dict[str, float] = {}
    contributors_by_track: dict[str, list[str]] = {}
    solo_scores: dict[str, dict[str, float]] = {}

    k = max(1, len(sorted_ids))
    for t in pool.tracks:
        fatigue = fatigue_by_track.get(t.video_id, 1.0)
        jitter = jitter_by_track[t.video_id]
        affs = sorted((t.affinity_by_user.get(uid, 0.0) for uid in sorted_ids), reverse=True)
        s1 = affs[0] if len(affs) > 0 else 0.0
        s2 = affs[1] if len(affs) > 1 else 0.0
        mean_s = sum(affs) / float(k)
        co_frac = sum(1 for a in affs if a >= CO_ATTRIBUTION_THRESHOLD) / float(k)
        consensus_by_track[t.video_id] = fatigue * (0.55 * math.sqrt(s1 * s2) + 0.30 * mean_s + 0.15 * co_frac) + jitter
        contributors_by_track[t.video_id] = resolve_contributors(t, sorted_ids)

    for u in active_ids:
        per_track: dict[str, float] = {}
        for t in pool.tracks:
            fatigue = fatigue_by_track.get(t.video_id, 1.0)
            jitter = jitter_by_track[t.video_id]
            t_ui = t.direct_by_user.get(u, 0.0)
            max_peer = max((t.affinity_by_user.get(v, 0.0) for v in sorted_ids if v != u), default=0.0)
            per_track[t.video_id] = fatigue * (0.78 * t_ui + 0.22 * max_peer) + jitter
        solo_scores[u] = per_track

    chosen: list[EvaluatedTrack] = []
    chosen_ids: set[str] = set()
    artist_counts: dict[str, int] = {}

    def artist_key(t: EvaluatedTrack) -> str:
        return t.meta.aid if t.meta.aid else f"name:{t.meta.a.strip().lower()}"

    def can_pick(t: EvaluatedTrack) -> bool:
        if t.video_id in chosen_ids:
            return False
        akey = artist_key(t)
        if akey != "name:" and artist_counts.get(akey, 0) >= MAX_PER_ARTIST:
            return False
        return True

    def pick(t: EvaluatedTrack) -> None:
        chosen.append(t)
        chosen_ids.add(t.video_id)
        akey = artist_key(t)
        if akey != "name:":
            artist_counts[akey] = artist_counts.get(akey, 0) + 1

    sorted_consensus = sorted(
        pool.tracks,
        key=lambda t: (-quantize_1e6(consensus_by_track[t.video_id]), t.video_id),
    )

    if len(active_ids) == 0:
        for t in sorted_consensus:
            if len(chosen) >= TARGET_SLATE_SIZE:
                break
            if can_pick(t):
                pick(t)
    elif len(active_ids) == 1:
        solo_uid = active_ids[0]
        for t in sorted_consensus:
            if len(chosen) >= 15:
                break
            if t.is_discovery_or_bridge and t.direct_by_user.get(solo_uid, 0.0) == 0.0 and can_pick(t):
                pick(t)
        solo_ranked = sorted(
            pool.tracks,
            key=lambda t: (-quantize_1e6(solo_scores[solo_uid][t.video_id]), t.video_id),
        )
        for t in solo_ranked:
            if len(chosen) >= TARGET_SLATE_SIZE:
                break
            if can_pick(t):
                pick(t)
    else:
        for t in sorted_consensus:
            if len(chosen) >= MAX_CONSENSUS_SLOTS:
                break
            if len(contributors_by_track[t.video_id]) >= 2 and can_pick(t):
                pick(t)

        bridge_cap = 10 if len(sorted_ids) >= 4 else 8
        bridge_by_owner: dict[str, int] = {}
        bridge_picked = 0
        for t in sorted_consensus:
            if bridge_picked >= bridge_cap or len(chosen) >= TARGET_SLATE_SIZE:
                break
            if not t.is_in_any_top40_familiar and t.is_discovery_or_bridge and can_pick(t):
                owner = t.seed_owner_user_id
                if owner is not None and bridge_by_owner.get(owner, 0) >= MAX_BRIDGE_PER_SEED_OWNER:
                    continue
                pick(t)
                bridge_picked += 1
                if owner is not None:
                    bridge_by_owner[owner] = bridge_by_owner.get(owner, 0) + 1

        credit_by_user = {
            u: sum(1 for t in chosen if u in contributors_by_track[t.video_id]) * 0.5
            for u in active_ids
        }
        solo_slots = {u: 0 for u in active_ids}
        ranked_by_user = {
            u: sorted(pool.tracks, key=lambda t: (-quantize_1e6(solo_scores[u][t.video_id]), t.video_id))
            for u in active_ids
        }
        cursors = {u: 0 for u in active_ids}
        exhausted: set[str] = set()

        while len(chosen) < TARGET_SLATE_SIZE and len(exhausted) < len(active_ids):
            next_user = min(
                (u for u in active_ids if u not in exhausted),
                key=lambda u: (quantize_1e6(solo_slots[u] + credit_by_user[u] + 0.5), u),
            )
            ulist = ranked_by_user[next_user]
            idx = cursors[next_user]
            picked_track: EvaluatedTrack | None = None
            while idx < len(ulist):
                cand = ulist[idx]
                idx += 1
                if can_pick(cand):
                    picked_track = cand
                    break
            cursors[next_user] = idx
            if picked_track is not None:
                pick(picked_track)
                solo_slots[next_user] += 1
            else:
                exhausted.add(next_user)

        if len(chosen) < TARGET_SLATE_SIZE:
            for t in sorted_consensus:
                if len(chosen) >= TARGET_SLATE_SIZE:
                    break
                if can_pick(t):
                    pick(t)

    selected = [
        SelectedTrack(
            track=t,
            contributors=contributors_by_track[t.video_id],
            consensus_score=consensus_by_track[t.video_id],
            selection_rank=idx,
        )
        for idx, t in enumerate(chosen)
    ]
    return _sequence_acoustic(selected, pool)


def _sequence_acoustic(selected: list[SelectedTrack], pool: EvaluatedPool) -> list[SelectedTrack]:
    if len(selected) <= 1:
        return selected

    k = max(1, len(pool.sorted_member_ids))
    user_bpm = {
        uid: float(cap.acoustic_profile.mean_bpm) if (cap and cap.acoustic_profile.mean_bpm is not None) else 112.0
        for uid, cap in pool.capsules_by_user.items()
    }
    user_energy = {
        uid: float(cap.acoustic_profile.mean_energy) if (cap and cap.acoustic_profile.mean_energy is not None) else 0.58
        for uid, cap in pool.capsules_by_user.items()
    }

    def bpm_norm(item: SelectedTrack) -> float:
        primary = item.contributors[0]
        bpm = float(item.track.meta.bpm) if item.track.meta.bpm is not None else user_bpm.get(primary, 112.0)
        return max(0.0, min(1.0, (bpm - 60.0) / 140.0))

    def energy_norm(item: SelectedTrack) -> float:
        primary = item.contributors[0]
        en = float(item.track.meta.en) if item.track.meta.en is not None else user_energy.get(primary, 0.58)
        return max(0.0, min(1.0, en))

    def artist_key(item: SelectedTrack) -> str:
        return item.track.meta.aid if item.track.meta.aid else f"name:{item.track.meta.a.strip().lower()}"

    mutual = [s for s in selected if len(s.contributors) >= 2]
    pool_for_first = mutual if mutual else selected
    first = min(
        pool_for_first,
        key=lambda s: (-quantize_1e6(s.consensus_score), s.track.video_id),
    )

    remaining = [s for s in selected if s.track.video_id != first.track.video_id]
    ordered = [first]
    last_seen = {first.contributors[0]: 0}
    max_rank = float(max(1, len(selected) - 1))

    for slot in range(1, len(selected)):
        prev = ordered[-1]
        prev_bpm = bpm_norm(prev)
        prev_en = energy_norm(prev)
        prev_art = artist_key(prev)

        best_idx = 0
        best_key: tuple[int, str] | None = None
        for i, cand in enumerate(remaining):
            rank_norm = 1.0 - (float(cand.selection_rank) / max_rank)
            d_aco = 0.55 * abs(bpm_norm(cand) - prev_bpm) + 0.45 * abs(energy_norm(cand) - prev_en)
            primary = cand.contributors[0]
            last_slot = last_seen.get(primary, -k)
            turn_bonus = min(1.0, float(slot - last_slot) / float(k))
            same_artist = 1.0 if (prev_art != "name:" and artist_key(cand) == prev_art) else 0.0
            step_score = 0.35 * rank_norm - 0.30 * d_aco + 0.25 * turn_bonus - 1.50 * same_artist
            cand_key = (-quantize_1e6(step_score), cand.track.video_id)
            if best_key is None or cand_key < best_key:
                best_key = cand_key
                best_idx = i

        picked = remaining.pop(best_idx)
        ordered.append(picked)
        last_seen[picked.contributors[0]] = slot

    return ordered


def build_overlay_and_tracks(
    pool: EvaluatedPool,
    sequenced: list[SelectedTrack],
    epoch_seed_hex: str,
    group_match_pct: int,
    is_provisional: bool,
    pairwise_scores: list[BlendPairwiseMatchV1],
    computed_by: str = "batch_b4",
) -> tuple[list[BlendSlateTrackPayload], BlendOverlayV1]:
    attributions: dict[str, list[str]] = {}
    counts_by_member: dict[str, int] = {}
    payload_tracks: list[BlendSlateTrackPayload] = []

    for item in sequenced:
        vid = item.track.video_id
        attributions[vid] = item.contributors
        for uid in item.contributors:
            counts_by_member[uid] = counts_by_member.get(uid, 0) + 1
        meta = item.track.meta
        payload_tracks.append(
            BlendSlateTrackPayload(
                video_id=vid,
                title=meta.t,
                artist_name=meta.a,
                album_name=meta.al,
                duration_sec=meta.d,
                thumb_url=meta.th,
                primary_contributor=item.contributors[0],
            )
        )

    member_stats = [
        BlendMemberStatV1(
            user_id=uid,
            track_count=counts_by_member.get(uid, 0),
            warming_up=uid not in pool.active_member_ids,
        )
        for uid in pool.sorted_member_ids
    ]

    mutual = [s for s in sequenced if len(s.contributors) >= 2]
    anchor = (
        min(mutual, key=lambda s: (-quantize_1e6(s.consensus_score), s.track.video_id))
        if mutual
        else None
    )

    artist_display: dict[str, str] = {}
    for uid in pool.sorted_member_ids:
        cap = pool.capsules_by_user[uid]
        if cap is None:
            continue
        for a in cap.top_artists:
            if a.name and a.name.strip():
                artist_display.setdefault(a.name.strip().lower(), a.name.strip())

    shared_scores: dict[str, float] = {}
    for lkey in artist_display:
        scores: list[float] = []
        for uid in pool.sorted_member_ids:
            cap = pool.capsules_by_user[uid]
            if cap is None:
                continue
            hit = next((a.norm_score for a in cap.top_artists if a.name and a.name.strip().lower() == lkey), None)
            if hit is not None:
                scores.append(hit)
        if len(scores) >= 2:
            scores.sort(reverse=True)
            shared_scores[lkey] = min(scores[0], scores[1]) * len(scores)

    top_shared_artists = [
        artist_display[k]
        for k, _ in sorted(shared_scores.items(), key=lambda kv: (-quantize_1e6(kv[1]), kv[0]))[:3]
    ]

    member_signatures: dict[str, str] = {}
    for uid in pool.sorted_member_ids:
        cap = pool.capsules_by_user[uid]
        if cap is None:
            continue
        if cap.top_genres:
            member_signatures[uid] = min(
                cap.top_genres,
                key=lambda g: (-quantize_1e6(g.norm_score), g.genre),
            ).genre
        elif cap.top_artists:
            named_artists = [a for a in cap.top_artists if a.name and a.name.strip()]
            if named_artists:
                best_a = min(named_artists, key=lambda a: (-quantize_1e6(a.norm_score), a.id))
                member_signatures[uid] = best_a.name.strip()

    vibe_archetype = (
        "HIGH_OVERLAP_TWINS"
        if group_match_pct >= 75
        else "FRESH_DISCOVERY_CREW"
        if group_match_pct >= 48
        else "GENRE_COLLISION"
    )

    story = BlendStoryPayloadV1(
        vibe_archetype=vibe_archetype,
        anchor_track_id=anchor.track.video_id if anchor else None,
        anchor_track_title=anchor.track.meta.t if anchor else None,
        anchor_track_artist=anchor.track.meta.a if anchor else None,
        anchor_contributors=anchor.contributors if anchor else [],
        top_shared_artists=top_shared_artists,
        member_signatures=member_signatures,
    )

    overlay = BlendOverlayV1(
        v=1,
        epoch_seed_hex=epoch_seed_hex,
        computed_by=computed_by,
        is_provisional=is_provisional,
        group_match_pct=group_match_pct,
        pairwise_scores=pairwise_scores,
        member_stats=member_stats,
        story=story,
        track_attributions=attributions,
    )
    return payload_tracks, overlay
