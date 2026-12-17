from __future__ import annotations

from typing import Any

from .b3_parity import (
    SelectedTrack,
    allocate_and_sequence,
    build_overlay_and_tracks,
    evaluate_pool,
    quantize_1e6,
)
from .config import BlendEngineConfig
from .crypto_seed import derive_epoch_seed
from .gbdt_ranker import GbdtRankerArtifacts, score_member_candidates
from .models import ActiveBlendJob, BlendCommitItem, TasteCapsuleV1
from .ot_matcher import (
    UserSubClusters,
    extract_user_subclusters,
    retrieve_voyager_bridges,
    score_group_and_fuse_affinities,
)
from .slate_selector import compute_linucb_adjusted_utilities, select_nash_welfare_slate
from .arc_sequencer import sequence_arc_beam_tsp


def assemble_batch(
    jobs: list[ActiveBlendJob],
    capsules_by_user: dict[str, TasteCapsuleV1],
    artifacts: Any,
    utc_date_iso: str,
    config: BlendEngineConfig,
    ranker_artifacts: GbdtRankerArtifacts | None = None,
    clusters_by_user: dict[str, UserSubClusters | None] | None = None,
) -> list[BlendCommitItem]:
    is_ml_regime = getattr(artifacts, "regime", "") in ("HYBRID_ALS_OT", "GRAPH_SVD_OT")
    if clusters_by_user is not None:
        subclusters_cache = dict(clusters_by_user)
    else:
        subclusters_cache = {}
        if is_ml_regime:
            for uid in sorted(capsules_by_user.keys()):
                subclusters_cache[uid] = extract_user_subclusters(
                    capsules_by_user[uid],
                    artifacts,
                    random_seed=config.random_seed,
                )

    commits: list[BlendCommitItem] = []
    for job in sorted(jobs, key=lambda j: j.playlist_id):
        member_capsules: dict[str, TasteCapsuleV1 | None] = {
            m.user_id: capsules_by_user.get(m.user_id) for m in job.members
        }
        if not member_capsules:
            continue

        server_vetoes = set(job.vetoed_track_ids)
        existing_ids: set[str] = set()
        vetoed_artists: set[str] = set()
        for cap in member_capsules.values():
            if cap is None:
                continue
            existing_ids.update(cap.track_catalog.keys())
            vetoed_artists.update(cap.vetoed_artist_ids)

        extra_bridges = []
        if is_ml_regime:
            job_clusters = {uid: subclusters_cache.get(uid) for uid in member_capsules}
            extra_bridges = retrieve_voyager_bridges(
                clusters_by_user=job_clusters,
                artifacts=artifacts,
                existing_ids=existing_ids,
                vetoed_track_ids=server_vetoes,
                vetoed_artist_ids=vetoed_artists,
            )
        else:
            job_clusters = {}

        pool = evaluate_pool(
            capsules_by_user=member_capsules,
            server_vetoed_track_ids=server_vetoes,
            extra_bridge_tracks=extra_bridges,
        )
        if not pool.tracks:
            continue

        group_pct, is_provisional, pairwise = score_group_and_fuse_affinities(
            pool=pool,
            artifacts=artifacts,
            clusters_by_user=job_clusters,
        )

        epoch_seed_u64, epoch_seed_hex = derive_epoch_seed(
            playlist_id=job.playlist_id,
            utc_date_iso=utc_date_iso,
            member_set_hash=job.member_set_hash,
        )

        if getattr(artifacts, "regime", "") == "GRAPH_SVD_OT" and len(pool.active_member_ids) >= 2:
            active_members = [u for u in pool.sorted_member_ids if u in pool.active_member_ids]
            track_by_id = {t.video_id: t for t in pool.tracks}
            ranked_pool = sorted(
                pool.tracks,
                key=lambda t: (
                    -quantize_1e6(
                        max(t.affinity_by_user.values(), default=0.0)
                        + 0.5 * (sum(t.affinity_by_user.values()) / max(1, len(t.affinity_by_user)))
                    ),
                    t.video_id,
                ),
            )
            cand_ids = [t.video_id for t in ranked_pool[:350]]
            catalog = {vid: track_by_id[vid].meta for vid in cand_ids}
            imp_map = {row.track_id: row for row in job.impression_history}
            effective_ranker = ranker_artifacts or GbdtRankerArtifacts(model=None, is_fallback=True)

            s_hat = score_member_candidates(
                member_ids=active_members,
                capsules_by_user=member_capsules,
                candidate_ids=cand_ids,
                catalog=catalog,
                artifacts=artifacts,
                clusters_by_user=job_clusters,
                ranker_artifacts=effective_ranker,
                impression_map=imp_map,
                utc_date_iso=utc_date_iso,
            )
            u_tilde = compute_linucb_adjusted_utilities(
                member_ids=active_members,
                capsules_by_user=member_capsules,
                candidate_ids=cand_ids,
                s_hat=s_hat,
                artifacts=artifacts,
                impression_map=imp_map,
            )
            selected_slate = select_nash_welfare_slate(
                member_ids=active_members,
                candidate_ids=cand_ids,
                catalog=catalog,
                s_hat=s_hat,
                u_tilde=u_tilde,
                clusters_by_user=job_clusters,
                artifacts=artifacts,
                target_size=50,
            )
            arc_ordered = sequence_arc_beam_tsp(selected_slate, artifacts, beam_width=64)
            sequenced = [
                SelectedTrack(
                    track=track_by_id[st.video_id],
                    contributors=list(st.contributors),
                    consensus_score=st.group_utility,
                    selection_rank=idx,
                )
                for idx, st in enumerate(arc_ordered)
            ]
        else:
            sequenced = allocate_and_sequence(
                pool=pool,
                impression_history=job.impression_history,
                utc_date_iso=utc_date_iso,
                epoch_seed_u64=epoch_seed_u64,
            )

        if not sequenced:
            continue

        payload_tracks, overlay = build_overlay_and_tracks(
            pool=pool,
            sequenced=sequenced,
            epoch_seed_hex=epoch_seed_hex,
            group_match_pct=group_pct,
            is_provisional=is_provisional,
            pairwise_scores=pairwise,
            computed_by="batch_b4",
        )

        active_member_set = set(pool.sorted_member_ids)
        assert 1 <= len(payload_tracks) <= 50
        assert overlay.v == 1
        assert all(t.primary_contributor in active_member_set for t in payload_tracks)

        commits.append(
            BlendCommitItem(
                playlist_id=job.playlist_id,
                expected_blend_epoch=job.blend_epoch,
                tracks=payload_tracks,
                overlay_v1=overlay,
                match_pct=group_pct,
            )
        )

    return commits
