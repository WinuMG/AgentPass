"""Many requests at the same moment, against real services: whatever may happen only once does happen only once.

Same set-up as test_medibot_story.py (see conftest.py). With two copies of AgentPass on one database and one Redis,
name them both and every burst is spread over them, which also shows that no copy keeps state of its own:

    AGENTPASS_COPIES=http://localhost:8090,http://localhost:8095 uv run pytest tests/e2e/test_parallel_requests.py
"""

from __future__ import annotations

import json
import os
import secrets
import time
from collections import Counter
from collections.abc import Callable, Iterator
from concurrent.futures import ThreadPoolExecutor
from itertools import cycle, islice
from threading import Barrier
from urllib.parse import urlencode

import httpx
import pytest

from agentpass_demo import (
    ACCESS_TOKEN_TYPE,
    CIBA_GRANT,
    MEDIBOT_REDIRECT,
    RESOURCE,
    TOKEN_EXCHANGE,
    Browser,
    SeedState,
    authorize_agent,
    body_of,
    pkce_pair,
    problem,
    query_of,
    token,
    tool_call,
    tool_result,
)

SCOPE = "openid email doctors:read appointments:book medicine:order records:read"
BURST = 12
# Clients of the dev profile, whose secrets are public.
DEMO_APP, DEMO_APP_CALLBACK = ("test-app", "test-secret"), "http://localhost:3000/callback"
TOOL_SERVER = ("medibot-mcp", os.environ.get("INTROSPECT_CLIENT_SECRET", "medibot-mcp-secret"))


@pytest.fixture(scope="module")
def copies(seed: SeedState) -> list[str]:
    named = os.environ.get("AGENTPASS_COPIES", seed.issuer)
    return [address.strip().rstrip("/") for address in named.split(",")]


@pytest.fixture
def kasun(seed: SeedState) -> Iterator[Browser]:
    with Browser(seed.issuer) as browser:
        browser.login(seed.kasun)
        yield browser


@pytest.fixture
def medibot(seed: SeedState) -> tuple[str, str]:
    return seed.agent_client_id, seed.agent_client_secret


def at_once(copies: list[str], send: Callable[[str], httpx.Response], times: int = BURST) -> list[httpx.Response]:
    """Sends `times` requests at the same moment, spread over the copies."""
    ready = Barrier(times)

    def one(address: str) -> httpx.Response:
        ready.wait()
        return send(address)

    with ThreadPoolExecutor(times) as pool:
        return list(pool.map(one, islice(cycle(copies), times)))


def statuses(answers: list[httpx.Response]) -> Counter[int]:
    return Counter(answer.status_code for answer in answers)


def medibot_login(http: httpx.Client, issuer: str, kasun: Browser, medibot: tuple[str, str]) -> dict:
    code, verifier, _ = authorize_agent(kasun, medibot[0], SCOPE)
    return token(http, issuer, medibot, code_form(code, verifier))


def demo_app_login(http: httpx.Client, issuer: str, kasun: Browser) -> dict:
    """An ordinary app's login: unlike an AI agent, it gets a refresh token."""
    verifier, challenge = pkce_pair()
    asked = {
        "response_type": "code",
        "client_id": DEMO_APP[0],
        "redirect_uri": DEMO_APP_CALLBACK,
        "scope": "openid email",
        "state": secrets.token_urlsafe(16),
        "nonce": secrets.token_urlsafe(16),
        "code_challenge": challenge,
        "code_challenge_method": "S256",
    }
    location = kasun.http.get(f"/authorize?{urlencode(asked)}").headers["location"]
    if location == "/consent":
        view = body_of(kasun.http.get("/api/consent"))
        decided = kasun.post("/api/consent", {"requestId": view["requestId"], "decision": "allow"})
        location = body_of(decided)["redirect"]
    form = code_form(query_of(location)["code"], verifier) | {"redirect_uri": DEMO_APP_CALLBACK}
    return token(http, issuer, DEMO_APP, form)


def code_form(code: str, verifier: str) -> dict[str, str]:
    return {
        "grant_type": "authorization_code",
        "code": code,
        "redirect_uri": MEDIBOT_REDIRECT,
        "code_verifier": verifier,
    }


