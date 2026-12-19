#!/usr/bin/env python3
"""Static guardrail for Kotlin class property initialization-order NPEs.

Catches patterns that compile cleanly in Kotlin but can throw
`NullPointerException` during object construction on the JVM:

  INIT-01: A class-level property initializer (or a helper method it calls
           during construction) references a sibling `val`/`var` property
           declared *after* it in the same class body.

Because constructors (e.g. `AdaptiveLoadControl(tierProvider = { ... })`) may
invoke lambdas eagerly during `<init>`, this guard flags later-declared
property references inside helper methods called from property initializers.

Suppress a verified-safe deferred callback with a comment on or adjacent to
the line:
  // init-order-safe: <reason>
"""

from __future__ import annotations

import os
import re
import sys
from dataclasses import dataclass

SKIP_DIRS = {".git", "build", ".gradle", "node_modules", ".kotlin", ".idea"}
SCAN_ROOTS = ("androidApp/src", "composeApp/src", "streamify-modules", "core")
TEST_SEGMENT_RE = re.compile(r"(^|/)(commonTest|jvmTest|androidTest|androidUnitTest|test)/")
SUPPRESS_MARKER = "init-order-safe:"

# Single-pass regex to strip comments and string literals while keeping newlines.
STRIP_RE = re.compile(
    r'/\*.*?\*/|//[^\n]*|""".*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'',
    re.DOTALL,
)

CLASS_DECL_RE = re.compile(
    r"^\s*(?:(?:public|private|internal|protected|open|abstract|final|sealed|data|value|enum|inner)\s+)*"
    r"(?:class|object)\s+([A-Za-z_][A-Za-z0-9_]*)\b"
)
PROP_DECL_RE = re.compile(
    r"^\s*(?:(?:public|private|internal|protected|override|open|final|const|lateinit)\s+)*"
    r"(val|var)\s+(?:[A-Za-z0-9_.<>?,\s]+\.)?([A-Za-z_][A-Za-z0-9_]*)\b(?:\s*:\s*[^=]+)?\s*=(?!=)\s*(.*)$"
)
FUN_DECL_RE = re.compile(
    r"^\s*(?:(?:public|private|internal|protected|override|open|final|inline|suspend|operator|infix|tailrec)\s+)*"
    r"fun\s+(?:<[^>]+>\s+)?(?:[A-Za-z0-9_.<>?,\s]+\.)?([A-Za-z_][A-Za-z0-9_]*)\s*\("
)
IDENT_RE = re.compile(r"(?<![.\w])([A-Za-z_][A-Za-z0-9_]*)\b")
CALL_RE = re.compile(r"(?<![.\w])([A-Za-z_][A-Za-z0-9_]*)\s*\(")
LAZY_DELEGATE_RE = re.compile(r"\bby\s+lazy\b")
SKIP_PROP_LINE_RE = re.compile(r"\bby\s+|\bconst\s+val\b|\blateinit\s+var\b")
GETTER_ONLY_RE = re.compile(r"\bget\s*\(\s*\)\s*(?:=|\{)")
ACCESSOR_LINE_RE = re.compile(r"^\s*(?:(?:private|protected|internal|public)\s+)?(?:get\s*\(|set\s*\()")
NEW_MEMBER_RE = re.compile(
    r"^\s*(?:(?:public|private|internal|protected|override|open|final)\s+)?"
    r"(?:val|var|fun|class|object|init|companion)\b"
)


@dataclass
class PropertyInfo:
    name: str
    line_no: int  # 1-based
    init_text: str


@dataclass
class FunctionInfo:
    name: str
    line_no: int
    body_text: str


def _blank_preserving_newlines(match: re.Match[str]) -> str:
    s = match.group(0)
    if "\n" not in s:
        return " "
    return "\n" * s.count("\n")


def strip_comments_and_strings(text: str) -> str:
    return STRIP_RE.sub(_blank_preserving_newlines, text)


def has_suppression(raw_lines: list[str], line_no_1: int) -> bool:
    lo = max(0, line_no_1 - 2)
    hi = min(len(raw_lines), line_no_1 + 1)
    return any(SUPPRESS_MARKER in raw_lines[k] for k in range(lo, hi))


