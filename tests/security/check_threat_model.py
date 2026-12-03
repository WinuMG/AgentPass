"""Checks that every test named in docs/threat-model.md exists (Day 55).

    python tests/security/check_threat_model.py

A threat model that names a test which was renamed or deleted gives false confidence. This script reads every
`backticked` name in the document and checks it:

- `SomeTest` or `SomeTest.method`: a JUnit class under server/src/test (and the method in it);
- `path/to/test_file.py` or `test_file.py::test_name`: a pytest file under medibot/ or tests/ (and the test in it);
- `tests/security/check_logs.py` and other repo paths: the file exists.

Prints every name it cannot find and exits with 1, or prints a count and exits with 0.
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DOC = ROOT / "docs" / "threat-model.md"
JAVA_TESTS = ROOT / "server" / "src" / "test" / "java"
PYTHON_ROOTS = [ROOT / "medibot", ROOT / "tests"]
SKIP_DIRS = {".venv", "node_modules", "__pycache__", "target"}

JAVA_REF = re.compile(r"^([A-Z][A-Za-z0-9]*Test)(?:[.#]([A-Za-z0-9_]+))?$")
PYTHON_REF = re.compile(r"^([\w./-]*\.py)(?:::(\w+))?$")


def python_files() -> list[Path]:
    files = []
    for base in PYTHON_ROOTS:
        for path in base.rglob("*.py"):
            if not SKIP_DIRS.intersection(path.parts):
                files.append(path)
    return files


def find_java(cls: str) -> Path | None:
    return next(JAVA_TESTS.rglob(f"{cls}.java"), None)


def find_python(name: str, files: list[Path]) -> Path | None:
    if "/" in name:
        path = ROOT / name
        return path if path.is_file() else None
    return next((f for f in files if f.name == name), None)


def check(ref: str, files: list[Path]) -> str | None:
    """None when ``ref`` is fine (or not a test reference); otherwise why it is not."""
    if match := JAVA_REF.match(ref):
        cls, method = match.groups()
        path = find_java(cls)
        if path is None:
            return f"no JUnit class {cls}"
        if method and not re.search(rf"\bvoid {re.escape(method)}\s*\(", path.read_text(encoding="utf-8")):
            return f"no test method {method} in {path.relative_to(ROOT).as_posix()}"
        return None
    if match := PYTHON_REF.match(ref):
        name, test = match.groups()
        path = find_python(name, files)
        if path is None:
            return f"no file {name}"
        if test and not re.search(rf"\bdef {re.escape(test)}\s*\(", path.read_text(encoding="utf-8")):
            return f"no test {test} in {path.relative_to(ROOT).as_posix()}"
        return None
    return None


def main() -> int:
    refs = sorted(set(re.findall(r"`([^`\s]+)`", DOC.read_text(encoding="utf-8"))))
    files = python_files()
    problems = [(ref, why) for ref in refs if (why := check(ref, files))]
    checked = sum(1 for ref in refs if JAVA_REF.match(ref) or PYTHON_REF.match(ref))
    for ref, why in problems:
        print(f"MISSING  {ref}: {why}")
    if problems:
        print(f"{len(problems)} of {checked} test names in {DOC.relative_to(ROOT).as_posix()} do not exist.")
        return 1
    print(f"OK: all {checked} test names in {DOC.relative_to(ROOT).as_posix()} exist.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