def exchange_form(subject: str, actor: str, scope: str) -> dict[str, str]:
    return {
        "grant_type": TOKEN_EXCHANGE,
        "subject_token": subject,
        "subject_token_type": ACCESS_TOKEN_TYPE,
        "actor_token": actor,
        "actor_token_type": ACCESS_TOKEN_TYPE,
        "resource": RESOURCE,
        "scope": scope,
    }


def test_a_login_code_gives_tokens_once(
    copies: list[str], kasun: Browser, medibot: tuple[str, str], http: httpx.Client
) -> None:
    code, verifier, _ = authorize_agent(kasun, medibot[0], SCOPE)
    answers = at_once(copies, lambda at: http.post(f"{at}/token", data=code_form(code, verifier), auth=medibot))
    # A code that comes back is stolen, so its tokens end (RFC 6749, section 4.1.2). When it comes back while the first
    # request is still running, nothing is given out at all: at most one answer has a token, and that token is dead.
    given = [body_of(answer)["access_token"] for answer in answers if answer.status_code == 200]
    assert len(given) <= 1 and statuses(answers)[400] == BURST - len(given), statuses(answers)
    assert {body_of(a)["error"] for a in answers if a.status_code == 400} == {"invalid_grant"}
    for access_token in given:
        for at in copies:
            assert body_of(http.post(f"{at}/introspect", data={"token": access_token}, auth=TOOL_SERVER)) == {
                "active": False
            }


def test_a_refresh_token_is_exchanged_at_most_once(
    seed: SeedState, copies: list[str], kasun: Browser, http: httpx.Client
) -> None:
    form = {"grant_type": "refresh_token", "refresh_token": demo_app_login(http, seed.issuer, kasun)["refresh_token"]}
    answers = at_once(copies, lambda at: http.post(f"{at}/token", data=form, auth=DEMO_APP))
    winners = [body_of(a) for a in answers if a.status_code == 200]
    assert len(winners) <= 1 and set(statuses(answers)) <= {200, 400}
    # The others looked like a thief using an old token, so the whole family is dead, the newest token included.
    for winner in winners:
        form["refresh_token"] = winner["refresh_token"]
        after = http.post(f"{copies[-1]}/token", data=form, auth=DEMO_APP)
        assert after.status_code == 400 and body_of(after)["error"] == "invalid_grant"


def test_a_revoked_agent_is_refused_by_every_copy_at_once(
    seed: SeedState, copies: list[str], kasun: Browser, medibot: tuple[str, str], http: httpx.Client
) -> None:
    subject = medibot_login(http, seed.issuer, kasun, medibot)["access_token"]
    actor = token(http, seed.issuer, medibot, {"grant_type": "client_credentials"})["access_token"]
    form = exchange_form(subject, actor, "doctors:read")
    before = at_once(copies, lambda at: http.post(f"{at}/token", data=form, auth=medibot))
    assert statuses(before) == {200: BURST}

    agents = kasun.http.get("/api/account/agents").json()
    consents = [a["consentId"] for a in agents if a["agentName"] == "MediBot"]
    revoked = [kasun.post(f"/api/account/agents/{consent}/revoke") for consent in consents]
    assert revoked and all(answer.status_code in (200, 204) for answer in revoked)
    after = at_once(copies, lambda at: http.post(f"{at}/token", data=form, auth=medibot))
    assert statuses(after) == {400: BURST}


