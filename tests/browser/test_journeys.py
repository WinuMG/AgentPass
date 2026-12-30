"""The people's side of AgentPass, end to end, in a real browser. The tests run in this order and build on each other,
like the days of one user."""

from __future__ import annotations

import base64
import json
import re
import secrets
import time
from collections.abc import Callable, Iterator
from contextlib import contextmanager, suppress
from datetime import date, datetime, timedelta
from pathlib import Path
from typing import Any
from urllib.parse import urlencode

import httpx
import pyotp
import pytest
from playwright.sync_api import Error as PlaywrightError
from playwright.sync_api import Page, expect
from ui_audit import problems_of

from agentpass_demo import (
    ACCESS_TOKEN_TYPE,
    CIBA_GRANT,
    MEDIBOT_REDIRECT,
    RESOURCE,
    TOKEN_EXCHANGE,
    Account,
    DemoError,
    SeedState,
    body_of,
    pkce_pair,
    query_of,
    token,
    tool_call,
    tool_result,
)

PASSWORD = "a long enough password 2026"
APP_CALLBACK = "http://localhost:3000/callback"
LOGIN_SCOPE = "openid email doctors:read appointments:book medicine:order records:read"
BOOKING_POLICY = "A person approves every booking"
SIZES = {"phone": (375, 812), "tablet": (768, 1024), "desktop": (1280, 900)}
RUN = secrets.token_hex(3)
BUTTONS_OUT_OF_VIEW = """[...document.querySelectorAll('.table-wrap .row-actions .button')].filter((button) => {
  const table = button.closest('.table-wrap').getBoundingClientRect()
  const place = button.getBoundingClientRect()
  return place.right > table.right || place.left < table.left
}).length"""


class Story:
    """What one test leaves for the next."""

    user = f"dilani-{RUN}@example.com"
    user_page: Page
    user_totp = ""
    admin_page: Page
    app: tuple[str, str]
    agent: tuple[str, str]
    agent_name = f"HelperBot {RUN}"
    login: dict[str, Any]


story = Story()


@pytest.fixture(scope="module")
def http() -> Any:
    with httpx.Client(timeout=20.0, follow_redirects=False) as client:
        yield client


@pytest.fixture(autouse=True)
def no_page_errors() -> Any:
    yield
    for name in ("user_page", "admin_page"):
        page = getattr(story, name, None)
        if page is not None:
            assert page.problems == [], f"{name} had script errors"


# People


def test_01_a_new_user_signs_up_logs_in_and_out(new_person: Callable[[], Page], seed: SeedState) -> None:
    page = story.user_page = new_person()
    page.goto(f"{seed.issuer}/signup")
    page.get_by_label("Email").fill(story.user)
    page.get_by_label("Password", exact=True).fill(PASSWORD)
    page.get_by_label("Confirm password").fill("something else entirely")
    page.get_by_role("button", name="Create").click()
    expect(page.get_by_text(re.compile("match", re.I)).first).to_be_visible()

    page.get_by_label("Confirm password").fill(PASSWORD)
    page.get_by_role("button", name="Create").click()
    page.wait_for_url(re.compile("/(login|account)"))
    if "/login" in page.url:
        password_login(page, story.user, PASSWORD)
    expect(page.get_by_role("heading", name="Overview")).to_be_visible()

    page.get_by_role("button", name="Log out").click()
    page.wait_for_url(re.compile("/login"))
    for address in ("/account", "/"):  # logged out, and the bare address people type first
        page.goto(f"{seed.issuer}{address}")
        page.wait_for_url(re.compile("/login"))


def test_02_a_wrong_password_says_so_and_nothing_more(seed: SeedState) -> None:
    page = story.user_page
    page.goto(f"{seed.issuer}/login")
    answers = []
    for email in (story.user, f"nobody-{RUN}@example.com"):
        page.get_by_label("Email").fill(email)
        page.get_by_label("Password", exact=True).fill("not the password at all")
        page.get_by_role("button", name="Log in", exact=True).click()
        alert = page.get_by_role("alert")
        expect(alert).to_be_visible()
        answers.append(alert.inner_text())
        page.reload()
    assert answers[0] == answers[1], "the answer tells whether the account exists"


def test_03_a_passkey_is_added_and_logs_in_without_a_password(seed: SeedState) -> None:
    page = story.user_page
    page.goto(f"{seed.issuer}/login")
    password_login(page, story.user, PASSWORD)
    page.get_by_label("Name (optional)").fill("Test phone")
    with touching(page):
        page.get_by_role("button", name="Add a passkey").click()
        expect(page.get_by_text("Test phone", exact=True)).to_be_visible()

    page.get_by_role("button", name="Log out").click()
    page.wait_for_url(re.compile("/login"))
    page.get_by_role("button", name=re.compile("passkey", re.I)).click()
    with touching(page):
        page.wait_for_url(re.compile("/account"))
    expect(page.get_by_text("last used")).to_be_visible()


def test_04_two_step_login_is_turned_on_and_then_asked_for(seed: SeedState) -> None:
    page = story.user_page
    page.get_by_role("link", name="Turn on").click()
    expect(page.get_by_alt_text(re.compile("QR code"))).to_be_visible()
    secret = page.locator("code.secret").inner_text().replace(" ", "")
    first = pyotp.TOTP(secret).now()
    page.get_by_label("Code from the app").fill(first)
    page.get_by_role("button", name="Turn on").click()
    expect(page.get_by_text("2-step verification is on")).to_be_visible()
    story.user_totp = secret

    page.get_by_role("button", name="Log out").click()
    page.wait_for_url(re.compile("/login"))
    password_login(page, story.user, PASSWORD, wait=False)
    page.wait_for_url(re.compile("/mfa"))
    # Half logged in is not logged in.
    assert page.request.get(f"{seed.issuer}/api/account").status == 401
    page.get_by_label("Code").fill(first)  # used a moment ago: each code works once
    page.get_by_role("button", name=re.compile("Verify|Continue|Log in")).click()
    expect(page.get_by_role("alert")).to_be_visible()
    page.get_by_label("Code").fill(next_code(secret, first))
    page.get_by_role("button", name=re.compile("Verify|Continue|Log in")).click()
    page.wait_for_url(re.compile("/account"))


