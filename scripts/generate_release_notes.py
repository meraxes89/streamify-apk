#!/usr/bin/env python3
"""generate_release_notes.py — Assembles SimpMusic-style release notes for Streamify tags.

Generates concise single-line `## New`, `## Improved`, and `## Fixed` entries with direct PR
links from merged pull requests between the previous tag and the current tag, appends
`## What's Changed` and `**Full Changelog**`, and includes the platform download tables
and SHA-256 verification link. Falls back to CHANGELOG.md when PR metadata is unavailable.
"""

import argparse
import json
import os
import re
import subprocess
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any


_PR_NUM_RE = re.compile(r"(?:Merge pull request #(\d+)\b|\(#(\d+)\)\s*$)")
_RELEASE_NOTE_LINE_RE = re.compile(r"(?im)^release\s*note\s*:\s*(.+)$")
_CONVENTIONAL_PREFIX_RE = re.compile(
    r"^(feat|fix|perf|refactor|ui|docs|chore|build|ci|test|style)"
    r"(?:\(([^)]+)\))?!?:\s*(.+)$",
    re.IGNORECASE,
)


def _run_git(args: list[str]) -> str:
    try:
        res = subprocess.run(
            ["git", *args],
            capture_output=True,
            text=True,
            check=False,
        )
        return res.stdout.strip() if res.returncode == 0 else ""
    except OSError:
        return ""


def find_previous_tag(tag: str) -> str:
    """Return the most recent reachable tag before `tag` (excluding rolling/draft tags)."""
    prev = _run_git(["describe", "--tags", "--abbrev=0", f"{tag}^"])
    if prev and prev not in {tag, "nightly", "main"}:
        return prev

    raw_tags = _run_git(["tag", "--sort=-creatordate"])
    for candidate in raw_tags.splitlines():
        candidate = candidate.strip()
        if candidate and candidate not in {tag, "nightly", "main"}:
            return candidate
    return ""


def extract_pr_numbers(prev_tag: str, tag: str) -> list[int]:
    """Collect unique merged PR numbers in `prev_tag..tag` in commit order."""
    rev_range = f"{prev_tag}..{tag}" if prev_tag else tag
    subjects = _run_git(["log", rev_range, "--first-parent", "--format=%s"])
    if not subjects and prev_tag:
        subjects = _run_git(["log", f"{prev_tag}..HEAD", "--first-parent", "--format=%s"])
    seen: set[int] = set()
    ordered: list[int] = []
    for line in subjects.splitlines():
        m = _PR_NUM_RE.search(line.strip())
        if not m:
            continue
        num = int(m.group(1) or m.group(2))
        if num not in seen:
            seen.add(num)
            ordered.append(num)
    return ordered


def _github_get_json(url: str, token: str | None) -> Any:
    headers = {
        "Accept": "application/vnd.github+json",
        "User-Agent": "streamify-release-notes",
    }
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(req, timeout=15) as resp:
        return json.loads(resp.read().decode("utf-8"))


def fetch_pr_metadata(repo: str, pr_numbers: list[int], token: str | None) -> list[dict[str, Any]]:
    """Fetch PR metadata from GitHub REST API for each PR number."""
    prs: list[dict[str, Any]] = []
    for num in pr_numbers:
        url = f"https://api.github.com/repos/{repo}/pulls/{num}"
        try:
            data = _github_get_json(url, token)
            prs.append(
                {
                    "number": data.get("number", num),
                    "title": (data.get("title") or "").strip(),
                    "body": data.get("body") or "",
                    "user": ((data.get("user") or {}).get("login") or "").strip(),
                    "labels": [
                        (lbl.get("name") or "").lower()
                        for lbl in (data.get("labels") or [])
                    ],
                    "html_url": data.get("html_url")
                    or f"https://github.com/{repo}/pull/{num}",
                }
            )
        except (urllib.error.URLError, TimeoutError, json.JSONDecodeError):
            continue
    return prs