def test_one_approval_one_decision_one_token_one_payment(
    seed: SeedState, copies: list[str], kasun: Browser, medibot: tuple[str, str], http: httpx.Client, mcp_url: str
) -> None:
    subject = medibot_login(http, seed.issuer, kasun, medibot)["access_token"]
    actor = token(http, seed.issuer, medibot, {"grant_type": "client_credentials"})["access_token"]
    form = exchange_form(subject, actor, "medicine:order")
    order_token = token(http, seed.issuer, medibot, form)["access_token"]

    # The same order sent many times at once with one Idempotency-Key is one order.
    call = {"name": "order_medicine", "arguments": {"items": [{"name": "salbutamol inhaler", "quantity": 1}]}}
    headers = {
        "Authorization": f"Bearer {order_token}",
        "Accept": "application/json, text/event-stream",
        "Idempotency-Key": secrets.token_urlsafe(24),
    }
    message = {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": call}
    orders = [tool_result(a) for a in at_once([mcp_url], lambda at: http.post(at, json=message, headers=headers))]
    assert len({order["id"] for order in orders}) == 1
    order = orders[0]

    asked = http.post(
        f"{copies[0]}/bc-authorize",
        auth=medibot,
        data={
            "login_hint": seed.kasun.email,
            "scope": "payments:write",
            "binding_message": f"Pay LKR {order['total_lkr']:,} to {order['payee']}",
            "resource": RESOURCE,
            "authorization_details": json.dumps(
                [
                    {
                        "type": "payment",
                        "order_id": order["id"],
                        "amount": order["total_lkr"],
                        "currency": "LKR",
                        "payee": order["payee"],
                    }
                ]
            ),
        },
    )
    assert asked.status_code == 200, problem(asked)
    ticket = body_of(asked)
    waiting = kasun.http.get("/api/approvals").json()
    mine = next(item for item in waiting if (item.get("payment") or {}).get("orderId") == order["id"])

    csrf = kasun.csrf()
    decided = at_once(
        copies,
        lambda at: kasun.http.post(f"{at}/api/approvals/{mine['id']}", json={"decision": "approve"}, headers=csrf),
    )
    if any(body_of(answer).get("code") == "passkey_required" for answer in decided):
        pytest.fail("AgentPass asked for a passkey: start it with the dev,e2e profiles", pytrace=False)
    assert statuses(decided)[200] == 1, statuses(decided)

    time.sleep(ticket["interval"] + 1)
    poll = {"grant_type": CIBA_GRANT, "auth_req_id": ticket["auth_req_id"]}
    polled = at_once(copies, lambda at: http.post(f"{at}/token", data=poll, auth=medibot))
    if statuses(polled)[200] == 0:  # every one of them was told to slow down
        time.sleep(2 * ticket["interval"] + 6)
        polled = [http.post(f"{copies[-1]}/token", data=poll, auth=medibot)]
    assert statuses(polled)[200] == 1, [body_of(a) for a in polled]
    payment_token = next(body_of(a)["access_token"] for a in polled if a.status_code == 200)

    bill = {"order_id": order["id"], "amount": order["total_lkr"], "payee": order["payee"]}
    paid = at_once([mcp_url], lambda at: tool_call(http, at, payment_token, "pay", bill))
    good = [a for a in paid if a.status_code == 200 and not body_of(a).get("result", {}).get("isError")]
    assert len(good) == 1, statuses(paid)


def test_parallel_key_changes_leave_one_signing_key_and_good_tokens(
    seed: SeedState, copies: list[str], medibot: tuple[str, str], http: httpx.Client
) -> None:
    form = {"grant_type": "client_credentials"}
    old = token(http, seed.issuer, medibot, form)["access_token"]
    with Browser(seed.issuer) as admin:
        admin.login(seed.admin, seed.admin_totp_secret)
        csrf = admin.csrf()
        rotated = at_once(copies, lambda at: admin.http.post(f"{at}/admin/api/keys/rotate", headers=csrf), 6)
        promoted = at_once(
            copies, lambda at: admin.http.post(f"{at}/admin/api/keys/promote?force=true", headers=csrf), 6
        )
        assert set(statuses(rotated)) <= {201, 409} and set(statuses(promoted)) <= {200, 409}
        keys = admin.admin_get("/admin/api/keys")
        assert Counter(key["status"] for key in keys)["active"] == 1, keys
    new = [token(http, at, medibot, form)["access_token"] for at in copies]
    for at in copies:
        for jwt in (old, *new):
            answer = http.post(f"{at}/introspect", data={"token": jwt}, auth=TOOL_SERVER)
            assert answer.status_code == 200 and body_of(answer)["active"] is True, (at, problem(answer))
