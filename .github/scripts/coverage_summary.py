"""Prints JaCoCo line coverage per package as Markdown, for the CI run's summary page.

    python3 .github/scripts/coverage_summary.py server/target/site/jacoco/jacoco.csv >> "$GITHUB_STEP_SUMMARY"
"""

from __future__ import annotations

import csv
import sys


def main(path: str) -> None:
    totals: dict[str, list[int]] = {}
    with open(path, encoding="utf-8") as report:
        for row in csv.DictReader(report):
            counts = totals.setdefault(row["PACKAGE"], [0, 0])
            counts[0] += int(row["LINE_COVERED"])
            counts[1] += int(row["LINE_MISSED"])
    covered = sum(c for c, _ in totals.values())
    missed = sum(m for _, m in totals.values())
    print(f"## Line coverage: {100 * covered / (covered + missed):.1f}%")
    print()
    print("| Package | Lines |")
    print("|---|---|")
    for name, (c, m) in sorted(totals.items()):
        print(f"| {name} | {100 * c / (c + m):.1f}% |")


if __name__ == "__main__":
    main(sys.argv[1])
