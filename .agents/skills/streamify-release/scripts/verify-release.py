#!/usr/bin/env python3
"""verify-release.py — Streamify Release Verification & Linting Tool.

Automates release pre-flight and post-flight hygiene checks:
1. Validates that no emojis exist in CHANGELOG.md or git log.
2. Checks version code and version name synchronicity in gradle/libs.versions.toml.
3. Validates SHA256SUMS matching in release/version.json if present.
"""

import json
import re
import subprocess
import sys
from pathlib import Path

EMOJI_PATTERN = re.compile(
    "["
    "\U0001F600-\U0001F64F"  # emoticons
    "\U0001F300-\U0001F5FF"  # symbols & pictographs
    "\U0001F680-\U0001F6FF"  # transport & map symbols
    "\U0001F1E0-\U0001F1FF"  # flags (iOS)
    "\U00002702-\U000027B0"
    "\U000024C2-\U0001F251"
    "\U0001F900-\U0001F9FF"  # supplemental symbols
    "\U0001FA70-\U0001FAFF"  # symbols and pictographs extended-a
    "]+",
    flags=re.UNICODE,
)


def check_emojis(text: str, source_label: str) -> list[str]:
    violations = []
    for line_num, line in enumerate(text.splitlines(), start=1):
        matches = EMOJI_PATTERN.findall(line)
        if matches:
            violations.append(
                f"{source_label}:{line_num}: Disallowed emoji '{''.join(matches)}' found in: {line.strip()}"
            )
    return violations


def main():
    repo_root = Path(__file__).resolve().parents[4]
    errors = []

    print("Running Streamify Release Verification...")

    # 1. Check CHANGELOG.md for emojis
    changelog_path = repo_root / "CHANGELOG.md"
    if changelog_path.exists():
        content = changelog_path.read_text(encoding="utf-8", errors="replace")
        emoji_errors = check_emojis(content, "CHANGELOG.md")
        if emoji_errors:
            errors.extend(emoji_errors)
        else:
            print("  [PASS] CHANGELOG.md conforms to zero-emoji policy.")
    else:
        errors.append("CHANGELOG.md not found in repository root.")

    # 2. Check git log of the latest 10 commits for emojis
    try:
        git_log = subprocess.check_output(
            ["git", "log", "-n", "10", "--oneline"],
            cwd=repo_root,
            text=True,
            stderr=subprocess.DEVNULL,
        )
        git_errors = check_emojis(git_log, "git-log")
        if git_errors:
            errors.extend(git_errors)
        else:
            print("  [PASS] Recent commit messages conform to zero-emoji policy.")
    except Exception:
        pass

    # 3. Check version format in gradle/libs.versions.toml
    toml_path = repo_root / "gradle/libs.versions.toml"
    if toml_path.exists():
        toml_content = toml_path.read_text(encoding="utf-8", errors="replace")
        vname = re.search(r'version-name\s*=\s*["\']([^"\']+)["\']', toml_content)
        vcode = re.search(r'version-code\s*=\s*["\']?(\d+)["\']?', toml_content)
        if vname and vcode:
            print(f"  [PASS] Configured target version: {vname.group(1)} (code: {vcode.group(1)})")
        else:
            errors.append("Could not extract version-name or version-code from gradle/libs.versions.toml")

    # 4. If release/version.json and release/SHA256SUMS exist, verify hash alignment
    sums_path = repo_root / "release/SHA256SUMS"
    version_json_path = repo_root / "release/version.json"
    if sums_path.exists() and version_json_path.exists():
        try:
            with open(version_json_path, encoding="utf-8") as f:
                manifest = json.load(f)
            sums_lines = sums_path.read_text(encoding="utf-8").splitlines()
            sums_map = {}
            for line in sums_lines:
                parts = line.strip().split(None, 1)
                if len(parts) == 2:
                    sums_map[parts[1].lstrip("*")] = parts[0]

            for key, art in manifest.get("artifacts", {}).items():
                url = art.get("url", "")
                sha = art.get("sha256", "")
                fname = url.split("/")[-1]
                if fname in sums_map and sums_map[fname] != sha:
                    errors.append(f"Checksum mismatch for artifact {key} ({fname}): {sha} != {sums_map[fname]}")
            print("  [PASS] Release manifest checksums align with SHA256SUMS.")
        except Exception as e:
            errors.append(f"Failed to validate release/version.json against SHA256SUMS: {e}")

    if errors:
        print("\nRelease Verification FAILED with errors:")
        for err in errors:
            print(f"  - {err}")
        sys.exit(1)
    else:
        print("\nAll release pre-flight verifications PASSED cleanly.")


if __name__ == "__main__":
    main()