def extract_brace_block(code: str, open_idx: int) -> tuple[str, int]:
    """Return (inner_text, close_idx) for the `{ ... }` starting at open_idx."""
    depth = 0
    i = open_idx
    n = len(code)
    while i < n:
        ch = code[i]
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return code[open_idx + 1 : i], i
        i += 1
    return code[open_idx + 1 :], n - 1


def extract_initializer_block(lines: list[str], start_idx: int, base_indent: int) -> tuple[str, int]:
    """Collect continuation lines of a property initializer, stopping before `get()`/`set()`."""
    parts = [lines[start_idx]]
    paren = lines[start_idx].count("(") - lines[start_idx].count(")")
    brace = lines[start_idx].count("{") - lines[start_idx].count("}")
    bracket = lines[start_idx].count("[") - lines[start_idx].count("]")
    i = start_idx + 1
    while i < len(lines):
        line = lines[i]
        stripped = line.strip()
        if paren == 0 and brace == 0 and bracket == 0 and ACCESSOR_LINE_RE.match(line):
            break
        if paren > 0 or brace > 0 or bracket > 0:
            parts.append(line)
            paren += line.count("(") - line.count(")")
            brace += line.count("{") - line.count("}")
            bracket += line.count("[") - line.count("]")
            i += 1
            continue
        if not stripped:
            break
        indent = len(line) - len(line.lstrip())
        if indent > base_indent and not NEW_MEMBER_RE.match(line):
            parts.append(line)
            paren += line.count("(") - line.count(")")
            brace += line.count("{") - line.count("}")
            bracket += line.count("[") - line.count("]")
            i += 1
            continue
        break
    return "\n".join(parts), i


def is_direct_lambda(init_rhs: str) -> bool:
    """True if RHS is purely a lambda literal (not invoked during property init)."""
    s = init_rhs.strip()
    return s.startswith("{") and s.endswith("}")


def iter_top_level_class_bodies(code: str):
    """Yield (class_name, body_start_line_1, body_text) for top-level classes/objects."""
    lines = code.splitlines(keepends=True)
    line_offsets: list[int] = []
    pos = 0
    for ln in lines:
        line_offsets.append(pos)
        pos += len(ln)

    depth = 0
    for idx, ln in enumerate(lines):
        if depth == 0:
            m = CLASS_DECL_RE.match(ln)
            if m:
                class_name = m.group(1)
                open_idx = code.find("{", line_offsets[idx])
                if open_idx != -1:
                    body, _ = extract_brace_block(code, open_idx)
                    body_start_line = code.count("\n", 0, open_idx) + 1
                    yield class_name, body_start_line, body
        depth += ln.count("{") - ln.count("}")


def parse_class_members(body: str, body_start_line: int) -> tuple[list[PropertyInfo], dict[str, FunctionInfo]]:
    """Parse direct-child backing properties and functions inside a class body."""
    lines = body.splitlines()
    props: list[PropertyInfo] = []
    funcs: dict[str, FunctionInfo] = {}

    i = 0
    brace_depth = 0
    while i < len(lines):
        line = lines[i]
        if brace_depth == 0:
            stripped = line.strip()
            if not stripped:
                i += 1
                continue

            if stripped.startswith("companion ") and "{" in line:
                brace_depth += line.count("{") - line.count("}")
                i += 1
                continue

            if (
                not SKIP_PROP_LINE_RE.search(line)
                and not LAZY_DELEGATE_RE.search(line)
                and not GETTER_ONLY_RE.search(line)
            ):
                pm = PROP_DECL_RE.match(line)
                if pm:
                    prop_name = pm.group(2)
                    line_no = body_start_line + i
                    base_indent = len(line) - len(line.lstrip())
                    stmt, next_i = extract_initializer_block(lines, i, base_indent)
                    eq_idx = stmt.find("=")
                    rhs = stmt[eq_idx + 1 :] if eq_idx != -1 else ""
                    props.append(PropertyInfo(name=prop_name, line_no=line_no, init_text=rhs))
                    i = next_i
                    continue

            fm = FUN_DECL_RE.match(line)
            if fm:
                fn_name = fm.group(1)
                fn_line = body_start_line + i
                chunk_lines = [line]
                local_depth = line.count("{") - line.count("}")
                j = i + 1
                seen_brace = "{" in line
                if not seen_brace:
                    paren_depth = line.count("(") - line.count(")")
                    while j < len(lines) and (
                        paren_depth > 0 or ("{" not in chunk_lines[-1] and "=" not in chunk_lines[-1])
                    ):
                        chunk_lines.append(lines[j])
                        paren_depth += lines[j].count("(") - lines[j].count(")")
                        local_depth += lines[j].count("{") - lines[j].count("}")
                        if "{" in lines[j]:
                            seen_brace = True
                        j += 1
                if seen_brace:
                    while j < len(lines) and local_depth > 0:
                        chunk_lines.append(lines[j])
                        local_depth += lines[j].count("{") - lines[j].count("}")
                        j += 1
                funcs[fn_name] = FunctionInfo(
                    name=fn_name,
                    line_no=fn_line,
                    body_text="\n".join(chunk_lines),
                )
                i = j
                continue

        brace_depth += line.count("{") - line.count("}")
        if brace_depth < 0:
            brace_depth = 0
        i += 1

    return props, funcs


