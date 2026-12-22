#!/usr/bin/env python3
"""Recount installable release downloads into the shields endpoint badge.

Reads GitHub releases JSON from stdin (a single array, or the concatenated
per-page arrays emitted by ``gh api --paginate``), sums ``download_count``
over installable assets only, and writes ``.github/badges/downloads.json``.

Installable means a user-facing installer/build artifact: ``.apk``, ``.msi``,
``.dmg``, ``.deb``, ``.rpm``, ``.AppImage``, ``.exe``, or the wasm shell
``*-web-wasm.zip``. Everything else is excluded -- notably ``version.json``
(fetched by in-app update checks, not downloads), ``SHA256SUMS``,
``changelog.json``, generic ``*.zip`` archives, and extensionless server
binaries.

Empty stdin is an error, never a zero badge: a failed API call must fail
the workflow instead of publishing ``0``.
"""

import json
import sys
from pathlib import Path

INSTALLABLE_SUFFIXES = (".apk", ".msi", ".dmg", ".deb", ".rpm", ".appimage", ".exe")
WASM_SUFFIX = "-web-wasm.zip"
DEFAULT_OUT = Path(".github/badges/downloads.json")


def is_installable(name: str) -> bool:
    lower = name.lower()
    return lower.endswith(INSTALLABLE_SUFFIXES) or lower.endswith(WASM_SUFFIX)


def parse_releases(text: str) -> list:
    """Parse one JSON array, or several concatenated arrays (``--paginate``)."""
    decoder = json.JSONDecoder()
    releases: list = []
    seen_payload = False
    idx = 0
    while idx < len(text):
        while idx < len(text) and text[idx].isspace():
            idx += 1
        if idx >= len(text):
            break
        obj, idx = decoder.raw_decode(text, idx)
        seen_payload = True
        if isinstance(obj, list):
            releases.extend(obj)
        elif isinstance(obj, dict):
            releases.append(obj)
        else:
            raise ValueError(f"unexpected releases payload: {type(obj).__name__}")
    if not seen_payload:
        raise ValueError("empty releases payload")
    return releases


def count_installables(releases: list) -> int:
    total = 0
    for release in releases:
        for asset in release.get("assets") or []:
            if is_installable(asset.get("name") or ""):
                total += int(asset.get("download_count") or 0)
    return total


def badge_payload(total: int) -> dict:
    return {
        "schemaVersion": 1,
        "label": "Downloads",
        "labelColor": "212123",
        "message": f"{total:,}",
        "color": "0568FD",
    }


def write_badge(path: Path, total: int) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(badge_payload(total), indent=2) + "\n", encoding="utf-8")


def main(argv: list | None = None) -> int:
    args = sys.argv[1:] if argv is None else argv
    out = Path(args[0]) if args else DEFAULT_OUT
    try:
        releases = parse_releases(sys.stdin.read())
    except ValueError as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 1
    total = count_installables(releases)
    write_badge(out, total)
    print(f"Installable downloads: {total:,}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
