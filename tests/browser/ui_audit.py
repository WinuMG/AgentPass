"""Looks at the open page as people see it: on a phone and a desktop, in light and dark. It names every accessibility
problem that axe-core calls serious or critical, and a page that is wider than the screen.

axe-core is a development package of the user pages: run `npm ci` in server/src/main/frontend once. page.evaluate goes
around the page's Content-Security-Policy, so the policy stays as strict as in production.
"""

from __future__ import annotations

from functools import cache
from pathlib import Path

from playwright.sync_api import Page

AXE = Path(__file__).parents[2] / "server/src/main/frontend/node_modules/axe-core/axe.min.js"
RULES = ["wcag2a", "wcag2aa", "wcag21a", "wcag21aa", "wcag22aa", "best-practice"]
SIZES = {"phone": (375, 812), "desktop": (1280, 900)}


@cache
def axe_source() -> str:
    assert AXE.is_file(), "axe-core is missing: run npm ci in server/src/main/frontend"
    return AXE.read_text(encoding="utf-8")


def problems_of(page: Page, name: str, screenshots: Path) -> list[str]:
    """Every problem of the page that is open now. Leaves the page as it was: same size, light colours."""
    before = page.viewport_size
    problems = []
    for size, (width, height) in SIZES.items():
        page.set_viewport_size({"width": width, "height": height})
        for scheme in ("light", "dark"):
            page.emulate_media(color_scheme=scheme, reduced_motion="reduce")
            page.wait_for_timeout(250)  # colours fade from light to dark
            page.screenshot(path=screenshots / f"{name}-{size}-{scheme}.png", full_page=True)
            page.evaluate(f"{axe_source()};0")
            found = page.evaluate("rules => axe.run(document, { runOnly: rules })", RULES)
            for rule in found["violations"]:
                if rule["impact"] in ("serious", "critical"):
                    where = "; ".join(str(node["target"]) for node in rule["nodes"][:3])
                    problems.append(f"{name}, {size}, {scheme}: {rule['help']} ({rule['id']}) at {where}")
        extra = page.evaluate("document.documentElement.scrollWidth - window.innerWidth")
        if extra > 0:
            problems.append(f"{name}, {size}: {extra}px too wide")
    page.emulate_media(color_scheme="light", reduced_motion="no-preference")
    if before is not None:
        page.set_viewport_size(before)
    return problems
