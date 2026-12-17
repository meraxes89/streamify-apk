from __future__ import annotations

import unittest
from pathlib import Path

from blend_engine.als_trainer import TrainedAlsArtifacts, compute_lambda_collab
from blend_engine.batch_assembler import assemble_batch
from blend_engine.config import BlendEngineConfig
from blend_engine.models import (
    ActiveBlendJob,
    BlendSessionMember,
    CapsuleAcousticProfile,
    CapsuleArtistAffinity,
    CapsuleDiscoveryTrack,
    CapsuleFamiliarTrack,
    CapsuleGenreAffinity,
    ImpressionHistoryRow,
    TasteCapsuleV1,
    TrackSeedMeta,
)


def _vid(prefix: str, idx: int) -> str:
    return f"{prefix}_{idx}".ljust(11, "0")[:11]


def _make_capsule(prefix: str, artist_prefix: str, shared_count: int = 4) -> TasteCapsuleV1:
    catalog: dict[str, TrackSeedMeta] = {}
    familiar: list[CapsuleFamiliarTrack] = []
    artists: list[CapsuleArtistAffinity] = []

    for i in range(shared_count):
        vid = _vid("S", i)
        aid = f"ART_SHARED_{i}"
        catalog[vid] = TrackSeedMeta(
            t=f"Shared {i}",
            a=f"Shared Artist {i}",
            aid=aid,
            d=210,
            bpm=112 + i,
            en=0.65,
        )
        familiar.append(CapsuleFamiliarTrack(id=vid, norm_score=0.95 - i * 0.02, raw_weight=12.0, fast_share=0.4, liked=True))
        artists.append(CapsuleArtistAffinity(id=aid, name=f"Shared Artist {i}", norm_score=0.9))

    for i in range(32):
        vid = _vid(prefix, i)
        aid = f"{artist_prefix}_{i // 2}"
        catalog[vid] = TrackSeedMeta(
            t=f"{prefix} Track {i}",
            a=f"{prefix} Artist {i // 2}",
            aid=aid,
            d=200 + i,
            bpm=96 + (i % 7) * 4,
            en=0.5 + (i % 4) * 0.1,
        )
        familiar.append(CapsuleFamiliarTrack(id=vid, norm_score=0.9 - i * 0.02, raw_weight=7.0, fast_share=0.2))
        if i % 2 == 0:
            artists.append(CapsuleArtistAffinity(id=aid, name=f"{prefix} Artist {i // 2}", norm_score=0.85 - i * 0.015))

    discovery = []
    for i in range(10):
        vid = _vid(f"D{prefix}", i)
        catalog[vid] = TrackSeedMeta(t=f"Disc {prefix} {i}", a=f"Disc Artist {prefix} {i}", aid=f"ART_D_{prefix}_{i}", d=205)
        discovery.append(CapsuleDiscoveryTrack(id=vid, bridge_score=0.8 - i * 0.03))

    return TasteCapsuleV1(
        v=1,
        source_cursor=20,
        generated_at_ms=1_765_900_000_000,
        trait_vector=[0.5, 0.4, 0.6, 0.3, 0.7, 0.5],
        acoustic_profile=CapsuleAcousticProfile(mean_bpm=112.0, mean_energy=0.62),
        familiar_tracks=familiar,
        discovery_candidates=discovery,
        top_artists=artists,
        top_genres=[CapsuleGenreAffinity(genre="indie", norm_score=0.8), CapsuleGenreAffinity(genre="pop", norm_score=0.6)],
        track_catalog=catalog,
    )


class B4PipelineTest(unittest.TestCase):
    def test_lambda_collab_shrinkage_schedule(self) -> None:
        self.assertEqual(compute_lambda_collab(24), 0.0)
        self.assertGreater(compute_lambda_collab(30), 0.0)
        self.assertLess(compute_lambda_collab(30), 0.10)
        self.assertAlmostEqual(compute_lambda_collab(500), 0.55, places=4)

    def test_small_n_parity_assembly_is_deterministic_and_respects_veto_and_fatigue(self) -> None:
        cap_a = _make_capsule("A", "ART_A")
        cap_b = _make_capsule("B", "ART_B")
        vetoed = _vid("S", 0)
        fatigued = cap_a.familiar_tracks[4].id

        job = ActiveBlendJob(
            playlist_id="pl-b4-1",
            member_set_hash="0123456789abcdef",
            blend_epoch=4,
            members=(
                BlendSessionMember(user_id="user_b", display_name="Bob"),
                BlendSessionMember(user_id="user_a", display_name="Alice"),
            ),
            vetoed_track_ids=(vetoed,),
            impression_history=(
                ImpressionHistoryRow(track_id=fatigued, last_served_date="2026-12-16", serve_streak=3),
            ),
        )
        cfg = BlendEngineConfig(
            db_url="",
            supabase_url="",
            service_role_key="",
            capsule_cache_dir=Path("/tmp/blend-test-cache"),
            dry_run=True,
        )
        artifacts = TrainedAlsArtifacts(
            regime="SMALL_N_B3_PARITY",
            lambda_collab=0.0,
            n_active_users=2,
            n_tracks_df2=4,
            n_edges=90,
            track_id_to_idx={},
            track_vecs_norm=None,
            eligible_track_ids=[],
            eligible_catalog={},
            voyager_index=None,
        )

        commits1 = assemble_batch([job], {"user_a": cap_a, "user_b": cap_b}, artifacts, "2026-12-17", cfg)
        commits2 = assemble_batch([job], {"user_b": cap_b, "user_a": cap_a}, artifacts, "2026-12-17", cfg)

        self.assertEqual(len(commits1), 1)
        c1, c2 = commits1[0], commits2[0]
        self.assertEqual(len(c1.tracks), 50)
        self.assertEqual([t.video_id for t in c1.tracks], [t.video_id for t in c2.tracks])
        self.assertEqual(c1.overlay_v1.computed_by, "batch_b4")
        self.assertEqual(c1.match_pct, c2.match_pct)
        self.assertTrue(all(t.video_id != vetoed for t in c1.tracks))


if __name__ == "__main__":
    unittest.main()