# The admin


def test_05_the_admin_reaches_the_console_through_the_login_page(
    new_person: Callable[[], Page], seed: SeedState, console_url: str
) -> None:
    page = story.admin_page = new_person()
    console_login(page, console_url, seed.admin, seed.admin_totp_secret)
    # A page address of the console works on its own, and so do back and forward.
    page.goto(f"{console_url}/audit")
    expect(page.get_by_role("heading", name="Audit log")).to_be_visible()
    page.get_by_role("link", name="Apps").click()
    expect(page.get_by_role("heading", name="Apps", exact=True)).to_be_visible()
    page.go_back()
    expect(page.get_by_role("heading", name="Audit log")).to_be_visible()


def test_06_a_normal_user_is_kept_out_of_the_console(seed: SeedState, console_url: str) -> None:
    page = story.user_page
    page.goto(f"{console_url}/")
    expect(page.get_by_role("heading", name="Your account cannot use the console")).to_be_visible()
    assert page.request.get(f"{seed.issuer}/admin/api/users").status == 403


def test_07_the_admin_registers_and_edits_an_app(console_url: str) -> None:
    page = story.admin_page
    page.goto(f"{console_url}/apps/new")
    page.get_by_label("Client id (optional)").fill(f"clinic-{RUN}")
    page.get_by_label("Name", exact=True).fill("Clinic app")
    page.get_by_label("Redirect URIs").fill("http://clinic.example/callback")
    for scope in ("openid", "email"):
        check(page, scope)
    for grant in ("authorization_code", "refresh_token"):
        check(page, grant)
    page.get_by_role("button", name="Create").click()
    expect(page.locator(".field-error").first).to_be_visible()  # http is only for localhost
    page.get_by_label("Redirect URIs").fill(APP_CALLBACK)
    page.get_by_role("button", name="Create").click()
    story.app = (f"clinic-{RUN}", secret_shown_once(page))
    page.get_by_role("button", name="I have saved it").click()

    page.goto(f"{console_url}/apps/clinic-{RUN}/edit")
    page.get_by_label("Name", exact=True).fill(f"Clinic portal {RUN}")
    page.get_by_role("button", name=re.compile("Save")).click()
    page.goto(f"{console_url}/apps")
    expect(page.get_by_text(f"Clinic portal {RUN}")).to_be_visible()


def test_08_the_admin_registers_an_agent(console_url: str) -> None:
    page = story.admin_page
    page.goto(f"{console_url}/agents/new")
    page.get_by_label("Name", exact=True).fill(story.agent_name)
    page.get_by_label("Owner (search by email)").fill(story.user)
    page.get_by_role("list", name="Matching accounts").get_by_role("button").first.click()
    allowed = page.get_by_role("group", name=re.compile("Allowed scopes"))
    for scope in (*LOGIN_SCOPE.split(), "payments:write"):
        allowed.locator("label", has=page.get_by_text(scope, exact=True)).get_by_role("checkbox").check()
    risky = page.get_by_role("group", name=re.compile("Risky scopes"))
    risky.locator("label", has=page.get_by_text("payments:write", exact=True)).get_by_role("checkbox").check()
    page.get_by_label("Redirect URIs").fill(MEDIBOT_REDIRECT)
    page.get_by_role("button", name="Register agent").click()
    secret = secret_shown_once(page)
    client_id = page.locator(".secret-once code").first.inner_text()
    story.agent = (client_id, secret)
    page.get_by_role("button", name="I have saved it").click()
    expect(page.get_by_text(story.agent_name)).to_be_visible()


# Apps and agents


def test_09_an_app_logs_the_user_in_and_refresh_tokens_rotate(
    seed: SeedState, http: httpx.Client, screenshots: Path
) -> None:
    page, issuer = story.user_page, seed.issuer
    look_at_consent(page, issuer, story.app[0], APP_CALLBACK, "openid email", "consent-app", screenshots)
    code, verifier, nonce = login_to(
        page, issuer, story.app[0], APP_CALLBACK, "openid email", f"Allow Clinic portal {RUN}?"
    )
    form = {"grant_type": "authorization_code", "code": code, "redirect_uri": APP_CALLBACK}
    first = token(http, issuer, story.app, {**form, "code_verifier": verifier})
    claims = jwt_part(first["id_token"], 1)
    assert claims["nonce"] == nonce and claims["iss"] == issuer and claims["aud"] == story.app[0]
    who = http.get(f"{issuer}/userinfo", headers={"Authorization": f"Bearer {first['access_token']}"})
    assert who.json()["email"] == story.user

    second = token(http, issuer, story.app, refresh(first))
    assert second["refresh_token"] != first["refresh_token"]
    # The old one again: treated as stolen, so the whole family ends, the good one too.
    for stolen in (first, second):
        again = http.post(f"{issuer}/token", data=refresh(stolen), auth=story.app)
        assert (again.status_code, again.json()["error"]) == (400, "invalid_grant")
    who = http.get(f"{issuer}/userinfo", headers={"Authorization": f"Bearer {second['access_token']}"})
    assert who.status_code == 401


def test_10_the_user_says_no_to_an_app(seed: SeedState) -> None:
    page = story.user_page
    page.goto(authorize_url(seed.issuer, story.app[0], APP_CALLBACK, "openid email", prompt="consent")[0])
    page.get_by_role("button", name="Deny").click()
    page.wait_for_url(re.compile(re.escape(APP_CALLBACK)))
    assert query_of(page.url)["error"] == "access_denied"


