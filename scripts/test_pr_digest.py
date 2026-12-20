#!/usr/bin/env python3
"""Unit tests for scripts/pr_digest.py."""

import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import pr_digest as pd


SAMPLE_SYSTEMS_MD = """# Systems

| ID | Subsystem | Tier | Status | Owns | Primary sources | Spec | Decisions |
|---|---|---|---|---|---|---|---|
| S06 | Playback engine | client | active | Playback | `core/media/media3/`, `core/data/.../mediaservice/` | — | — |
| S15 | Jam & mesh | feature | removed | Old jam | `core/service/listenTogether/` | — | — |
| S17 | Ingestion & importers | feature | active | Imports | `core/service/{spotify,lastfm}/` | — | — |
| S23 | CI, release & docs | engineering | active | CI | `.github/workflows/`, `scripts/` | — | — |
"""


class PrDigestTest(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.systems_md = Path(self._tmp.name) / "SYSTEMS.md"
        self.systems_md.write_text(SAMPLE_SYSTEMS_MD, encoding="utf-8")
        self.subsystems = pd.load_subsystems(self.systems_md)

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def test_expand_braces(self) -> None:
        self.assertEqual(
            pd.expand_braces("core/service/{spotify,lastfm}/"),
            ["core/service/spotify/", "core/service/lastfm/"],
        )

    def test_load_and_map_subsystems_handles_ellipsis_and_braces(self) -> None:
        files = [
            "core/data/src/commonMain/mediaservice/Handler.kt",
            "core/service/lastfm/LastFmClient.kt",
            ".github/workflows/ci.yml",
        ]
        matched = [s.sid for s in pd.map_files_to_subsystems(files, self.subsystems)]
        self.assertEqual(matched, ["S06", "S17", "S23"])

    def test_size_bucket_boundaries(self) -> None:
        self.assertEqual(pd.size_bucket(10, 10), "XS")
        self.assertEqual(pd.size_bucket(100, 50), "S")
        self.assertEqual(pd.size_bucket(200, 100), "M")
        self.assertEqual(pd.size_bucket(500, 100), "L")
        self.assertEqual(pd.size_bucket(900, 200), "XL")

    def test_collect_notes_skips_removed_subsystems_and_allows_integration_base(self) -> None:
        files = ["core/service/listenTogether/Room.kt", "CHANGELOG.md"]
        matched = pd.map_files_to_subsystems(files, self.subsystems)
        notes = pd.collect_notes(
            files,
            matched,
            base_ref="integration/next",
            title="fix: room cleanup",
        )
        self.assertFalse(any("Base branch" in n for n in notes))
        self.assertFalse(any("S15" in n for n in notes))
        self.assertTrue(any("no test file" in n for n in notes))

    def test_collect_notes_flags_nav_deps_and_docs(self) -> None:
        files = [
            "composeApp/src/commonMain/kotlin/AppNavigationGraph.kt",
            "gradle/libs.versions.toml",
            "core/media/media3/Player.kt",
        ]
        matched = pd.map_files_to_subsystems(files, self.subsystems)
        notes = pd.collect_notes(files, matched, base_ref="release/1.x", title="feat: nav")
        self.assertTrue(any("Base branch" in n for n in notes))
        self.assertTrue(any("S06" in n for n in notes))
        self.assertTrue(any("Tier1Destinations" in n for n in notes))
        self.assertTrue(any("Dependency manifest" in n for n in notes))
        self.assertTrue(any("CHANGELOG.md" in n for n in notes))

    def test_render_digest_contains_marker_and_no_failures_note(self) -> None:
        md = pd.render_digest(
            files=["docs/systems/S23-ci-release-and-docs.md"],
            added=4,
            deleted=1,
            subsystems=[],
            notes=[],
        )
        self.assertTrue(md.startswith(pd.MARKER))
        self.assertIn("`XS` (+4 / -1 across 1 files)", md)
        self.assertIn("No checklist reminders", md)

    def test_loads_real_repo_systems_md(self) -> None:
        real_systems = pd.load_subsystems(pd.REPO / "docs" / "SYSTEMS.md")
        sids = {s.sid for s in real_systems}
        self.assertIn("S01", sids)
        self.assertIn("S23", sids)
        self.assertIn("S29", sids)


if __name__ == "__main__":
    unittest.main()
