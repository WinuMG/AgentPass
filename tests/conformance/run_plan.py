"""Runs the whole OpenID Basic OP plan against AgentPass without a person, and writes the results.

It does what README.md ("Each run") describes by hand: makes a test user, an admin and the two clients in the
conformance AgentPass, creates the plan in the suite, opens every address the suite asks for in a real Chrome, logs in,
allows, and uploads the screenshots some modules want. A person still has to look at those screenshots: the suite marks
such modules REVIEW.

    uv run --group browser python tests/conformance/run_plan.py \\
        --admin-sql "docker exec -i <postgres> psql -U agentpass -d agentpass_conformance"

The suite, the proxy and AgentPass must be running (README.md). Results go to tests/conformance/final/results.md and
the screenshots to final/screenshots/; the suite's own export, which holds tokens and codes, goes to final/raw/
(git-ignored).
"""

from __future__ import annotations

import argparse
import base64
import json
import secrets
import shlex
import subprocess
import sys
import time
import zipfile
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

import httpx
from playwright.sync_api import Browser as Chrome
from playwright.sync_api import Page, sync_playwright

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
from agentpass_demo import Account, Browser, body_of, problem  # noqa: E402

PLAN = "oidcc-basic-certification-test-plan"
VARIANT = {"server_metadata": "discovery", "client_registration": "static_client"}
ALIAS = "agentpass"
FINAL = Path(__file__).parent / "final"
MODULE_SECONDS = 150


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--suite", default="https://localhost.emobix.co.uk:8443")
    parser.add_argument("--issuer", default="https://host.docker.internal:9443", help="as the suite sees AgentPass")
    parser.add_argument("--direct", default="http://localhost:8091", help="AgentPass without the proxy, for the set-up")
    parser.add_argument("--admin-sql", required=True, help="a command that runs SQL from its input on that database")
    parser.add_argument("--only", default="", help="run only modules whose name contains this")
    args = parser.parse_args()

    user = Account(f"conformance-{secrets.token_hex(3)}@example.com", secrets.token_urlsafe(18))
    clients = [make_client(args, user, number) for number in (1, 2)]
    # The suite's certificate is self-made and local.
    suite = httpx.Client(base_url=args.suite, verify=False, timeout=60)
    config = {
        "alias": ALIAS,
        "description": "AgentPass, final run",
        "server": {"discoveryUrl": f"{args.issuer}/.well-known/openid-configuration"},
        "client": clients[0],
        "client2": clients[1],
        # client_secret_post is one of the plan's own modules
        "client_secret_post": clients[0],
    }
    created = suite.post("/api/plan", params={"planName": PLAN, "variant": json.dumps(VARIANT)}, json=config)
    if created.status_code != 201:
        print(f"The suite refused the plan: {created.text[:500]}", file=sys.stderr)
        return 2
    plan = created.json()
    modules = [module for module in plan["modules"] if args.only in module["testModule"]]
    print(f"plan {plan['id']}: {len(modules)} modules")

    rows = []
    with sync_playwright() as playwright:
        chrome = playwright.chromium.launch(
            channel="chrome", headless=True, args=["--host-resolver-rules=MAP host.docker.internal 127.0.0.1"]
        )
        for module in modules:
            rows.append(run_module(suite, chrome, plan["id"], module, user, args.issuer))
            print(f"{rows[-1]['result']:<9} {rows[-1]['name']}  {rows[-1]['notes'][:150]}", flush=True)
        chrome.close()
    version = suite.get("/api/server").json().get("version", "unknown")
    write_results(rows, version, args.only)
    export(suite, plan["id"])
    failed = [row for row in rows if row["result"] not in ("PASSED", "WARNING", "REVIEW", "SKIPPED")]
    return 1 if failed else 0


def make_client(args: argparse.Namespace, user: Account, number: int) -> dict[str, str]:
    """One confidential app without "Require PKCE" (the Basic plan sends none), made by an admin."""
    with Browser(args.direct) as browser:
        if number == 1:
            browser.signup(user)
        admin = Account(f"admin-{secrets.token_hex(3)}@example.com", secrets.token_urlsafe(18))
        browser.signup(admin)
        sql = f"insert into user_roles (user_id, role) select id, 'ADMIN' from users where email = '{admin.email}';\n"
        subprocess.run(shlex.split(args.admin_sql), input=sql, text=True, check=True, capture_output=True)
        browser.login(admin)
        browser.turn_on_totp()
        client_id = f"conformance-client-{number}-{secrets.token_hex(3)}"
        made = browser.post(
            "/admin/api/clients",
            {
                "id": client_id,
                "name": f"Conformance client {number}",
                "type": "confidential",
                "redirectUris": [f"{args.suite}/test/a/{ALIAS}/callback"],
                "allowedScopes": ["openid", "profile", "email"],
                "grantTypes": ["authorization_code", "refresh_token"],
                "requirePkce": False,
            },
        )
        if made.status_code != 201:
            raise SystemExit(f"registering {client_id} failed: {problem(made)} {body_of(made).get('errors', '')}")
        return {"client_id": client_id, "client_secret": body_of(made)["clientSecret"]}


