#!/usr/bin/env python3
"""pr_digest.py — deterministic, zero-dependency PR digest generator.

Reads changed files (and optional line counts) from git diff and maps them to
subsystems using docs/SYSTEMS.md as the single source of truth. Outputs a
single Markdown digest suitable for $GITHUB_STEP_SUMMARY or a sticky PR
comment (marked with <!-- streamify-pr-digest -->).

This script is intentionally advisory (exit 0) and does NOT re-run blocking
preflight gates such as verify_docs.py or check_service_locator.py.
"""
from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable

REPO = Path(__file__).resolve().parent.parent
MARKER = "<!-- streamify-pr-digest -->"

ROW_RE = re.compile(r"^\|\s*(S\d{2})\s*\|")
BACKTICK_RE = re.compile(r"`([^`]+)`")
BRACE_RE = re.compile(r"\{([^{}]+)\}")

PROD_PREFIXES = (
    "composeApp/src/",
    "core/",
    "streamify-modules/",
    "server-rs/src/",
    "androidApp/src/",
    "desktopApp/src/",
)
TEST_PATH_RE = re.compile(
    r"(^|/)(test|tests|androidTest|commonTest|jvmTest|desktopTest|wasmJsTest)/"
    r"|(_test\.py|^scripts/test_.*_?\.py|Test\.kt$|Tests\.kt$)"
)
DEP_MANIFESTS = {
    "gradle/libs.versions.toml",
    "gradle/verification-metadata.xml",
    "server-rs/Cargo.toml",
    "server-rs/Cargo.lock",
    "package.json",
    "package-lock.json",
    "pnpm-lock.yaml",
}
NAV_HINTS = ("AppNavigationGraph", "ScreenGraph", "StreamifyNavHost")


@dataclass(frozen=True)
class Subsystem:
    sid: str
    name: str
    status: str
    patterns: tuple[re.Pattern[str], ...]


def expand_braces(path: str) -> list[str]:
    match = BRACE_RE.search(path)
    if not match:
        return [path]
    prefix = path[: match.start()]
    suffix = path[match.end() :]
    options = [opt.strip() for opt in match.group(1).split(",") if opt.strip()]
    expanded: list[str] = []
    for opt in options:
        expanded.extend(expand_braces(prefix + opt + suffix))
    return expanded


def source_to_regex(raw: str) -> re.Pattern[str]:
    raw = raw.strip()
    while raw.startswith("./"):
        raw = raw[2:]
    parts = raw.split("...")
    regex = ".*".join(re.escape(part) for part in parts)
    if raw.endswith("/"):
        return re.compile(f"^{regex}")
    return re.compile(f"^{regex}(?:/|$)")


def load_subsystems(systems_md: Path) -> list[Subsystem]:
    if not systems_md.exists():
        return []
    subsystems: list[Subsystem] = []
    for line in systems_md.read_text(encoding="utf-8").splitlines():
        if not ROW_RE.match(line):
            continue
        cols = [col.strip() for col in line.strip().strip("|").split("|")]
        if len(cols) < 6:
            continue
        sid, name, _tier, status, _owns, primary_sources = cols[:6]
        compiled: list[re.Pattern[str]] = []
        for token in BACKTICK_RE.findall(primary_sources):
            for expanded in expand_braces(token):
                compiled.append(source_to_regex(expanded))
        if compiled:
            subsystems.append(
                Subsystem(sid=sid, name=name, status=status, patterns=tuple(compiled))
            )
    return subsystems


def map_files_to_subsystems(
    files: Iterable[str], subsystems: list[Subsystem]
) -> list[Subsystem]:
    matched: list[Subsystem] = []
    file_list = list(files)
    for sub in subsystems:
        if any(p.search(f) for f in file_list for p in sub.patterns):
            matched.append(sub)
    return matched


def size_bucket(added: int, deleted: int) -> str:
    total = added + deleted
    if total < 50:
        return "XS"
    if total < 200:
        return "S"
    if total < 500:
        return "M"
    if total < 1000:
        return "L"
    return "XL"


def is_test_file(path: str) -> bool:
    return bool(TEST_PATH_RE.search(path))


def is_prod_file(path: str) -> bool:
    return path.startswith(PROD_PREFIXES) and not is_test_file(path)


def is_docs_or_test_or_ci_only(files: list[str]) -> bool:
    if not files:
        return True
    for f in files:
        if f.startswith(("docs/", ".github/")) or f.endswith(".md"):
            continue
        if is_test_file(f):
            continue
        return False
    return True