def test_11_the_user_allows_an_agent_and_it_books_and_orders(
    seed: SeedState, http: httpx.Client, mcp_url: str, screenshots: Path
) -> None:
    agent = (story.agent[0], MEDIBOT_REDIRECT, LOGIN_SCOPE)
    look_at_consent(story.user_page, seed.issuer, *agent, "consent-agent", screenshots)
    title = f"Allow {story.agent_name} to act for you?"
    code, verifier, _ = login_to(story.user_page, seed.issuer, story.agent[0], MEDIBOT_REDIRECT, LOGIN_SCOPE, title)
    story.login = token(
        http,
        seed.issuer,
        story.agent,
        {
            "grant_type": "authorization_code",
            "code": code,
            "redirect_uri": MEDIBOT_REDIRECT,
            "code_verifier": verifier,
        },
    )
    doctors = tool_result(tool_call(http, mcp_url, delegated(http, seed, "doctors:read"), "search_doctors", {}))
    assert doctors
    with pytest.raises(DemoError, match="invalid_scope|consent"):
        delegated(http, seed, "payments:write")  # risky: never by exchange
    order = order_medicine(http, seed, mcp_url)
    assert order["status"] == "awaiting_payment"


def test_12_a_payment_waits_for_the_passkey_and_pays_once(
    seed: SeedState, http: httpx.Client, mcp_url: str, screenshots: Path
) -> None:
    order = order_medicine(http, seed, mcp_url)
    ticket = ask_to_pay(http, seed, order)
    assert poll(http, seed, ticket).json()["error"] == "authorization_pending"

    page = story.user_page
    page.set_viewport_size({"width": 375, "height": 812})
    page.goto(f"{seed.issuer}/approve")
    request = page.get_by_role("link", name=re.compile(re.escape(message_for(order)))).first
    expect(request).to_be_visible()
    problems = problems_of(page, "approve-list", screenshots)
    request.click()
    # The exact amount, payee and order number, each in its own place.
    expect(page.get_by_text(f"LKR {order['total_lkr']:,}", exact=True)).to_be_visible()
    expect(page.locator(".payee")).to_have_text(f"to {order['payee']}")
    expect(page.get_by_text(order["id"], exact=True)).to_be_visible()
    for name in ("Approve with passkey", "Deny"):
        expect(page.get_by_role("button", name=name)).to_be_in_viewport(ratio=1)
    problems += problems_of(page, "approve-detail", screenshots)
    assert not problems, "\n".join(problems)
    page.get_by_role("button", name="Approve with passkey").click()
    assert "access_token" not in poll(http, seed, ticket).json(), "approved before the finger touched the sensor"
    page.reload()  # Chrome's virtual sensor ignores a finger that comes after the question
    with touching(page):
        page.get_by_role("button", name="Approve with passkey").click()
        expect(page.get_by_role("heading", name="Approved")).to_be_visible()
    page.set_viewport_size({"width": 1280, "height": 900})

    paid_with = poll(http, seed, ticket).json()["access_token"]
    replay = poll(http, seed, ticket)
    assert replay.status_code == 400, "one approval gave two tokens"
    other = order_medicine(http, seed, mcp_url)
    wrong = {"order_id": other["id"], "amount": other["total_lkr"], "payee": other["payee"]}
    with pytest.raises(DemoError):
        tool_result(tool_call(http, mcp_url, paid_with, "pay", wrong))
    right = {"order_id": order["id"], "amount": order["total_lkr"], "payee": order["payee"]}
    assert "paid" in json.dumps(tool_result(tool_call(http, mcp_url, paid_with, "pay", right)))
    with pytest.raises(DemoError):
        tool_result(tool_call(http, mcp_url, paid_with, "pay", right))


def test_13_a_denied_payment_gives_no_token(seed: SeedState, http: httpx.Client, mcp_url: str) -> None:
    order = order_medicine(http, seed, mcp_url)
    ticket = ask_to_pay(http, seed, order)
    page = story.user_page
    page.goto(f"{seed.issuer}/approve")
    page.get_by_role("link", name=re.compile(re.escape(message_for(order)))).first.click()
    page.get_by_role("button", name="Deny").click()
    expect(page.get_by_role("heading", name="Denied")).to_be_visible()
    assert poll(http, seed, ticket).json()["error"] == "access_denied"


def test_14_somebody_elses_record_is_refused(seed: SeedState, http: httpx.Client, mcp_url: str) -> None:
    answer = tool_call(
        http, mcp_url, delegated(http, seed, "records:read"), "get_patient_record", {"patient_id": seed.nimal.user_id}
    )
    assert answer.status_code == 403


def test_15_revoking_the_agent_stops_it(seed: SeedState, http: httpx.Client) -> None:
    page = story.user_page
    page.goto(f"{seed.issuer}/account/agents")
    page.get_by_role("button", name=f"Revoke {story.agent_name}").click()
    page.get_by_role("button", name=re.compile("^(Yes|Revoke)")).first.click()
    expect(page.get_by_text(f"{story.agent_name} can no longer act for you.")).to_be_visible()
    with pytest.raises(DemoError):
        delegated(http, seed, "doctors:read")


# What the admin sees


def test_16_every_step_is_in_the_audit_log(seed: SeedState, console_url: str) -> None:
    page = story.admin_page
    user_id = page.request.get(f"{seed.issuer}/admin/api/users", params={"search": story.user}).json()["items"][0]["id"]
    rows: list[dict[str, Any]] = []
    for number in range(5):
        found = page.request.get(
            f"{seed.issuer}/admin/api/audit", params={"userId": user_id, "size": "100", "page": str(number)}
        ).json()
        rows += found["items"]
        if len(rows) >= found["total"]:
            break
    seen = {row["type"] for row in rows}
    expected = {
        "user.registered",
        "login.success",
        "login.failure",
        "passkey.registered",
        "totp.enabled",
        "token.issued",
        "refresh_token.reuse_detected",
        "consent.granted",
        "token.exchanged",
        "token.exchange_denied",
        "ciba.requested",
        "ciba.approved",
        "ciba.denied",
        "mcp.access_granted",
        "mcp.access_denied",
        "consent.revoked",
    }
    assert expected <= seen, f"missing: {expected - seen}"
    assert all(row["correlationId"] for row in rows)
    assert PASSWORD not in json.dumps(rows) and story.user_totp not in json.dumps(rows)

    page.goto(f"{console_url}/audit?userId={user_id}&type=mcp.access_denied")
    page.get_by_role("button", name=re.compile("^Details of")).first.click()
    panel = page.get_by_role("complementary")
    expect(panel.get_by_text("get_patient_record")).to_be_visible()
    page.keyboard.press("Escape")
    expect(panel).to_have_count(0)


