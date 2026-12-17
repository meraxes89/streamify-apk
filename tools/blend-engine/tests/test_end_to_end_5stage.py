from __future__ import annotations

import unittest
from pathlib import Path

from blend_engine.batch_assembler import assemble_batch
from blend_engine.config import BlendEngineConfig
from blend_engine.gbdt_ranker import train_self_supervised_ranker
from blend_engine.graph_svd import build_graph_bundle_tar_zst, train_graph_svd_and_voyager
from blend_engine.models import ActiveBlendJob, BlendSessionMember, ImpressionHistoryRow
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
            ),
        )

        c1 = assemble_batch([job], capsules, artifacts, "2026-12-18", cfg, ranker_artifacts=ranker)
        c2 = assemble_batch([job], capsules, artifacts, "2026-12-18", cfg, ranker_artifacts=ranker)
        self.assertEqual(len(c1), 1)
        self.assertEqual(len(c2), 1)

        item1, item2 = c1[0], c2[0]
        self.assertEqual([t.video_id for t in item1.tracks], [t.video_id for t in item2.tracks])
        self.assertEqual(item1.match_pct, item2.match_pct)
        self.assertEqual(item1.overlay_v1.v, 1)
        self.assertTrue(all(t.video_id != vetoed for t in item1.tracks))
        self.assertTrue(all(t.title.strip() and t.duration_sec > 0 for t in item1.tracks))

        # Verify compressed bundle fits well within 50 MiB limit
        bundle_path = Path("/tmp/test_model_bundle_v1.tar.zst")
        bundle_bytes = build_graph_bundle_tar_zst(artifacts, "2026-12-18", 1, bundle_path)
        self.assertLess(len(bundle_bytes), 15 * 1024 * 1024)


if __name__ == "__main__":
    unittest.main()