def classify_pr(pr: dict[str, Any]) -> str | None:
    """Classify a PR into 'new', 'improved', 'fixed', or None (skip release-noise)."""
    title = (pr.get("title") or "").strip()
    labels = set(pr.get("labels") or [])

    if re.match(r"^chore\(release\)\s*:", title, re.IGNORECASE):
        return None
    if "skip-changelog" in labels or "release-prep" in labels:
        return None

    if labels & {"bug", "fix", "bugfix", "regression"}:
        return "fixed"
    if labels & {"feat", "feature", "enhancement"}:
        return "new"
    if labels & {"improved", "improvement", "perf", "refactor", "ui", "ux"}:
        return "improved"

    m = _CONVENTIONAL_PREFIX_RE.match(title)
    if m:
        kind = m.group(1).lower()
        if kind == "feat":
            return "new"
        if kind == "fix":
            return "fixed"
        return "improved"

    lowered = title.lower()
    if lowered.startswith(("fix ", "resolve ", "prevent ")):
        return "fixed"
    if lowered.startswith(("add ", "implement ", "introduce ")):
        return "new"
    return "improved"


def format_pr_bullet(pr: dict[str, Any], repo: str) -> str:
    """Format a PR as a concise single-line bullet with a direct PR link."""
    num = pr["number"]
    pr_url = pr.get("html_url") or f"https://github.com/{repo}/pull/{num}"
    body = pr.get("body") or ""
    title = (pr.get("title") or f"PR #{num}").strip()

    note_match = _RELEASE_NOTE_LINE_RE.search(body)
    if note_match:
        summary = " ".join(note_match.group(1).strip().split())
        return f"- {summary} ([#{num}]({pr_url}))"

    # Strip trailing (#123) if already embedded in squash PR title
    title = re.sub(r"\s*\(#\d+\)\s*$", "", title).strip()
    m = _CONVENTIONAL_PREFIX_RE.match(title)
    if m:
        scope = (m.group(2) or "").strip()
        desc = " ".join(m.group(3).strip().split())
        if scope:
            return f"- **{scope}**: {desc} ([#{num}]({pr_url}))"
        return f"- {desc} ([#{num}]({pr_url}))"

    desc = " ".join(title.split())
    return f"- {desc} ([#{num}]({pr_url}))"


def render_pr_sections(prs: list[dict[str, Any]], repo: str, prev_tag: str, tag: str) -> list[str]:
    """Render `## New`, `## Improved`, `## Fixed`, `## What's Changed`, and `**Full Changelog**`."""
    grouped: dict[str, list[str]] = {"new": [], "improved": [], "fixed": []}
    whats_changed: list[str] = []

    for pr in prs:
        num = pr["number"]
        pr_url = pr.get("html_url") or f"https://github.com/{repo}/pull/{num}"
        title = re.sub(r"\s*\(#\d+\)\s*$", "", (pr.get("title") or "").strip())
        author = pr.get("user") or ""
        if author:
            whats_changed.append(f"* {title} by @{author} in {pr_url}")
        else:
            whats_changed.append(f"* {title} in {pr_url}")

        bucket = classify_pr(pr)
        if bucket is not None:
            grouped[bucket].append(format_pr_bullet(pr, repo))

    out: list[str] = []
    for heading, key in (("New", "new"), ("Improved", "improved"), ("Fixed", "fixed")):
        if grouped[key]:
            out.append(f"## {heading}")
            out.extend(grouped[key])
            out.append("")

    if whats_changed:
        out.append("## What's Changed")
        out.extend(whats_changed)
        out.append("")

    if prev_tag:
        out.append(f"**Full Changelog**: https://github.com/{repo}/compare/{prev_tag}...{tag}")
        out.append("")

    return out