def test_17_every_page_fits_a_phone_a_tablet_and_a_desktop(
    new_person: Callable[[], Page], seed: SeedState, console_url: str, screenshots: Path
) -> None:
    users = [f"{seed.issuer}{path}" for path in ("/account", "/account/agents", "/account/totp", "/approve")]
    admins = [f"{console_url}/{path}" for path in ("", "users", "apps", "apps/new", "agents", "agents/new")]
    admins += [f"{console_url}/{path}" for path in ("consents", "audit", f"apps/clinic-{RUN}/edit")]
    agent = story.admin_page.request.get(f"{seed.issuer}/admin/api/agents").json()[0]
    new_pages = ("policies", "policies/new", "playground", "security", f"agents/{agent['id']}")
    admins += [f"{console_url}/{path}" for path in new_pages]
    guests = [f"{seed.issuer}{path}" for path in ("/login", "/signup", "/oauth/error?error=x", "/no-such-page")]
    problems = []
    for page, addresses in ((story.user_page, users), (story.admin_page, admins), (new_person(), guests)):
        for address in addresses:
            name = re.sub(r"\W+", "-", address.split("//")[1].split("/", 1)[1]).strip("-")
            problems += problems_in_every_size(page, address, name, screenshots)
    assert not problems, "\n".join(problems)


def test_18_the_admin_disables_and_deletes_accounts(
    new_person: Callable[[], Page], seed: SeedState, console_url: str
) -> None:
    person = new_person()
    email = f"leaver-{RUN}@example.com"
    sign_up(person, seed.issuer, email)

    page = story.admin_page
    page.goto(f"{console_url}/users")
    page.get_by_placeholder("name@example.com").fill(email)
    page.get_by_role("button", name=f"Disable {email}").click()
    say_yes(page, "Disable")
    expect(page.get_by_role("button", name=f"Enable {email}")).to_be_visible()
    assert person.request.get(f"{seed.issuer}/api/account").status == 401
    page.get_by_role("button", name=f"Delete {email}").click()
    dialog = page.get_by_role("dialog")
    expect(dialog.get_by_role("button", name=re.compile("^Delete"))).to_be_disabled()
    dialog.get_by_role("textbox").fill(email)
    dialog.get_by_role("button", name=re.compile("^Delete")).click()
    expect(dialog).to_have_count(0)
    expect(page.get_by_role("button", name=f"Delete {email}")).to_have_count(0)

    # The user from before still owns an agent: refused, with a reason.
    page.get_by_placeholder("name@example.com").fill(story.user)
    page.get_by_role("button", name=f"Delete {story.user}").click()
    dialog.get_by_role("textbox").fill(story.user)
    dialog.get_by_role("button", name=re.compile("^Delete")).click()
    expect(dialog.get_by_role("alert")).to_contain_text("still owns")


def test_19_a_key_change_keeps_old_tokens_good(seed: SeedState, http: httpx.Client) -> None:
    issuer, page = seed.issuer, story.admin_page
    code, verifier, _ = login_to(story.user_page, issuer, story.app[0], APP_CALLBACK, "openid email", None)
    form = {"grant_type": "authorization_code", "code": code, "redirect_uri": APP_CALLBACK, "code_verifier": verifier}
    old = token(http, issuer, story.app, form)
    csrf = {"X-XSRF-TOKEN": next(c["value"] for c in page.context.cookies(issuer) if c["name"] == "XSRF-TOKEN")}
    assert page.request.post(f"{issuer}/admin/api/keys/rotate", headers=csrf).status == 201
    assert page.request.post(f"{issuer}/admin/api/keys/promote?force=true", headers=csrf).status == 200
    new = token(http, issuer, story.app, refresh(old))
    kids = {key["kid"] for key in http.get(f"{issuer}/jwks.json").json()["keys"]}
    assert jwt_part(old["access_token"], 0)["kid"] != jwt_part(new["access_token"], 0)["kid"]
    assert {jwt_part(t["access_token"], 0)["kid"] for t in (old, new)} <= kids
    for good in (old, new):
        who = http.get(f"{issuer}/userinfo", headers={"Authorization": f"Bearer {good['access_token']}"})
        assert who.status_code == 200


# The buttons the story so far did not press


def test_20_the_user_removes_a_passkey_and_turns_two_step_off(seed: SeedState) -> None:
    page = story.user_page
    page.goto(f"{seed.issuer}/account")
    page.get_by_role("button", name="Remove Test phone").click()
    say_yes(page, "Remove")
    expect(page.get_by_text('Passkey "Test phone" removed')).to_be_visible()
    expect(page.get_by_text("No passkeys yet.")).to_be_visible()

    page.get_by_role("button", name="Turn off", exact=True).click()
    code = page.get_by_label("Current code from your app")
    code.fill("000000")
    page.get_by_role("button", name="Turn off 2-step verification").click()
    expect(page.get_by_role("alert")).to_be_visible()
    code.fill(pyotp.TOTP(story.user_totp).now())
    page.get_by_role("button", name="Turn off 2-step verification").click()
    expect(page.get_by_text("2-step verification is off")).to_be_visible()

    page.get_by_role("button", name="Log out").click()
    page.wait_for_url(re.compile("/login"))
    password_login(page, story.user, PASSWORD)  # the password alone is enough again


