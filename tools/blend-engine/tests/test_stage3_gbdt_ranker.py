from __future__ import annotations

import unittest
from pathlib import Path

from blend_engine.config import BlendEngineConfig
from blend_engine.gbdt_ranker import (
    FEATURE_NAMES,
    score_member_candidates,
    train_self_supervised_ranker,
)
from blend_engine.graph_svd import train_graph_svd_and_voyager
from blend_engine.models import ImpressionHistoryRow
from blend_engine.ot_matcher import extract_user_subclusters
from test_stage1_stage2_graph_ot import _make_rich_capsule, _vid


class Stage3GbdtRankerTest(unittest.TestCase):
    def test_feature_count_and_small_n_fallback_scoring(self) -> None:
        self.assertEqual(len(FEATURE_NAMES), 22)
        cfg = BlendEngineConfig(db_url="", supabase_url="", service_role_key="", capsule_cache_dir=Path("/tmp"))
        cap_a = _make_rich_capsule("A", "ART_A")
        cap_b = _make_rich_capsule("B", "ART_B")
        capsules = {"user_a": cap_a, "user_b": cap_b}

        artifacts = train_graph_svd_and_voyager(capsules, cfg)
        clusters = {
            "user_a": extract_user_subclusters(cap_a, artifacts, cfg.random_seed),
            "user_b": extract_user_subclusters(cap_b, artifacts, cfg.random_seed),
        }
        ranker = train_self_supervised_ranker(capsules, artifacts, clusters, "2026-12-18", cfg)
        self.assertTrue(ranker.is_fallback)

        cands = sorted(artifacts.eligible_catalog.keys())[:20]
        imp = {cands[0]: ImpressionHistoryRow(track_id=cands[0], last_served_date="2026-12-17", serve_streak=3)}
        scores1 = score_member_candidates(
            member_ids=["user_a", "user_b"],
            capsules_by_user=capsules,
            candidate_ids=cands,
            catalog=artifacts.eligible_catalog,
            artifacts=artifacts,
            clusters_by_user=clusters,
            ranker_artifacts=ranker,
            impression_map=imp,
            utc_date_iso="2026-12-18",
        )
        scores2 = score_member_candidates(
            member_ids=["user_a", "user_b"],
            capsules_by_user=capsules,
            candidate_ids=cands,
            catalog=artifacts.eligible_catalog,
            artifacts=artifacts,
            clusters_by_user=clusters,
            ranker_artifacts=ranker,
            impression_map=imp,
            utc_date_iso="2026-12-18",
        )
        self.assertEqual(scores1.shape, (2, len(cands)))
        self.assertTrue((scores1 == scores2).all())
        self.assertTrue((scores1 > 0.0).all() and (scores1 < 1.0).all())


if __name__ == "__main__":
    unittest.main()