def parse_changelog(changelog_path: Path, tag: str) -> str:
    """Fallback: extract matching release section from CHANGELOG.md."""
    if not changelog_path.exists():
        return ""
    text = changelog_path.read_text(encoding="utf-8", errors="replace")
    clean_tag = tag.lstrip("v")
    pattern = re.compile(
        rf"^##\s+\[{re.escape(clean_tag)}\](?:\s+—\s+[^\n]+)?\n(.*?)(?=\n##\s+\[|\Z)",
        re.MULTILINE | re.DOTALL,
    )
    match = pattern.search(text)
    if match:
        return match.group(1).strip()
    return ""


def render_downloads_sections(release_dir: Path, output_name: str, base_url: str) -> list[str]:
    """Render platform-categorized download tables and SHA256SUMS link."""
    files = (
        [
            f.name
            for f in release_dir.iterdir()
            if f.is_file() and f.name != "SHA256SUMS" and f.name != output_name
        ]
        if release_dir.exists()
        else []
    )

    android_files: list[str] = []
    linux_files: list[str] = []
    windows_files: list[str] = []
    macos_files: list[str] = []
    ios_files: list[str] = []
    web_files: list[str] = []

    for f in sorted(files):
        if f.endswith(".apk"):
            android_files.append(f)
        elif f.endswith((".deb", ".rpm", ".AppImage")):
            linux_files.append(f)
        elif f.endswith((".msi", ".exe")):
            windows_files.append(f)
        elif f.endswith((".dmg", ".pkg")):
            macos_files.append(f)
        elif f.endswith(".ipa") or ("ios" in f.lower() and f.endswith(".zip")):
            ios_files.append(f)
        elif f.endswith(".zip"):
            web_files.append(f)

    lines: list[str] = ["## Downloads by Platform\n"]

    if android_files:
        lines.append("### Android\n")
        lines.append("| Package | Architecture | Description |")
        lines.append("| :--- | :--- | :--- |")
        for f in android_files:
            url = f"{base_url}/{f}"
            if "vivo" in f.lower():
                desc = "Vivo App Store edition (Android 8.0+)"
                arch = "ARM64" if "arm64" in f else ("ARMv7" if "armeabi" in f else "Universal")
            elif "arm64" in f:
                desc = "Optimized package for modern 64-bit devices"
                arch = "ARM64"
            elif "armeabi" in f:
                desc = "For older 32-bit devices (e.g. Vivo 1716 / V7+)"
                arch = "ARMv7"
            elif "x86_64" in f:
                desc = "For Android emulators and x86 tablets"
                arch = "x86_64"
            elif "universal" in f or (
                f.startswith("Streamify-v") and not any(k in f for k in ["arm64", "armeabi", "x86_64"])
            ):
                desc = "Recommended for most modern devices (Android 8.0+)"
                arch = "Universal"
            else:
                desc = "Standard Android release package"
                arch = "Universal"
            lines.append(f"| [{f}]({url}) | {arch} | {desc} |")
        lines.append("")

    if linux_files:
        lines.append("### Linux (Desktop)\n")
        lines.append("| Package | Target Distribution | Installation |")
        lines.append("| :--- | :--- | :--- |")
        for f in linux_files:
            url = f"{base_url}/{f}"
            if f.endswith(".deb"):
                lines.append(f"| [{f}]({url}) | Debian / Ubuntu / Mint | `sudo apt install ./{f}` |")
            elif f.endswith(".rpm"):
                lines.append(f"| [{f}]({url}) | Fedora / RHEL / openSUSE | `sudo dnf install ./{f}` |")
            elif f.endswith(".AppImage"):
                lines.append(f"| [{f}]({url}) | Universal (All Distributions) | `chmod +x {f} && ./{f}` |")
            else:
                lines.append(f"| [{f}]({url}) | Linux | Standard package |")
        lines.append("")

    if windows_files:
        lines.append("### Windows (Desktop)\n")
        lines.append("| Package | Type | Details |")
        lines.append("| :--- | :--- | :--- |")
        for f in windows_files:
            url = f"{base_url}/{f}"
            lines.append(f"| [{f}]({url}) | WiX Installer | Windows 10 / 11 64-bit |")
        lines.append("")

    if macos_files:
        lines.append("### macOS (Desktop)\n")
        lines.append("| Package | Architecture | Details |")
        lines.append("| :--- | :--- | :--- |")
        for f in macos_files:
            url = f"{base_url}/{f}"
            lines.append(f"| [{f}]({url}) | Universal | Apple Silicon (M1/M2/M3/M4) & Intel |")
        lines.append("")

    if ios_files:
        lines.append("### Apple iOS\n")
        lines.append("| Package | Type | Details |")
        lines.append("| :--- | :--- | :--- |")
        for f in ios_files:
            url = f"{base_url}/{f}"
            if f.endswith(".ipa"):
                lines.append(f"| [{f}]({url}) | Sideload Package | Sideloadly / AltStore / TrollStore |")
            else:
                lines.append(f"| [{f}]({url}) | Distribution Archive | iOS Framework & Bundle Archive |")
        lines.append("")

    if web_files:
        lines.append("### Web & Server Relay\n")
        lines.append("| Package | Type | Details |")
        lines.append("| :--- | :--- | :--- |")
        for f in web_files:
            url = f"{base_url}/{f}"
            lines.append(f"| [{f}]({url}) | Kotlin/Wasm Client | Web client archive for browser or Fastify server |")
        lines.append("")

    lines.append("### Verification Checksums")
    lines.append(f"SHA-256 checksums for all release binaries are published in [`SHA256SUMS`]({base_url}/SHA256SUMS).\n")
    return lines


