from __future__ import annotations

import unittest

from blend_engine.config import BlendEngineConfig
from blend_engine.graph_svd import compute_continuous_lambda_collab, train_graph_svd_and_voyager
from blend_engine.models import (
    CapsuleAcousticProfile,
    CapsuleArtistAffinity,
    CapsuleCoPlayEdge,
    CapsuleDiscoveryTrack,
    CapsuleFamiliarTrack,
    CapsuleGenreAffinity,
    TasteCapsuleV1,
    TrackSeedMeta,
)
from blend_engine.ot_matcher import extract_user_subclusters, retrieve_voyager_bridges


def _vid(prefix: str, idx: int) -> str:
    return f"{prefix}_{idx}".ljust(11, "0")[:11]


def _make_rich_capsule(prefix: str, artist_prefix: str, veto_vid: str | None = None) -> TasteCapsuleV1:
    catalog: dict[str, TrackSeedMeta] = {}
    familiar: list[CapsuleFamiliarTrack] = []
    artists: list[CapsuleArtistAffinity] = []
    co_play: list[CapsuleCoPlayEdge] = []

    for i in range(18):
        vid = _vid(prefix, i)
        aid = f"{artist_prefix}_{i // 3}"
        catalog[vid] = TrackSeedMeta(
            t=f"{prefix} Track {i}",
            a=f"{prefix} Artist {i // 3}",
            aid=aid,
            d=195 + i,
            bpm=100 + (i % 5) * 8,
            en=0.45 + (i % 4) * 0.12,
        )
        familiar.append(
            CapsuleFamiliarTrack(
                id=vid,
                norm_score=0.92 - i * 0.03,
                raw_weight=10.0 - i * 0.3,
                fast_share=0.5 if i < 4 else 0.15,
                liked=(i < 3),
            )
        )
        if i % 3 == 0:
            artists.append(CapsuleArtistAffinity(id=aid, name=f"{prefix} Artist {i // 3}", norm_score=0.85, is_anchor=(i == 0)))
        if i > 0:
            co_play.append(CapsuleCoPlayEdge(a=_vid(prefix, i - 1), b=vid, w=3.0 + (i % 3)))

    disc = []
    for i in range(4):
        dvid = _vid(f"D{prefix}", i)
        catalog[dvid] = TrackSeedMeta(t=f"Bridge {prefix} {i}", a="Shared Indie", aid="ART_BRIDGE", d=210, bpm=116, en=0.65)
        disc.append(CapsuleDiscoveryTrack(id=dvid, bridge_score=0.85 - i * 0.05, seed_id=_vid(prefix, i)))

    vetoes = [veto_vid] if veto_vid else []
    if veto_vid and veto_vid not in catalog:
        catalog[veto_vid] = TrackSeedMeta(t="Vetoed Song", a="Bad Artist", aid="ART_BAD", d=200, bpm=140, en=0.95)

    return TasteCapsuleV1(
        v=1,
        source_cursor=30,
        generated_at_ms=1_765_900_000_000,
        trait_vector=[0.6, 0.5, 0.7, 0.4, 0.6, 0.5],
        acoustic_profile=CapsuleAcousticProfile(mean_bpm=114.0, std_bpm=10.0, mean_energy=0.64),
        familiar_tracks=familiar,
        discovery_candidates=disc,
        top_artists=artists,
        top_genres=[CapsuleGenreAffinity(genre="indie", norm_score=0.9)],
        co_play_edges=co_play,
        vetoed_video_ids=vetoes,
        track_catalog=catalog,
    )


class Stage1Stage2GraphOtTest(unittest.TestCase):
    def test_continuous_lambda_eliminates_n25_cliff(self) -> None:
        self.assertEqual(compute_continuous_lambda_collab(1), 0.0)
        self.assertGreater(compute_continuous_lambda_collab(2), 0.25)
        self.assertGreater(compute_continuous_lambda_collab(500), 0.75)

    def test_graph_svd_works_at_n2_and_is_deterministic(self) -> None:
        from pathlib import Path

        cfg = BlendEngineConfig(db_url="", supabase_url="", service_role_key="", capsule_cache_dir=Path("/tmp"))
        veto_target = _vid("V", 99)
        cap_a = _make_rich_capsule("A", "ART_A", veto_vid=veto_target)
        cap_b = _make_rich_capsule("B", "ART_B")

        art1 = train_graph_svd_and_voyager({"user_b": cap_b, "user_a": cap_a}, cfg)
        art2 = train_graph_svd_and_voyager({"user_a": cap_a, "user_b": cap_b}, cfg)

        self.assertEqual(art1.regime, "GRAPH_SVD_OT")
        self.assertEqual(art1.eligible_track_ids, art2.eligible_track_ids)
        self.assertIsNotNone(art1.user_vecs_norm)
        self.assertIsNotNone(art1.track_vecs_norm)
        self.assertTrue((art1.track_vecs_norm == art2.track_vecs_norm).all())

        # Sub-taste GMM/KMeans & OT barycenter retrieval
        cl_a = extract_user_subclusters(cap_a, art1, random_seed=cfg.random_seed)
        cl_b = extract_user_subclusters(cap_b, art1, random_seed=cfg.random_seed)
        self.assertIsNotNone(cl_a)
        self.assertIsNotNone(cl_b)

        bridges = retrieve_voyager_bridges(
            clusters_by_user={"user_a": cl_a, "user_b": cl_b},
            artifacts=art1,
            existing_ids=set(),
            vetoed_track_ids={veto_target},
            vetoed_artist_ids=set(),
        )
        self.assertTrue(all(vid != veto_target for vid, *_ in bridges))


if __name__ == "__main__":
    unittest.main()
