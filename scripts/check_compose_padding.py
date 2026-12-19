#!/usr/bin/env python3
"""Static guardrail for Compose non-negative padding invariants.

Catches common patterns that throw:
  java.lang.IllegalArgumentException: Padding must be non-negative

Rules:
  PAD-01: `.padding(...)` containing subtraction (` - ` or leading unary `-`)
          without `.coerceAtLeast(0.dp)` or `.coerceIn(...)` in the same call.
  PAD-02: `.padding(...)` referencing `boundsInRoot` / `positionInRoot` /
          `fromRect` / `toRect` directly (use `offset` or `graphicsLayer`).
  PAD-03: `PaddingValues(...)` in non-test Kotlin files whose arguments use
          unclamped subtraction (` - `) or raw negative literals.

Suppress a verified-safe constant subtraction with a trailing comment:
  // padding-safe: <reason>
"""

from __future__ import annotations

import os
import re
import sys

SKIP_DIRS = {".git", "build", ".gradle", "node_modules", ".kotlin", ".idea"}
SCAN_ROOTS = ("composeApp/src", "streamify-modules", "core")

SUPPRESS_MARKER = "padding-safe:"
TEST_SEGMENT_RE = re.compile(r"(^|/)(commonTest|jvmTest|androidTest|androidUnitTest|test)/")

SUBTRACTION_RE = re.compile(r"(?<![-+=<>!*/])-(?![->=])")
RECT_COORD_RE = re.compile(r"\b(boundsInRoot|positionInRoot|fromRect|toRect)\b")
CLAMP_RE = re.compile(r"\.coerceAtLeast\s*\(|\.coerceIn\s*\(")
STRING_RE = re.compile(r'"(?:\\.|[^"\\])*"')
COMMENT_RE = re.compile(r"//.*")


def strip_comments_and_strings(text: str) -> str:
    # Preserve line count by stripping inside each line independently
    out_lines = []
    for line in text.splitlines():
        no_comment = COMMENT_RE.sub("", line)
        no_str = STRING_RE.sub('""', no_comment)
        out_lines.append(no_str)
    return "\n".join(out_lines)


def iter_calls(text: str, needle: str):
    """Yield (start_idx, end_idx, raw_call_text) for balanced `needle(...)` calls."""
    i = 0
    n = len(text)
    while True:
        idx = text.find(needle + "(", i)
        if idx == -1:
            break
        # Ensure `needle` isn't a suffix of a longer identifier (e.g. myPaddingValues)
        if needle[0].isalnum() and idx > 0 and (text[idx - 1].isalnum() or text[idx - 1] == "_"):
            i = idx + 1
            continue
        j = idx + len(needle) + 1
        depth = 1
        while j < n and depth > 0:
            ch = text[j]
            if ch == "(":
                depth += 1
            elif ch == ")":
                depth -= 1
            j += 1
        yield idx, j, text[idx:j]
        i = idx + 1


def has_suppression(lines: list[str], start_line_0: int, end_line_0: int) -> bool:
    lo = max(0, start_line_0 - 1)
    hi = min(len(lines), end_line_0 + 2)
    return any(SUPPRESS_MARKER in lines[k] for k in range(lo, hi))


def check_file(path: str) -> list[str]:
    try:
        raw = open(path, encoding="utf-8", errors="ignore").read()
    except OSError:
        return []

    raw_lines = raw.splitlines()
    code = strip_comments_and_strings(raw)
    findings: list[str] = []

    for start, end, call in iter_calls(code, ".padding"):
        start_line_0 = code.count("\n", 0, start)
        end_line_0 = code.count("\n", 0, end)
        if has_suppression(raw_lines, start_line_0, end_line_0):
            continue

        if RECT_COORD_RE.search(call):
            findings.append(
                f"{path}:{start_line_0 + 1}: PAD-02: .padding() uses root/morph rect coordinates; "
                "use graphicsLayer translation or offset instead"
            )
            continue

        if SUBTRACTION_RE.search(call) and not CLAMP_RE.search(call):
            snippet = " ".join(call.split())[:120]
            findings.append(
                f"{path}:{start_line_0 + 1}: PAD-01: unclamped subtraction inside .padding(): {snippet}"
            )

    for start, end, call in iter_calls(code, "PaddingValues"):
        start_line_0 = code.count("\n", 0, start)
        end_line_0 = code.count("\n", 0, end)
        if has_suppression(raw_lines, start_line_0, end_line_0):
            continue

        if SUBTRACTION_RE.search(call) and not CLAMP_RE.search(call):
            snippet = " ".join(call.split())[:120]
            findings.append(
                f"{path}:{start_line_0 + 1}: PAD-03: unclamped subtraction inside PaddingValues(): {snippet}"
            )

    return findings


def main() -> int:
    repo_root = os.getcwd()
    all_findings: list[str] = []
    scanned = 0

    for root_name in SCAN_ROOTS:
        scan_root = os.path.join(repo_root, root_name)
        if not os.path.isdir(scan_root):
            continue
        for dirpath, dirnames, filenames in os.walk(scan_root):
            dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
            for filename in filenames:
                if not filename.endswith(".kt"):
                    continue
                full_path = os.path.join(dirpath, filename)
                rel_path = os.path.relpath(full_path, repo_root).replace(os.sep, "/")
                if TEST_SEGMENT_RE.search(rel_path):
                    continue
                scanned += 1
                all_findings.extend(check_file(rel_path))

    if all_findings:
        print(f"check_compose_padding: FAIL ({len(all_findings)} finding(s) across {scanned} files)")
        for item in all_findings:
            print(f"  {item}")
        return 1

    print(f"check_compose_padding: PASS (0 findings across {scanned} files)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
