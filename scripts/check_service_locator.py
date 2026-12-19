#!/usr/bin/env python3
"""Static guardrail for Koin service-locator usage (Trap 2).

Runtime DI means a missing binding only fails when that exact resolution
runs on a user's device. Constructor injection is checked statically by
`AppExtensionGraphTest`; direct `getKoin().get<T>()` calls bypass that
closure check entirely. This guardrail pins the current number of such
call sites in composeApp production sources: new sites fail CI until the
author either injects properly or bumps BASELINE below with a PR rationale
(and adds the type to the graph test's runtime-resolution coverage).

Counts `(getKoin()|KoinPlatform.getKoin()).(get|getOrNull)` call sites in
composeApp/src/{commonMain,androidMain}. Baseline recorded 2026-12-19.
"""

from __future__ import annotations

import glob
import re
import sys

BASELINE = 74

PATTERN = re.compile(r"(getKoin\(\)|KoinPlatform\.getKoin\(\))\s*\.\s*(get|getOrNull)\b")
SCAN_GLOBS = (
    "composeApp/src/commonMain/**/*.kt",
    "composeApp/src/androidMain/**/*.kt",
)


def main() -> int:
    per_file: dict[str, int] = {}
    total = 0
    for pattern in SCAN_GLOBS:
        for path in glob.glob(pattern, recursive=True):
            if "/build/" in path:
                continue
            text = open(path, encoding="utf-8", errors="ignore").read()
            count = len(PATTERN.findall(text))
            if count:
                per_file[path] = count
                total += count

    if total > BASELINE:
        print(
            f"Service-locator guardrail FAILED: {total} getKoin().get/getOrNull sites "
            f"(baseline {BASELINE})."
        )
        print("Prefer constructor injection (statically verified by AppExtensionGraphTest).")
        print("If a new site is unavoidable, bump BASELINE in scripts/check_service_locator.py")
        print("with the PR rationale and cover the type in a construction/resolution test.")
        for path, count in sorted(per_file.items(), key=lambda item: -item[1])[:15]:
            print(f"  {count:3d}  {path}")
        return 1

    print(f"Service-locator guardrail: OK ({total}/{BASELINE} sites)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