def check_file(path: str) -> list[str]:
    try:
        raw = open(path, encoding="utf-8", errors="ignore").read()
    except OSError:
        return []

    raw_lines = raw.splitlines()
    code = strip_comments_and_strings(raw)
    findings: list[str] = []

    for class_name, body_start_line, body in iter_top_level_class_bodies(code):
        props, funcs = parse_class_members(body, body_start_line)
        if not props:
            continue

        prop_lines: dict[str, int] = {p.name: p.line_no for p in props}

        for p in props:
            if has_suppression(raw_lines, p.line_no):
                continue
            rhs = p.init_text.strip()
            if not rhs or is_direct_lambda(rhs):
                continue

            # 1. Direct reference to a later-declared backing property in the initializer itself.
            for ident in set(IDENT_RE.findall(rhs)):
                target_line = prop_lines.get(ident)
                if target_line is not None and target_line > p.line_no:
                    if re.search(rf"\b{re.escape(ident)}\s*=", rhs):
                        continue
                    findings.append(
                        f"{path}:{p.line_no}: INIT-01: {class_name}.{p.name} references "
                        f"later-declared property '{ident}' (line {target_line}) during initialization"
                    )

            # 2. References inside same-class helper functions invoked by this initializer.
            for called_fn in set(CALL_RE.findall(rhs)):
                fn = funcs.get(called_fn)
                if fn is None or has_suppression(raw_lines, fn.line_no):
                    continue
                for ident in set(IDENT_RE.findall(fn.body_text)):
                    target_line = prop_lines.get(ident)
                    if target_line is not None and target_line > p.line_no:
                        if re.search(rf"\b(?:val|var)\s+{re.escape(ident)}\b", fn.body_text):
                            continue
                        if re.search(rf"\b{re.escape(ident)}\s*:", fn.body_text):
                            continue
                        findings.append(
                            f"{path}:{p.line_no}: INIT-01: {class_name}.{p.name} calls "
                            f"{called_fn}() (line {fn.line_no}), which references later-declared "
                            f"property '{ident}' (line {target_line}) during initialization"
                        )

    return findings


def main() -> int:
    roots = [r for r in SCAN_ROOTS if os.path.isdir(r)]
    all_findings: list[str] = []
    for root in roots:
        for dirpath, dirnames, filenames in os.walk(root):
            dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
            for fn in filenames:
                if not fn.endswith(".kt"):
                    continue
                full = os.path.join(dirpath, fn).replace("\\", "/")
                if TEST_SEGMENT_RE.search(full):
                    continue
                all_findings.extend(check_file(full))

    if all_findings:
        print(f"Found {len(all_findings)} Kotlin initialization-order risk(s):", file=sys.stderr)
        for line in all_findings:
            print(f"  {line}", file=sys.stderr)
        print(
            "\nDeclare the referenced property above its first use during init, make it lazy,\n"
            "or suppress a verified-safe deferred callback with `// init-order-safe: <reason>`.",
            file=sys.stderr,
        )
        return 1

    print("Kotlin init-order guardrail: OK")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