def test_21_the_admin_enables_an_account_and_resets_its_two_step_login(
    new_person: Callable[[], Page], seed: SeedState, console_url: str
) -> None:
    person = new_person()
    email = f"lost-phone-{RUN}@example.com"
    sign_up(person, seed.issuer, email)
    person.get_by_role("link", name="Turn on").click()
    secret = person.locator("code.secret").inner_text().replace(" ", "")
    person.get_by_label("Code from the app").fill(pyotp.TOTP(secret).now())
    person.get_by_role("button", name="Turn on").click()
    expect(person.get_by_text("2-step verification is on")).to_be_visible()

    page = story.admin_page
    page.goto(f"{console_url}/users")
    page.get_by_placeholder("name@example.com").fill(email)
    page.get_by_role("button", name=f"Disable {email}").click()
    say_yes(page, "Disable")
    page.get_by_role("button", name=f"Enable {email}").click()
    say_yes(page, "Enable")
    expect(page.get_by_role("button", name=f"Disable {email}")).to_be_visible()
    page.get_by_role("button", name=f"Reset 2-step for {email}").click()
    say_yes(page, "Turn off 2-step")
    expect(page.get_by_role("button", name=f"Reset 2-step for {email}")).to_have_count(0)

    person.goto(f"{seed.issuer}/login")
    password_login(person, email, PASSWORD)  # straight in: enabled, and no code asked


def test_22_the_admin_stops_an_agent_in_every_way(seed: SeedState, http: httpx.Client, console_url: str) -> None:
    page, name = story.admin_page, story.agent_name

    def log_in_again(allow: str | None) -> None:
        code, verifier, _ = login_to(story.user_page, seed.issuer, story.agent[0], MEDIBOT_REDIRECT, LOGIN_SCOPE, allow)
        form = {"grant_type": "authorization_code", "code": code, "redirect_uri": MEDIBOT_REDIRECT}
        story.login = token(http, seed.issuer, story.agent, {**form, "code_verifier": verifier})

    log_in_again(f"Allow {name} to act for you?")
    own = {"grant_type": "client_credentials"}
    delegated(http, seed, "doctors:read")

    page.goto(f"{console_url}/agents")
    page.get_by_role("button", name=f"Suspend {name}").click()
    page.get_by_label("Reason").fill("Stopped by the browser test")
    say_yes(page, "Suspend")
    expect(page.get_by_text(f"{name} is suspended.")).to_be_visible()
    assert http.post(f"{seed.issuer}/token", data=own, auth=story.agent).status_code == 401
    page.get_by_role("button", name=f"Activate {name}").click()
    say_yes(page, "Activate")
    expect(page.get_by_text(f"{name} is active again.")).to_be_visible()
    # The login from before the suspension stays dead; a new one works, and the permission is still there.
    with pytest.raises(DemoError):
        delegated(http, seed, "doctors:read")
    log_in_again(None)
    delegated(http, seed, "doctors:read")

    old_secret = story.agent
    page.get_by_role("button", name=f"More for {name}").click()
    page.get_by_role("menuitem", name=f"Rotate secret of {name}").click()
    say_yes(page, "Make a new secret")
    story.agent = (story.agent[0], secret_shown_once(page))
    page.get_by_role("button", name="I have saved it").click()
    assert http.post(f"{seed.issuer}/token", data=own, auth=old_secret).status_code == 401
    delegated(http, seed, "doctors:read")

    page.goto(f"{console_url}/consents")
    page.get_by_role("button", name=f"Revoke {name} for {story.user}").click()
    say_yes(page, "Revoke")
    expect(page.get_by_text(f"{name} can no longer act for {story.user}.")).to_be_visible()
    with pytest.raises(DemoError):
        delegated(http, seed, "doctors:read")

    page.goto(f"{console_url}/agents")
    page.get_by_role("button", name=f"More for {name}").click()
    page.get_by_role("menuitem", name=f"Delete {name}").click()
    page.get_by_role("dialog").get_by_role("textbox").fill(story.agent[0])
    page.get_by_role("button", name="Delete agent").click()
    expect(page.get_by_text(f"{name} was deleted.")).to_be_visible()
    assert http.post(f"{seed.issuer}/token", data=own, auth=story.agent).status_code == 401


def test_23_the_admin_changes_an_apps_secret_and_deletes_the_app(
    seed: SeedState, http: httpx.Client, console_url: str
) -> None:
    page, name = story.admin_page, f"Clinic portal {RUN}"
    page.goto(f"{console_url}/apps")
    page.get_by_role("link", name=f"Edit {name}").click()
    page.get_by_role("button", name="Rotate secret").click()
    say_yes(page, "Make a new secret")
    new = (story.app[0], secret_shown_once(page))
    page.get_by_role("button", name="I have saved it").click()

    def answer(app: tuple[str, str]) -> str:
        form = {"grant_type": "refresh_token", "refresh_token": "not-a-real-token"}
        return http.post(f"{seed.issuer}/token", data=form, auth=app).json()["error"]

    assert answer(story.app) == "invalid_client"
    assert answer(new) == "invalid_grant"  # let in; only the token is wrong

    page.goto(f"{console_url}/apps")
    page.get_by_role("button", name=f"Delete {name}").click()
    page.get_by_role("dialog").get_by_role("textbox").fill(new[0])
    page.get_by_role("dialog").get_by_role("button", name=re.compile("^Delete")).click()
    expect(page.get_by_text(f"{name} ({new[0]}) was deleted.")).to_be_visible()
    assert answer(new) == "invalid_client"


