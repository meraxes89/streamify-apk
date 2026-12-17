from __future__ import annotations

import unittest
from pathlib import Path

from blend_engine.arc_sequencer import sequence_arc_beam_tsp, target_energy_curve
from blend_engine.config import BlendEngineConfig
from blend_engine.gbdt_ranker import score_member_candidates, train_self_supervised_ranker
from blend_engine.graph_svd import train_graph_svd_and_voyager
from blend_engine.ot_matcher import extract_user_subclusters
from blend_engine.slate_selector import compute_linucb_adjusted_utilities, select_nash_welfare_slate
from test_stage1_stage2_graph_ot import _make_rich_capsule


class Stage4Stage5SlateArcTest(unittest.TestCase):
    def test_nash_slate_and_beam_arc_are_deterministic_and_bounded(self) -> None:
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
        cands = sorted(artifacts.eligible_catalog.keys())
        members = ["user_a", "user_b"]

        s_hat = score_member_candidates(
            member_ids=members,
            capsules_by_user=capsules,
            candidate_ids=cands,
            catalog=artifacts.eligible_catalog,
            artifacts=artifacts,
            clusters_by_user=clusters,
            ranker_artifacts=ranker,
            impression_map={},
            utc_date_iso="2026-12-18",
        )
        u_tilde = compute_linucb_adjusted_utilities(
            member_ids=members,
            capsules_by_user=capsules,
            candidate_ids=cands,
            s_hat=s_hat,
            artifacts=artifacts,
            impression_map={},
        )
        selected = select_nash_welfare_slate(
            member_ids=members,
            candidate_ids=cands,
            catalog=artifacts.eligible_catalog,
            s_hat=s_hat,
            u_tilde=u_tilde,
            clusters_by_user=clusters,
            artifacts=artifacts,
            target_size=30,
            max_per_artist=2,
        )
        self.assertGreater(len(selected), 0)
        self.assertLessEqual(len(selected), 30)

        # Max 2 tracks per artist guardrail
        artist_counts: dict[str, int] = {}
        for t in selected:
            key = (t.meta.aid or t.meta.a).strip().lower()
            artist_counts[key] = artist_counts.get(key, 0) + 1
            self.assertIn(t.primary_contributor, members)
        self.assertTrue(all(c <= 2 for c in artist_counts.values()))

        # Energy curve continuity & shape
        self.assertAlmostEqual(target_energy_curve(0, 50), 0.65, places=2)
        self.assertAlmostEqual(target_energy_curve(5, 50), 0.65, places=1)
        self.assertAlmostEqual(target_energy_curve(30, 50), 0.85, places=2)
        self.assertLess(target_energy_curve(49, 50), target_energy_curve(30, 50))

        arc1 = sequence_arc_beam_tsp(selected, artifacts, beam_width=64)
        arc2 = sequence_arc_beam_tsp(selected, artifacts, beam_width=64)
        self.assertEqual([t.video_id for t in arc1], [t.video_id for t in arc2])
        self.assertEqual(len(arc1), len(selected))


if __name__ == "__main__":
    unittest.main()
