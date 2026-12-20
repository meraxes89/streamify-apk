#!/usr/bin/env python3
"""check_agent_skills.py — verify the vendored agent skill set.

Canonical copies live in .agents/skills/ and are auto-discovered by Antigravity
and `agy` CLI upon cloning. This script checks that each tracked skill exists
and declares its matching `name:` frontmatter.

Usage:
    python3 scripts/check_agent_skills.py
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
SOURCE = REPO / ".agents" / "skills"
SKILLS = (
    "ponytail",
    "ponytail-review",
    "ponytail-audit",
    "ponytail-debt",
    "ponytail-gain",
    "ponytail-help",
    "powersync",
)


def check() -> list[str]:
    problems: list[str] = []

    for name in SKILLS:
        skill = SOURCE / name / "SKILL.md"
        if not skill.is_file():
            problems.append(f"missing skill: {skill.relative_to(REPO)}")
            continue
        text = skill.read_text(encoding="utf-8", errors="replace")
        if not re.search(rf"^name:\s*{re.escape(name)}\s*$", text, re.M):
            problems.append(
                f"skill name mismatch: {skill.relative_to(REPO)} "
                f"does not declare `name: {name}`"
            )

    return problems


def main() -> int:
    problems = check()
    if problems:
        for problem in problems:
            print(f"  ERROR  {problem}")
        print(f"check_agent_skills: FAIL ({len(problems)} problems)")
        return 1

    print(f"check_agent_skills: PASS ({len(SKILLS)} skills)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