def main() -> None:
    parser = argparse.ArgumentParser(description="Generate SimpMusic-style release notes for Streamify.")
    parser.add_argument("--tag", required=True, help="Release tag (e.g., v1.0.7)")
    parser.add_argument("--prev-tag", default="", help="Previous tag (auto-detected if omitted)")
    parser.add_argument("--repo", default="meraxes89/streamify-apk", help="GitHub repo (owner/repo)")
    parser.add_argument("--release-dir", required=True, help="Directory containing staged binaries")
    parser.add_argument("--changelog", default="CHANGELOG.md", help="Path to CHANGELOG.md fallback")
    parser.add_argument("--prs-json", default="", help="Optional JSON file of PR objects (for offline/tests)")
    parser.add_argument("--github-token", default="", help="GitHub token (defaults to GH_TOKEN / GITHUB_TOKEN)")
    parser.add_argument("--output", required=True, help="Output path for the generated markdown")
    args = parser.parse_args()

    tag = args.tag
    repo = args.repo
    prev_tag = args.prev_tag or find_previous_tag(tag)
    token = args.github_token or os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    release_dir = Path(args.release_dir)
    changelog_path = Path(args.changelog)
    output_path = Path(args.output)
    base_url = f"https://github.com/{repo}/releases/download/{tag}"

    prs: list[dict[str, Any]] = []
    if args.prs_json:
        prs = json.loads(Path(args.prs_json).read_text(encoding="utf-8"))
    else:
        pr_numbers = extract_pr_numbers(prev_tag, tag)
        if pr_numbers:
            prs = fetch_pr_metadata(repo, pr_numbers, token)

    lines: list[str] = []
    if prs:
        lines.extend(render_pr_sections(prs, repo, prev_tag, tag))
    else:
        changelog_section = parse_changelog(changelog_path, tag)
        if changelog_section:
            lines.append(f"## What's New in {tag}\n")
            lines.append(changelog_section)
            lines.append("")

    lines.append("---\n")
    lines.extend(render_downloads_sections(release_dir, output_path.name, base_url))

    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text("\n".join(lines), encoding="utf-8")
    print(f"Generated release notes at {output_path} ({len(lines)} lines)")


if __name__ == "__main__":
    main()