def test_24_an_app_registers_itself_and_gives_its_token_back(
    seed: SeedState, http: httpx.Client, console_url: str
) -> None:
    name = f"Notebook {RUN}"
    asked = {
        "client_name": name,
        "application_type": "native",  # a program on the person's own computer: only those may use localhost
        "redirect_uris": [APP_CALLBACK],
        "token_endpoint_auth_method": "none",
        "scope": "openid email",
    }
    registered = http.post(f"{seed.issuer}/register", json=asked)
    assert registered.status_code == 201, registered.text
    client_id = registered.json()["client_id"]
    code, verifier, _ = login_to(
        story.user_page, seed.issuer, client_id, APP_CALLBACK, "openid email", f"Allow {name}?"
    )
    form = {
        "grant_type": "authorization_code",
        "code": code,
        "redirect_uri": APP_CALLBACK,
        "code_verifier": verifier,
        "client_id": client_id,
    }
    given = http.post(f"{seed.issuer}/token", data=form)
    assert given.status_code == 200, given.text
    bearer = {"Authorization": f"Bearer {given.json()['access_token']}"}
    assert http.post(f"{seed.issuer}/userinfo", headers=bearer).json()["email"] == story.user
    back = {"token": given.json()["access_token"], "client_id": client_id}
    assert http.post(f"{seed.issuer}/revoke", data=back).status_code == 200
    assert http.post(f"{seed.issuer}/userinfo", headers=bearer).status_code == 401

    page = story.admin_page
    page.goto(f"{console_url}/apps?source=dynamic")
    expect(page.get_by_text(client_id)).to_be_visible()


# Control while the agent works. The story's own agent is deleted, so these use MediBot from scripts/seed_demo.py.


def test_25_a_person_approves_the_exact_booking_when_a_policy_says_so(
    seed: SeedState, http: httpx.Client, mcp_url: str, console_url: str, screenshots: Path
) -> None:
    page, admin_page = story.user_page, story.admin_page
    story.agent, story.agent_name = (seed.agent_client_id, seed.agent_client_secret), "MediBot"
    allow = "Allow MediBot to act for you?"
    code, verifier, _ = login_to(page, seed.issuer, story.agent[0], MEDIBOT_REDIRECT, LOGIN_SCOPE, allow)
    form = {"grant_type": "authorization_code", "code": code, "redirect_uri": MEDIBOT_REDIRECT}
    story.login = token(http, seed.issuer, story.agent, {**form, "code_verifier": verifier})
    page.goto(f"{seed.issuer}/account")
    page.get_by_label("Name (optional)").fill("New phone")
    with touching(page):
        page.get_by_role("button", name="Add a passkey").click()
        expect(page.get_by_text("New phone", exact=True)).to_be_visible()
    slot, other_slot = free_slots(http, mcp_url, delegated(http, seed, "doctors:read"))

    assert playground_says(admin_page, console_url) == "Allowed"
    switch_booking_policy(admin_page, console_url)
    assert playground_says(admin_page, console_url) == "A person must approve it first"
    asked = body_of(tool_call(http, mcp_url, delegated(http, seed, "appointments:book"), "book_appointment", slot))
    refused = asked["result"]["structuredContent"]
    assert (asked["result"]["isError"], refused["error"]) == (True, "approval_required")
    booking = refused["operation"]
    assert booking["doctor_id"] == slot["doctor_id"] and booking["starts_at"].startswith(slot["date_time"])

    ticket = ask_to_book(http, seed, booking)
    page.set_viewport_size({"width": 375, "height": 812})
    page.goto(f"{seed.issuer}/approve")
    page.get_by_role("link", name=re.compile(re.escape(booking["doctor"]))).first.click()
    # The clinic's own words for the doctor and the time, each in its own place.
    expect(page.locator(".booking-doctor")).to_have_text(booking["doctor"])
    expect(page.locator(".asked .payee strong")).to_contain_text(str(booking["starts_at"][:4]))
    for name in ("Approve with passkey", "Deny"):
        expect(page.get_by_role("button", name=name)).to_be_in_viewport(ratio=1)
    problems = problems_of(page, "approve-booking", screenshots)
    assert not problems, "\n".join(problems)
    with touching(page):
        page.get_by_role("button", name="Approve with passkey").click()
        expect(page.get_by_role("heading", name="Approved")).to_be_visible()
    page.set_viewport_size({"width": 1280, "height": 900})

    approved = poll(http, seed, ticket).json()["access_token"]
    with pytest.raises(DemoError):
        tool_result(tool_call(http, mcp_url, approved, "book_appointment", other_slot))
    assert booking["doctor"] in json.dumps(tool_result(tool_call(http, mcp_url, approved, "book_appointment", slot)))
    with pytest.raises(DemoError):
        tool_result(tool_call(http, mcp_url, approved, "book_appointment", slot))

    switch_booking_policy(admin_page, console_url)
    assert playground_says(admin_page, console_url) == "Allowed"


def test_26_an_agent_over_its_limit_waits_and_the_admin_sees_it(
    seed: SeedState, http: httpx.Client, mcp_url: str, console_url: str
) -> None:
    page, reader = story.admin_page, delegated(http, seed, "doctors:read")

    def limit(calls: int) -> None:
        page.goto(f"{console_url}/agents/{seed.agent_id}")
        page.get_by_role("button", name="Change limit").click()
        page.get_by_role("dialog").get_by_label("Calls a minute").fill(str(calls))
        say_yes(page, "Save limit")
        expect(page.get_by_text(f"{calls} calls a minute", exact=True)).to_be_visible()

    limit(2)
    with pytest.raises(DemoError, match="Too many calls: try again"):
        for _ in range(5):  # a new minute can start in between
            tool_result(tool_call(http, mcp_url, reader, "search_doctors", {}))
    page.get_by_role("button", name="Refresh").click()
    expect(page.get_by_text("Limit reached", exact=True)).to_be_visible()
    limit(60)
    assert tool_result(tool_call(http, mcp_url, reader, "search_doctors", {}))

    page.goto(f"{console_url}/security?type=agent.limit_reached")
    row = page.get_by_role("row").filter(has_text="More than 2 calls in a minute").first
    expect(row).to_contain_text("MediBot")
    row.get_by_role("link").click()
    expect(page.get_by_role("complementary").get_by_text("search_doctors")).to_be_visible()


