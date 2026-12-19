#!/usr/bin/env python3
"""Fail a job when an emulator logcat contains a fatal crash signal.

Usage: check_logcat.py <logcat.txt> [--fail-on-strict-mode]

Fatal patterns (any hit fails):
  - FATAL EXCEPTION          (uncaught Java/Kotlin exception on any thread)
  - ANR in <process>         (application not responding)
  - Fatal signal             (native SIGSEGV/SIGABRT tombstone header)

StrictMode policy violations are always counted and printed as warnings;
they fail the job only with --fail-on-strict-mode (Tier 2 nightly uses the
flag because Tier 1 runs StrictMode in penaltyLog, not penaltyDeath, mode —
known low-risk violations would otherwise block merges).
"""

from __future__ import annotations

import sys

FATAL_PATTERNS = ("FATAL EXCEPTION", "ANR in ", "Fatal signal")
STRICT_MODE_PATTERN = "StrictMode policy violation"


def main() -> int:
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    fail_on_strict_mode = "--fail-on-strict-mode" in sys.argv
    if not args:
        print("usage: check_logcat.py <logcat.txt> [--fail-on-strict-mode]")
        return 2

    text = open(args[0], encoding="utf-8", errors="ignore").read()
    lines = text.splitlines()

    failed = False
    for pattern in FATAL_PATTERNS:
        hits = [line for line in lines if pattern in line]
        if hits:
            failed = True
            print(f"CRASH SIGNAL [{pattern}] x{len(hits)}:")
            for line in hits[:10]:
                print(f"  {line.strip()[:300]}")

    strict_hits = [line for line in lines if STRICT_MODE_PATTERN in line]
    if strict_hits:
        print(f"StrictMode policy violations: x{len(strict_hits)} (warning)")
        for line in strict_hits[:5]:
            print(f"  {line.strip()[:300]}")
        if fail_on_strict_mode:
            failed = True

    if failed:
        print("check_logcat: FAILED")
        return 1
    print("check_logcat: OK (no fatal crash signals)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
