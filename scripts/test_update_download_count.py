#!/usr/bin/env python3
"""Unit tests for scripts/update_download_count.py."""

import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import update_download_count as dc


def asset(name, count):
    return {"name": name, "download_count": count}


RELEASES = [
    {
        "tag_name": "v2.0.0",
        "assets": [
            asset("Streamify-v2.0.0.apk", 129),
            asset("Streamify-vivo-v2.0.0.APK", 15),
            asset("Streamify-2.0.0.msi", 3),
            asset("Streamify-2.0.0.dmg", 1),
            asset("streamify_2.0.0_amd64.deb", 3),
            asset("streamify-2.0.0-1.x86_64.rpm", 4),
            asset("Streamify.AppImage", 2),
            asset("Streamify-Setup.exe", 5),
            asset("Streamify-main-web-wasm.zip", 3),
            asset("version.json", 766),
            asset("SHA256SUMS", 1),
            asset("changelog.json", 9),
            asset("legacy-archive.zip", 2),
            asset("streamify-server-rs-linux-x86_64", 1),
        ],
    }
]


class UpdateDownloadCountTest(unittest.TestCase):
    def test_is_installable_suffix_matrix(self) -> None:
        for name in (
            "a.apk",
            "a.APK",
            "a.msi",
            "a.dmg",
            "a.deb",
            "a.rpm",
            "a.AppImage",
            "a.exe",
            "Streamify-main-web-wasm.zip",
        ):
            self.assertTrue(dc.is_installable(name), name)
        for name in (
            "version.json",
            "SHA256SUMS",
            "changelog.json",
            "legacy-archive.zip",
            "streamify-server-rs-linux-x86_64",
            "notes.txt",
            "apk",
        ):
            self.assertFalse(dc.is_installable(name), name)

    def test_count_installables_excludes_non_installables(self) -> None:
        self.assertEqual(dc.count_installables(RELEASES), 129 + 15 + 3 + 1 + 3 + 4 + 2 + 5 + 3)

    def test_parse_releases_single_and_paginated(self) -> None:
        single = json.dumps(RELEASES)
        paginated = json.dumps(RELEASES[:1]) + json.dumps([{"assets": [asset("x.apk", 7)]}])
        self.assertEqual(dc.count_installables(dc.parse_releases(single)), 165)
        self.assertEqual(dc.count_installables(dc.parse_releases(paginated)), 172)

    def test_parse_releases_empty_payload_is_error(self) -> None:
        with self.assertRaises(ValueError):
            dc.parse_releases("")
        with self.assertRaises(ValueError):
            dc.parse_releases("   \n")

    def test_badge_payload_formatting(self) -> None:
        self.assertEqual(
            dc.badge_payload(1234567),
            {
                "schemaVersion": 1,
                "label": "Downloads",
                "labelColor": "212123",
                "message": "1,234,567",
                "color": "0568FD",
            },
        )

    def test_write_badge_creates_parent_and_file(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / ".github" / "badges" / "downloads.json"
            dc.write_badge(out, 707)
            loaded = json.loads(out.read_text(encoding="utf-8"))
            self.assertEqual(loaded["message"], "707")
            self.assertTrue(out.read_text(encoding="utf-8").endswith("\n"))


if __name__ == "__main__":
    unittest.main()