def test_27_a_developer_and_an_auditor_see_only_their_part(
    new_person: Callable[[], Page], seed: SeedState, console_url: str, screenshots: Path
) -> None:
    everything = ["Overview", "Users", "Apps", "Agents", "Policies", "Playground", "Permissions given"]
    everything += ["Security", "Audit log"]
    new_pages = ("policies", "playground", "security")
    people = (
        ("developer", seed.developer, seed.developer_totp_secret, ["Overview", "Agents"], ("", "agents", "agents/new")),
        (
            "auditor",
            seed.auditor,
            seed.auditor_totp_secret,
            everything,
            ("", "users", "apps", "agents", f"agents/{seed.agent_id}", "consents", *new_pages, "audit"),
        ),
    )
    problems = []
    for role, account, secret, menu, pages in people:
        assert account is not None, "run scripts/seed_demo.py again"
        page = new_person()
        console_login(page, console_url, account, secret)
        assert page.get_by_role("navigation", name="Console").get_by_role("link").all_inner_texts() == menu
        for path in pages:
            name = f"{role}-{path.split('/')[0] or 'overview'}{'-one' if path.count('/') else ''}"
            problems += problems_in_every_size(page, f"{console_url}/{path}", name, screenshots)
            changes = page.get_by_role("button", name=re.compile("^(Suspend|Disable|Delete|End|Revoke|Change)"))
            assert role == "developer" or changes.count() == 0, f"{name} offers a change"
        # An address typed by hand opens nothing either, and AgentPass itself refuses.
        page.goto(f"{console_url}/policies/new")
        expect(page.get_by_role("heading", name="Your role does not include this page")).to_be_visible()
        refused = "/admin/api/audit" if role == "developer" else "/admin/api/no-such-thing"
        assert page.request.get(f"{seed.issuer}{refused}").status in (403, 404)
        assert page.problems == [], f"the {role} had script errors"  # type: ignore[attr-defined]
        if role == "developer":
            assert page.request.get(f"{seed.issuer}/admin/api/agents").json() == []  # MediBot is Kasun's
            assert page.request.get(f"{seed.issuer}/admin/api/agents/{seed.agent_id}").status == 404
    assert not problems, "\n".join(problems)


# Helpers


def console_login(page: Page, console_url: str, account: Account, totp_secret: str) -> None:
    """Into the console through AgentPass's login page, with a 2-step code."""
    page.goto(f"{console_url}/")
    page.get_by_role("link", name="Open AgentPass login").click()
    page.wait_for_url(re.compile("/login"))
    password_login(page, account.email, account.password, wait=False)
    page.wait_for_url(re.compile("/mfa"))
    for _ in range(2):
        page.get_by_label("Code").fill(pyotp.TOTP(totp_secret).now())
        page.get_by_role("button", name=re.compile("Verify|Continue|Log in")).click()
        try:
            page.wait_for_url(re.compile("/console"), timeout=4000)
            break
        except Exception:
            time.sleep(30 - time.time() % 30 + 1)
    expect(page.get_by_role("heading", name="Overview")).to_be_visible()


def problems_in_every_size(page: Page, address: str, name: str, screenshots: Path) -> list[str]:
    """Opens the page on a phone, a tablet and a desktop, and says what does not fit or is hard to use."""
    problems = []
    for size, (width, height) in SIZES.items():
        page.set_viewport_size({"width": width, "height": height})
        page.goto(address)
        page.wait_for_load_state("networkidle")
        expect(page.get_by_role("heading", level=1)).to_be_visible()
        page.screenshot(path=screenshots / f"{name}-{size}.png", full_page=True)
        extra = page.evaluate("document.documentElement.scrollWidth - window.innerWidth")
        if extra > 0:
            problems.append(f"{name} on a {size}: {extra}px too wide")
        hidden = page.evaluate(BUTTONS_OUT_OF_VIEW) if size == "desktop" else 0
        if hidden:
            problems.append(f"{name} on a {size}: {hidden} buttons only after scrolling sideways")
    problems += problems_of(page, name, screenshots)
    page.set_viewport_size({"width": 1280, "height": 900})
    return problems


def switch_booking_policy(page: Page, console_url: str) -> None:
    """On when it is off, off when it is on, with the switch on the policy's page."""
    page.goto(f"{console_url}/policies")
    page.get_by_role("link", name=f"Change {BOOKING_POLICY}").click()
    page.get_by_role("switch", name="Switched on").click()
    page.get_by_role("button", name="Save policy").click()
    page.wait_for_url(re.compile("/policies$"))


def playground_says(page: Page, console_url: str) -> str:
    """What AgentPass would decide about a booking by MediBot now."""
    page.goto(f"{console_url}/playground")
    page.get_by_label("Agent", exact=True).select_option(label=f"MediBot ({story.agent[0]})")
    page.get_by_label("Action").select_option("book_appointment")
    page.get_by_role("button", name="Ask AgentPass").click()
    answer = page.locator("[aria-live] .badge")
    expect(answer).to_be_visible()
    return answer.inner_text()


def free_slots(http: httpx.Client, mcp_url: str, reader: str) -> list[dict[str, str]]:
    """Two free times of one doctor, as book_appointment wants them."""
    for days in range(1, 60):
        day = (date.today() + timedelta(days=days)).isoformat()
        asked = {"specialty": "cardiology", "date": day}
        for doctor in tool_result(tool_call(http, mcp_url, reader, "search_doctors", asked)):
            free = doctor.get("free_slots", [])
            if len(free) >= 2:
                return [{"doctor_id": doctor["id"], "date_time": f"{day}T{time_of_day}"} for time_of_day in free[:2]]
    raise AssertionError("no free cardiology slots in the next 60 days: restart the tool server")


def say_yes(page: Page, button: str) -> None:
    """Answers "Are you sure?" with the button that names what happens."""
    page.get_by_role("dialog").get_by_role("button", name=button, exact=True).click()


def sign_up(page: Page, issuer: str, email: str) -> None:
    page.goto(f"{issuer}/signup")
    page.get_by_label("Email").fill(email)
    page.get_by_label("Password", exact=True).fill(PASSWORD)
    page.get_by_label("Confirm password").fill(PASSWORD)
    page.get_by_role("button", name="Create").click()
    page.wait_for_url(re.compile("/(login|account)"))
    if "/login" in page.url:
        password_login(page, email, PASSWORD)


