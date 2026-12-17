from __future__ import annotations

import tempfile
import unittest
from pathlib import Path

from blend_engine.batch_assembler import assemble_batch
from blend_engine.config import BlendEngineConfig
from blend_engine.gbdt_ranker import train_self_supervised_ranker
from blend_engine.graph_svd import build_graph_bundle_tar_zst, train_graph_svd_and_voyager
from blend_engine.models import ActiveBlendJob, BlendSessionMember, ImpressionHistoryRow, TrackSeedMeta
from blend_engine.ot_matcher import extract_user_subclusters
from test_stage1_stage2_graph_ot import _make_rich_capsule, _vid


class EndToEnd5StageTest(unittest.TestCase):
    def test_end_to_end_5stage_assembly_determinism_and_bundle_budget(self) -> None:
        cfg = BlendEngineConfig(db_url="", supabase_url="", service_role_key="", capsule_cache_dir=Path("/tmp"))
        vetoed = _vid("V", 99)
        cap_a = _make_rich_capsule("A", "ART_A", veto_vid=vetoed)
        cap_b = _make_rich_capsule("B", "ART_B")
        cap_c = _make_rich_capsule("C", "ART_C")
        capsules = {"user_a": cap_a, "user_b": cap_b, "user_c": cap_c}

        artifacts = train_graph_svd_and_voyager(capsules, cfg)
        clusters = {uid: extract_user_subclusters(cap, artifacts, cfg.random_seed) for uid, cap in capsules.items()}
        ranker = train_self_supervised_ranker(capsules, artifacts, clusters, "2026-12-18", cfg)

        job = ActiveBlendJob(
            playlist_id="pl-5stage-1",
            member_set_hash="abcdef0123456789",
            blend_epoch=7,
            members=(
                BlendSessionMember(user_id="user_c", display_name="Charlie"),
                BlendSessionMember(user_id="user_a", display_name="Alice"),
                BlendSessionMember(user_id="user_b", display_name="Bob"),
            ),
            vetoed_track_ids=(vetoed,),
            impression_history=(
                ImpressionHistoryRow(track_id=_vid("A", 1), last_served_date="2026-12-17", serve_streak=4),
                ImpressionHistoryRow(track_id=_vid("A", 2), last_served_date="invalid-date", serve_streak=1),
            ),
        )

        c1 = assemble_batch([job], capsules, artifacts, "2026-12-18", cfg, ranker_artifacts=ranker, clusters_by_user=clusters)
        c2 = assemble_batch([job], capsules, artifacts, "2026-12-18", cfg, ranker_artifacts=ranker, clusters_by_user=clusters)
        self.assertEqual(len(c1), 1)
        self.assertEqual(len(c2), 1)

        item1, item2 = c1[0], c2[0]
        self.assertEqual([t.video_id for t in item1.tracks], [t.video_id for t in item2.tracks])
        self.assertEqual(item1.match_pct, item2.match_pct)
        self.assertEqual(item1.overlay_v1.v, 1)
        self.assertTrue(all(t.video_id != vetoed for t in item1.tracks))
        self.assertTrue(all(t.title.strip() and t.duration_sec > 0 for t in item1.tracks))

        with tempfile.TemporaryDirectory() as tmp_dir:
            bundle_path = Path(tmp_dir) / "model_bundle_v1.tar.zst"
            bundle_bytes = build_graph_bundle_tar_zst(artifacts, "2026-12-18", 1, bundle_path)
            self.assertLess(len(bundle_bytes), 15 * 1024 * 1024)

    def test_large_graph_svds_and_lightgbm_ranker_with_invalid_catalog_guard(self) -> None:
        cfg = BlendEngineConfig(db_url="", supabase_url="", service_role_key="", capsule_cache_dir=Path("/tmp"))
        # N = 12 users -> n_nodes > 128 (exercises svds) and N >= 10 (exercises LGBMRanker)
        capsules = {}
        for i in range(12):
            veto_vid = _vid(f"V{i}", 90)
            cap = _make_rich_capsule(f"U{i:02d}", f"ART_{i:02d}", veto_vid=veto_vid)
            # Inject an unfiltered d=0 track into track_catalog to verify no KeyError in GBDT training
            bad_vid = _vid(f"Z{i}", 0)
            cap.track_catalog[bad_vid] = TrackSeedMeta(t="", a="Bad", aid=f"ART_{i:02d}", d=0)
            capsules[f"user_{i:02d}"] = cap

        artifacts = train_graph_svd_and_voyager(capsules, cfg)
        self.assertEqual(artifacts.dim, 64)
        clusters = {uid: extract_user_subclusters(cap, artifacts, cfg.random_seed) for uid, cap in capsules.items()}
        ranker = train_self_supervised_ranker(capsules, artifacts, clusters, "2026-12-18", cfg)
        self.assertFalse(ranker.is_fallback)
        self.assertIsNotNone(ranker.dump_model_bytes())

        job = ActiveBlendJob(
            playlist_id="pl-5stage-lgb",
            member_set_hash="fedcba9876543210",
            blend_epoch=1,
            members=(
                BlendSessionMember(user_id="user_00", display_name="U0"),
                BlendSessionMember(user_id="user_01", display_name="U1"),
                BlendSessionMember(user_id="user_02", display_name="U2"),
            ),
        )
        commits = assemble_batch(
            [job],
            capsules,
            artifacts,
            "2026-12-18",
            cfg,
            ranker_artifacts=ranker,
            clusters_by_user=clusters,
        )
        self.assertEqual(len(commits), 1)
        self.assertGreater(len(commits[0].tracks), 0)


if __name__ == "__main__":
    unittest.main()