def collect_notes(
    files: list[str],
    subsystems: list[Subsystem],
    *,
    base_ref: str = "main",
    title: str = "",
) -> list[str]:
    notes: list[str] = []

    if base_ref and base_ref != "main" and not base_ref.startswith("integration/"):
        notes.append(f"Base branch is `{base_ref}` (expected `main` or `integration/*`).")

    touched_system_docs = {
        m.group(1)
        for f in files
        if (m := re.match(r"^docs/systems/(S\d{2})-", f))
    }
    missing_docs = [
        sub.sid
        for sub in subsystems
        if sub.status != "removed" and sub.sid not in touched_system_docs
    ]
    if missing_docs:
        notes.append(
            f"Subsystems touched without updating their `docs/systems/Sxx-*.md` page: "
            f"{', '.join(missing_docs)} (update if behaviour changed; `verify_docs.py` "
            f"checks pin ancestry)."
        )

    if any(is_prod_file(f) for f in files) and not any(is_test_file(f) for f in files):
        notes.append("Production code changed with no test file in the diff.")

    lower_title = title.lower()
    if (
        "CHANGELOG.md" not in files
        and not is_docs_or_test_or_ci_only(files)
        and not lower_title.startswith(("docs", "test", "chore(ci)", "ci"))
    ):
        notes.append("No `CHANGELOG.md` entry (required for user-facing shipped behaviour).")

    if any(hint in f for f in files for hint in NAV_HINTS) and not any(
        "Tier1Destinations" in f for f in files
    ):
        notes.append(
            "Navigation graph changed without updating `Tier1Destinations` "
            "(check `Tier1DestinationRegistryTest`)."
        )

    touched_deps = sorted(f for f in files if f in DEP_MANIFESTS)
    if touched_deps:
        notes.append(
            f"Dependency manifest changed ({', '.join(f'`{d}`' for d in touched_deps)}): "
            "document the rationale in the PR description."
        )

    return notes


def render_digest(
    files: list[str],
    added: int,
    deleted: int,
    subsystems: list[Subsystem],
    notes: list[str],
) -> str:
    bucket = size_bucket(added, deleted)
    lines = [
        MARKER,
        "### Deterministic PR Digest",
        "",
        f"- **Size:** `{bucket}` (+{added} / -{deleted} across {len(files)} files)",
    ]
    if subsystems:
        labels = ", ".join(f"`{s.sid}` ({s.name})" for s in subsystems)
        lines.append(f"- **Subsystems touched:** {labels}")
    else:
        lines.append("- **Subsystems touched:** none matched in `docs/SYSTEMS.md`")

    lines.append("")
    if notes:
        lines.append("#### Reminders")
        for note in notes:
            lines.append(f"- {note}")
    else:
        lines.append("No checklist reminders for this diff.")

    lines.extend(
        [
            "",
            "_Blocking checks (`verify_docs.py`, `docs_ledger_check.py`, `check_*.py`, "
            "`gitleaks`) run directly in `preflight`._",
        ]
    )
    return "\n".join(lines) + "\n"


def git_numstat(base: str, head: str) -> tuple[list[str], int, int]:
    proc = subprocess.run(
        ["git", "-C", str(REPO), "diff", "--numstat", f"{base}...{head}"],
        capture_output=True,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        return [], 0, 0
    files: list[str] = []
    added = 0
    deleted = 0
    for line in proc.stdout.splitlines():
        parts = line.split("\t", 2)
        if len(parts) != 3:
            continue
        a_str, d_str, path = parts
        if a_str.isdigit():
            added += int(a_str)
        if d_str.isdigit():
            deleted += int(d_str)
        files.append(path)
    return files, added, deleted


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Generate a deterministic PR digest.")
    parser.add_argument("--base", default="origin/main", help="Git base ref for diff.")
    parser.add_argument("--head", default="HEAD", help="Git head ref for diff.")
    parser.add_argument("--base-ref", default="main", help="PR target branch name.")
    parser.add_argument("--title", default="", help="PR title.")
    parser.add_argument("--systems-md", default=str(REPO / "docs" / "SYSTEMS.md"))
    parser.add_argument("--output", default="", help="Optional file path to write markdown.")
    parser.add_argument(
        "--summary",
        action="store_true",
        help="Append digest to $GITHUB_STEP_SUMMARY if set.",
    )
    args = parser.parse_args(argv)

    all_subsystems = load_subsystems(Path(args.systems_md))
    files, added, deleted = git_numstat(args.base, args.head)
    matched = map_files_to_subsystems(files, all_subsystems)
    notes = collect_notes(files, matched, base_ref=args.base_ref, title=args.title)
    digest = render_digest(files, added, deleted, matched, notes)

    if args.output:
        Path(args.output).write_text(digest, encoding="utf-8")
    if args.summary:
        summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
        if summary_path:
            with open(summary_path, "a", encoding="utf-8") as fh:
                fh.write(digest)
    sys.stdout.write(digest)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