def run_module(
    suite: httpx.Client, chrome: Chrome, plan_id: str, module: dict[str, Any], user: Account, issuer: str
) -> dict[str, str]:
    name = module["testModule"]
    params = {"test": name, "plan": plan_id}
    if module.get("variant"):
        params["variant"] = json.dumps(module["variant"])
    test_id = suite.post("/api/runner", params=params).json()["id"]
    # A browser of its own: whether the user is already logged in is what several modules are about.
    context = chrome.new_context(ignore_https_errors=True, viewport={"width": 900, "height": 700})
    page = context.new_page()
    picture = b""
    visited: set[str] = set()
    until = time.monotonic() + MODULE_SECONDS
    while time.monotonic() < until:
        info = suite.get(f"/api/info/{test_id}").json()
        if info.get("status") in ("FINISHED", "INTERRUPTED"):
            break
        if info.get("status") == "CONFIGURED":
            suite.post(f"/api/runner/{test_id}")
        status = suite.get(f"/api/runner/browser/{test_id}")
        waiting = [url for url in status.json().get("urls", []) if url not in visited] if status.is_success else []
        for url in waiting:
            visited.add(url)
            suite.post(f"/api/runner/browser/{test_id}/visit", params={"url": url})
            picture = visit(page, url, user, issuer) or picture
        if not waiting:
            upload_pictures(suite, test_id, picture, name)
            time.sleep(0.5)
    context.close()
    info = suite.get(f"/api/info/{test_id}").json()
    log = suite.get(f"/api/log/{test_id}").json()
    notes = [f"{e.get('src')}: {e.get('msg')}" for e in log if e.get("result") in ("FAILURE", "WARNING")]
    result = info.get("result") or info.get("status") or "UNKNOWN"
    return {"name": name, "result": result, "notes": "; ".join(dict.fromkeys(notes))}


def visit(page: Page, url: str, user: Account, issuer: str) -> bytes:
    """Does what a user would do with this address. Returns a picture of the first AgentPass page it showed."""
    page.goto(url, wait_until="networkidle")
    picture = page.screenshot() if page.url.startswith(issuer) else b""
    for _ in range(4):
        if not page.url.startswith(issuer):
            page.wait_for_load_state("networkidle")
            break
        before = page.url
        if "/login" in page.url:
            page.get_by_label("Email").fill(user.email)
            page.get_by_label("Password", exact=True).fill(user.password)
            page.get_by_role("button", name="Log in", exact=True).click()
        elif "/consent" in page.url:
            page.get_by_role("button", name="Allow", exact=True).click()
        else:
            break  # an error page of AgentPass's own: nothing to do but look at it
        page.wait_for_url(lambda now, old=before: now != old, timeout=15_000)
        page.wait_for_load_state("networkidle")
    return picture


def upload_pictures(suite: httpx.Client, test_id: str, picture: bytes, name: str) -> None:
    if not picture:
        return
    for entry in suite.get(f"/api/log/{test_id}").json():
        if entry.get("upload") and not entry.get("img"):
            folder = FINAL / "screenshots"
            folder.mkdir(parents=True, exist_ok=True)
            (folder / f"{name}.png").write_bytes(picture)
            data = "data:image/png;base64," + base64.b64encode(picture).decode()
            suite.post(
                f"/api/log/{test_id}/images/{entry['upload']}", content=data, headers={"Content-Type": "text/plain"}
            )


def write_results(rows: list[dict[str, str]], version: str, only: str) -> None:
    counts: dict[str, int] = {}
    for row in rows:
        counts[row["result"]] = counts.get(row["result"], 0) + 1
    lines = [
        "# OpenID Basic OP conformance: final run",
        "",
        f"- Date: {datetime.now(UTC):%Y-%m-%d %H:%M} UTC, by `tests/conformance/run_plan.py`",
        f"- Suite version: {version}, plan `{PLAN}` (discovery, static clients)",
        f"- Modules: {len(rows)}. " + ", ".join(f"{name} {count}" for name, count in sorted(counts.items())),
        "",
        "| Module | Result | Failures and warnings the suite reported |",
        "|---|---|---|",
    ]
    lines += [f"| `{row['name']}` | {row['result']} | {row['notes'].replace('|', '/')} |" for row in rows]
    FINAL.mkdir(exist_ok=True)
    (FINAL / ("partial.md" if only else "results.md")).write_text(
        "\n".join(lines) + "\n", encoding="utf-8", newline="\n"
    )


def export(suite: httpx.Client, plan_id: str) -> None:
    raw = FINAL / "raw"
    raw.mkdir(parents=True, exist_ok=True)
    target = raw / f"{plan_id}.zip"
    with suite.stream("GET", f"/api/plan/export/{plan_id}") as answer, target.open("wb") as file:
        for chunk in answer.iter_bytes():
            file.write(chunk)
    print(f"export: {target.name}, {'readable' if zipfile.is_zipfile(target) else 'NOT a zip'}")


if __name__ == "__main__":
    sys.exit(main())
