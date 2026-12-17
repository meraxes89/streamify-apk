from __future__ import annotations

from .als_trainer import TrainedAlsArtifacts
from .b3_parity import allocate_and_sequence, build_overlay_and_tracks, evaluate_pool
from .config import BlendEngineConfig
from .crypto_seed import derive_epoch_seed
from .models import ActiveBlendJob, BlendCommitItem, TasteCapsuleV1
from .ot_matcher import (
    UserSubClusters,
    extract_user_subclusters,
    retrieve_voyager_bridges,
    score_group_and_fuse_affinities,
)


def assemble_batch(
    jobs: list[ActiveBlendJob],
    capsules_by_user: dict[str, TasteCapsuleV1],
    artifacts: TrainedAlsArtifacts,
    utc_date_iso: str,
    config: BlendEngineConfig,
) -> list[BlendCommitItem]:
    subclusters_cache: dict[str, UserSubClusters | None] = {}
    if artifacts.regime == "HYBRID_ALS_OT":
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
        if artifacts.regime == "HYBRID_ALS_OT":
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
