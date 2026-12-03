#!/usr/bin/env python3
"""Unit tests for scripts/generate_release_notes.py."""

import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import generate_release_notes as grn


class GenerateReleaseNotesTest(unittest.TestCase):
    def test_classify_pr_uses_labels_and_conventional_prefixes(self) -> None:
        self.assertEqual(grn.classify_pr({"title": "feat(S16): add search intent", "labels": []}), "new")
        self.assertEqual(grn.classify_pr({"title": "fix(S20): explicit intent", "labels": []}), "fixed")
        self.assertEqual(grn.classify_pr({"title": "perf: speed up sync", "labels": []}), "improved")
        self.assertEqual(grn.classify_pr({"title": "Update stuff", "labels": ["bug"]}), "fixed")
        self.assertIsNone(grn.classify_pr({"title": "chore(release): prepare 1.0.7", "labels": []}))

    def test_format_pr_bullet_formats_scope_and_release_note_override(self) -> None:
        repo = "meraxes89/streamify-apk"
        bullet = grn.format_pr_bullet(
            {"number": 428, "title": "feat(S16): Search Intent & Discovery (#428)", "body": ""},
            repo,
        )
        self.assertEqual(
            bullet,
            "- **S16**: Search Intent & Discovery ([#428](https://github.com/meraxes89/streamify-apk/pull/428))",
        )

        override = grn.format_pr_bullet(
            {
                "number": 430,
                "title": "fix: internal refactor",
                "body": "Some details\nRelease note: **Notifications**: Evaluate diagnostics against live state.",
            },
            repo,
        )
        self.assertEqual(
            override,
            "- **Notifications**: Evaluate diagnostics against live state. ([#430](https://github.com/meraxes89/streamify-apk/pull/430))",
        )

    def test_render_pr_sections_and_cli_with_prs_json(self) -> None:
        prs = [
            {
                "number": 428,
                "title": "feat(S16): Search Intent & Discovery",
                "body": "",
                "user": "meraxes89",
                "labels": [],
                "html_url": "https://github.com/meraxes89/streamify-apk/pull/428",
            },
            {
                "number": 430,
                "title": "fix(S20): Live diagnostics dry-run",
                "body": "",
                "user": "meraxes89",
                "labels": [],
                "html_url": "https://github.com/meraxes89/streamify-apk/pull/430",
            },
        ]
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            prs_path = tmp_path / "prs.json"
            prs_path.write_text(json.dumps(prs), encoding="utf-8")
            release_dir = tmp_path / "release"
            release_dir.mkdir()
            (release_dir / "Streamify-v1.0.7-androidApp-arm64-v8a-release.apk").write_bytes(b"apk")
            out_path = tmp_path / "release_body.md"

            res = subprocess.run(
                [
                    sys.executable,
                    str(Path(__file__).resolve().parent / "generate_release_notes.py"),
                    "--tag",
                    "v1.0.7",
                    "--prev-tag",
                    "v1.0.6",
                    "--release-dir",
                    str(release_dir),
                    "--prs-json",
                    str(prs_path),
                    "--output",
                    str(out_path),
                ],
                capture_output=True,
                text=True,
                check=True,
            )
            self.assertIn("Generated release notes", res.stdout)
            text = out_path.read_text(encoding="utf-8")
            self.assertIn("## New\n- **S16**: Search Intent & Discovery ([#428]", text)
            self.assertIn("## Fixed\n- **S20**: Live diagnostics dry-run ([#430]", text)
            self.assertIn("## What's Changed", text)
            self.assertIn("**Full Changelog**: https://github.com/meraxes89/streamify-apk/compare/v1.0.6...v1.0.7", text)
            self.assertLess(text.index("## New"), text.index("## Downloads by Platform"))

    def test_android_downloads_table_supports_two_universal_apks(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            release_dir = Path(tmp)
            (release_dir / "Streamify-v1.0.7.apk").write_bytes(b"apk")
            (release_dir / "Streamify-vivo-v1.0.7.apk").write_bytes(b"apk")

            lines = grn.render_downloads_sections(
                release_dir,
                "release_body.md",
                "https://github.com/meraxes89/streamify-apk/releases/download/v1.0.7",
            )
            body = "\n".join(lines)
            self.assertIn(
                "| [Streamify-v1.0.7.apk](https://github.com/meraxes89/streamify-apk/releases/download/v1.0.7/Streamify-v1.0.7.apk) | Universal | Recommended for most modern devices (Android 8.0+) |",
                body,
            )
            self.assertIn(
                "| [Streamify-vivo-v1.0.7.apk](https://github.com/meraxes89/streamify-apk/releases/download/v1.0.7/Streamify-vivo-v1.0.7.apk) | Universal | Vivo App Store edition (Android 8.0+) |",
                body,
            )


if __name__ == "__main__":
    unittest.main()