@contextmanager
def touching(page: Page) -> Iterator[None]:
    """The person holds a finger on the passkey sensor."""
    page.finger(True)  # type: ignore[attr-defined]
    try:
        yield
    finally:
        page.finger(False)  # type: ignore[attr-defined]


def password_login(page: Page, email: str, password: str, wait: bool = True) -> None:
    page.get_by_label("Email").fill(email)
    page.get_by_label("Password", exact=True).fill(password)
    page.get_by_role("button", name="Log in", exact=True).click()
    if wait:
        page.wait_for_url(re.compile("/account"))


def next_code(secret: str, used: str) -> str:
    totp = pyotp.TOTP(secret)
    while totp.now() == used:
        time.sleep(1)
    return totp.now()


def check(page: Page, text: str) -> None:
    page.locator("label.check", has=page.get_by_text(text, exact=True)).get_by_role("checkbox").check()


def secret_shown_once(page: Page) -> str:
    expect(page.get_by_role("heading", name=re.compile("Copy this secret now"))).to_be_visible()
    field = page.locator(".secret-once input")
    return field.input_value() if field.count() else page.locator(".secret-once code").last.inner_text()


def authorize_url(
    issuer: str, client_id: str, callback: str, scope: str, **extra: str
) -> tuple[str, str, dict[str, str]]:
    verifier, challenge = pkce_pair()
    asked = {
        "response_type": "code",
        "client_id": client_id,
        "redirect_uri": callback,
        "scope": scope,
        "state": secrets.token_urlsafe(12),
        "nonce": secrets.token_urlsafe(12),
        "code_challenge": challenge,
        "code_challenge_method": "S256",
        **extra,
    }
    return f"{issuer}/authorize?{urlencode(asked)}", verifier, asked


def login_to(
    page: Page, issuer: str, client_id: str, callback: str, scope: str, consent: str | None
) -> tuple[str, str, str]:
    """The app or agent sends the logged-in user to AgentPass and gets a code back. Returns code, verifier, nonce."""
    url, verifier, asked = authorize_url(issuer, client_id, callback, scope)
    with page.expect_request(re.compile(re.escape(callback))) as back:
        if consent is None:
            # Already allowed: AgentPass redirects at once, and no app really listens on the callback address.
            with suppress(PlaywrightError):
                page.goto(url)
        else:
            page.goto(url)
            expect(page.get_by_role("heading", name=consent)).to_be_visible()
            page.get_by_role("button", name="Allow", exact=True).click()
    answer = query_of(back.value.url)
    assert answer["state"] == asked["state"] and answer["iss"] == issuer
    return answer["code"], verifier, asked["nonce"]


def look_at_consent(
    page: Page, issuer: str, client_id: str, callback: str, scope: str, name: str, screenshots: Path
) -> None:
    """The question an app or agent brings, looked at but not answered."""
    page.goto(authorize_url(issuer, client_id, callback, scope)[0])
    expect(page.get_by_role("button", name="Allow", exact=True)).to_be_visible()
    problems = problems_of(page, name, screenshots)
    assert not problems, "\n".join(problems)


def refresh(tokens: dict[str, Any]) -> dict[str, str]:
    return {"grant_type": "refresh_token", "refresh_token": tokens["refresh_token"]}


def jwt_part(jwt: str, part: int) -> dict[str, Any]:
    text = jwt.split(".")[part]
    return json.loads(base64.urlsafe_b64decode(text + "=" * (-len(text) % 4)))


def delegated(http: httpx.Client, seed: SeedState, scope: str) -> str:
    actor = token(http, seed.issuer, story.agent, {"grant_type": "client_credentials"})["access_token"]
    form = {
        "grant_type": TOKEN_EXCHANGE,
        "subject_token": story.login["access_token"],
        "subject_token_type": ACCESS_TOKEN_TYPE,
        "actor_token": actor,
        "actor_token_type": ACCESS_TOKEN_TYPE,
        "resource": RESOURCE,
        "scope": scope,
    }
    return token(http, seed.issuer, story.agent, form)["access_token"]


def order_medicine(http: httpx.Client, seed: SeedState, mcp_url: str) -> dict[str, Any]:
    items = {"items": [{"name": "salbutamol inhaler", "quantity": 1}]}
    return tool_result(tool_call(http, mcp_url, delegated(http, seed, "medicine:order"), "order_medicine", items))


def message_for(order: dict[str, Any]) -> str:
    return f"Pay LKR {order['total_lkr']:,} to {order['payee']}"


def ask_to_book(http: httpx.Client, seed: SeedState, booking: dict[str, Any]) -> dict[str, Any]:
    starts = datetime.fromisoformat(booking["starts_at"])
    message = f"Book {booking['doctor']} on {starts.day} {starts:%b %Y} at {starts:%H:%M}"
    return ask_person(http, seed, "appointments:book", message, booking)


def ask_to_pay(http: httpx.Client, seed: SeedState, order: dict[str, Any]) -> dict[str, Any]:
    payment = {
        "type": "payment",
        "order_id": order["id"],
        "amount": order["total_lkr"],
        "currency": "LKR",
        "payee": order["payee"],
    }
    return ask_person(http, seed, "payments:write", message_for(order), payment)


def ask_person(
    http: httpx.Client, seed: SeedState, scope: str, message: str, details: dict[str, Any]
) -> dict[str, Any]:
    asked = http.post(
        f"{seed.issuer}/bc-authorize",
        auth=story.agent,
        data={
            "login_hint": story.user,
            "scope": scope,
            "binding_message": message,
            "resource": RESOURCE,
            "authorization_details": json.dumps([details]),
        },
    )
    assert asked.status_code == 200, asked.text
    return body_of(asked)


def poll(http: httpx.Client, seed: SeedState, ticket: dict[str, Any]) -> httpx.Response:
    time.sleep(ticket["interval"] + 0.5)  # any sooner gets slow_down
    form = {"grant_type": CIBA_GRANT, "auth_req_id": ticket["auth_req_id"]}
    return http.post(f"{seed.issuer}/token", data=form, auth=story.agent)
