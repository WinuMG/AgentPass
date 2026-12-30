"""The calls to AgentPass (agentpass_api.py) against a fake network, and the settings that guard them."""

from __future__ import annotations

import base64
import json

import anyio
import httpx
import pytest
from conftest import AGENT, KASUN
from mcp.server.auth.provider import AccessToken

from agentpass_api import AgentPassApi, Decision, TooManyCalls, denial_event
from data import Store
from settings import Settings, parse_patient_links

SECRET = "s3cret:with/odd&chars"
TOKEN = "eyJ.secret-token.sig"
JTI = "the-tokens-id"
PAYMENT = {"type": "payment", "order_id": "ord-1", "amount": 1450, "currency": "LKR", "payee": "pharmacy"}
YES = {"decision": "allowed", "reasonCode": "allowed", "jti": JTI, "correlationId": "c"}


@pytest.fixture
def settings_with_secret() -> Settings:
    return Settings(authorization_server="http://localhost:8080", client_secret=SECRET)


def access(subject: str = KASUN, actor: str | None = AGENT) -> AccessToken:
    return AccessToken(
        token=TOKEN,
        client_id=AGENT,
        scopes=["records:read"],
        subject=subject,
        claims={"jti": JTI} | ({"act": {"sub": actor}} if actor else {}),
    )


def api_with(settings: Settings, handler) -> tuple[AgentPassApi, list[httpx.Request]]:
    seen: list[httpx.Request] = []

    async def record(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        return await handler(request)

    return AgentPassApi(settings, transport=httpx.MockTransport(record)), seen


def answer(status: int, body=None, content: bytes | None = None):
    async def handler(_: httpx.Request) -> httpx.Response:
        if content is not None:
            return httpx.Response(status, content=content)
        return httpx.Response(status, json=body)

    return handler


# authorize_tool


def test_the_question_carries_the_token_in_the_body_with_basic_authentication(settings_with_secret):
    api, seen = api_with(settings_with_secret, answer(200, YES))

    decision = anyio.run(api.authorize_tool, access(), "pay", PAYMENT)

    assert decision == Decision("allowed", "allowed")
    request = seen[0]
    assert str(request.url) == "http://localhost:8080/internal/api/tool-authorizations"
    assert request.url.query == b""  # never in the URL, where it would end up in logs
    assert json.loads(request.content) == {"token": TOKEN, "action": "pay", "operation": PAYMENT}
    user, _, password = base64.b64decode(request.headers["authorization"].removeprefix("Basic ")).partition(
        b":"
    )
    assert (user, password) == (b"medibot-mcp", b"s3cret%3Awith%2Fodd%26chars")


def test_a_tool_that_needs_no_approval_sends_only_its_name(settings_with_secret):
    api, seen = api_with(settings_with_secret, answer(200, YES))

    anyio.run(api.authorize_tool, access(), "get_patient_record")

    assert json.loads(seen[0].content) == {"token": TOKEN, "action": "get_patient_record"}


@pytest.mark.parametrize("outcome", ["denied", "approval_required"])
def test_a_no_is_a_decision_with_its_reason(settings_with_secret, outcome):
    api, _ = api_with(settings_with_secret, answer(200, YES | {"decision": outcome, "reasonCode": "why"}))

    assert anyio.run(api.authorize_tool, access(), "pay") == Decision(outcome, "why")


def test_a_no_about_a_token_agentpass_does_not_know_names_no_token(settings_with_secret):
    body = {"decision": "denied", "reasonCode": "token_inactive", "jti": None}
    api, _ = api_with(settings_with_secret, answer(200, body))

    assert anyio.run(api.authorize_tool, access(), "pay") == Decision("denied", "token_inactive")


@pytest.mark.parametrize(
    "handler",
    [
        answer(500, YES),
        answer(503, {"error": "temporarily_unavailable"}),
        answer(401, {"error": "invalid_client"}),
        answer(403, {"error": "unauthorized_client"}),
        answer(400, {"error": "invalid_request"}),
        answer(302, YES),
        answer(201, YES),
        answer(200, content=b"<html>not json</html>"),
        answer(200, ["allowed"]),
        answer(200, {}),
        answer(200, YES | {"decision": "Allowed"}),
        answer(200, YES | {"decision": True}),
        answer(200, YES | {"reasonCode": None}),
        # A yes about another token is no yes.
        answer(200, YES | {"jti": "another-token"}),
        answer(200, YES | {"jti": None}),
        answer(200, YES | {"decision": "approval_required", "jti": "another-token"}),
    ],
)
def test_anything_but_a_clear_decision_about_this_token_is_no_decision(settings_with_secret, handler):
    api, seen = api_with(settings_with_secret, handler)

    assert anyio.run(api.authorize_tool, access(), "pay", PAYMENT) is None
    assert len(seen) == 1  # never asked twice: the lost answer may have used the approval up


def test_a_token_without_an_id_is_never_allowed(settings_with_secret):
    token = AccessToken(token=TOKEN, client_id=AGENT, scopes=[], subject=KASUN, claims={})
    api, _ = api_with(settings_with_secret, answer(200, YES | {"jti": None}))

    assert anyio.run(api.authorize_tool, token, "pay") is None


@pytest.mark.parametrize("error", [httpx.ConnectError, httpx.ReadTimeout, httpx.PoolTimeout])
def test_agentpass_unreachable_or_slow_is_no_decision(settings_with_secret, error):
    async def down(request: httpx.Request) -> httpx.Response:
        raise error("no answer", request=request)

    api, seen = api_with(settings_with_secret, down)

    assert anyio.run(api.authorize_tool, access(), "pay", PAYMENT) is None
    assert len(seen) == 1


@pytest.mark.parametrize(
    ("header", "seconds"),
    [("17", 17), ("0", 1), ("999999", 3600), ("soon", None), ("-5", None), (None, None)],
)
def test_too_many_calls_says_when_to_try_again(settings_with_secret, header, seconds):
    async def limited(_: httpx.Request) -> httpx.Response:
        return httpx.Response(429, headers={"Retry-After": header} if header else {})

    api, _ = api_with(settings_with_secret, limited)

    with pytest.raises(TooManyCalls) as stopped:
        anyio.run(api.authorize_tool, access(), "pay")
    assert stopped.value.retry_after == seconds


def test_without_a_secret_nothing_is_sent(settings):
    api, seen = api_with(settings, answer(200, YES))

    assert anyio.run(api.authorize_tool, access(), "pay") is None
    anyio.run(api.report_denied, access(), "pay", "amount_mismatch")
    assert seen == []


# report_denied


def test_a_report_names_the_person_agent_tool_and_reason(settings_with_secret):
    api, seen = api_with(settings_with_secret, answer(204))

    anyio.run(api.report_denied, access(), "get_patient_record", "not_own_record")

    assert str(seen[0].url) == "http://localhost:8080/audit/events"
    assert seen[0].headers["authorization"].startswith("Basic ")
    assert json.loads(seen[0].content) == {
        "type": "mcp.access_denied",
        "user": KASUN,
        "agent": AGENT,
        "client": AGENT,
        "tool": "get_patient_record",
        "reason": "not_own_record",
    }


def test_a_programs_own_token_is_reported_without_a_person():
    assert denial_event(access(subject=AGENT, actor=None), "pay", "no_person", "payments:write") == {
        "type": "mcp.access_denied",
        "client": AGENT,
        "tool": "pay",
        "reason": "no_person",
        "scope": "payments:write",
    }


@pytest.mark.parametrize("status", [400, 401, 500])
def test_a_refused_or_failed_report_never_raises(settings_with_secret, status):
    api, _ = api_with(settings_with_secret, answer(status, {}))

    anyio.run(api.report_denied, access(), "pay", "token_inactive")


def test_reports_beyond_the_limit_are_dropped_not_queued(settings_with_secret):
    release = anyio.Event()
    seen: list[httpx.Request] = []

    async def slow(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        await release.wait()
        return httpx.Response(204)

    api = AgentPassApi(settings_with_secret, transport=httpx.MockTransport(slow), max_reports_in_flight=2)

    async def flood() -> None:
        async with anyio.create_task_group() as tasks:
            for _ in range(10):
                tasks.start_soon(api.report_denied, access(), "pay", "token_inactive")
            await anyio.sleep(0.05)
            release.set()

    anyio.run(flood)

    assert len(seen) == 2


def test_the_token_and_the_secret_are_never_logged(settings_with_secret, caplog):
    caplog.set_level("DEBUG")

    async def down(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError(f"refused {request.content!r}", request=request)

    api, _ = api_with(settings_with_secret, down)
    anyio.run(api.authorize_tool, access(), "pay", PAYMENT)
    anyio.run(api.report_denied, access(), "pay", "token_inactive")

    assert caplog.records
    assert TOKEN not in caplog.text
    assert SECRET not in caplog.text


# Settings


def test_the_secret_never_goes_over_plain_http_to_another_computer():
    with pytest.raises(ValueError, match="https"):
        Settings(authorization_server="http://agentpass.example", client_secret=SECRET)
    with pytest.raises(ValueError, match="https"):
        Settings(
            authorization_server="https://agentpass.example",
            audit_url="http://agentpass.example/audit/events",
            client_secret=SECRET,
        )

    with pytest.raises(ValueError, match="TOOL_AUTHORIZATION_URL must use https"):
        Settings(
            authorization_server="https://agentpass.example",
            tool_authorization_url="http://agentpass.internal/internal/api/tool-authorizations",
            client_secret=SECRET,
        )

    assert Settings(
        authorization_server="https://agentpass.example", client_secret=SECRET
    ).tool_authorization_url == ("https://agentpass.example/internal/api/tool-authorizations")
    assert Settings(authorization_server="http://127.0.0.1:8091", client_secret=SECRET)


def test_plain_http_inside_a_cluster_only_when_it_is_asked_for(monkeypatch):
    inside = "http://agentpass.identity.svc.cluster.local:80/internal/api/tool-authorizations"
    server = "https://agentpass.example"
    with pytest.raises(ValueError, match="https"):
        Settings(authorization_server=server, tool_authorization_url=inside, client_secret=SECRET)

    monkeypatch.setenv("AUTHORIZATION_SERVER", server)
    monkeypatch.setenv("TOOL_AUTHORIZATION_URL", inside)
    monkeypatch.setenv("CLIENT_SECRET", SECRET)
    monkeypatch.setenv("ALLOW_CLUSTER_HTTP", "true")
    assert Settings.from_env().tool_authorization_url == inside
    monkeypatch.setenv("ALLOW_CLUSTER_HTTP", "yes please")
    with pytest.raises(ValueError, match="true or false"):
        Settings.from_env()

    # Any other computer still needs https, also one with a name that only looks like it.
    for host in ("agentpass.example", "agentpass", "svc.example", "agentpass.svc.example"):
        with pytest.raises(ValueError, match="https"):
            Settings(
                authorization_server=server,
                tool_authorization_url=f"http://{host}/internal/api/tool-authorizations",
                client_secret=SECRET,
                allow_cluster_http=True,
            )


def test_the_secret_is_not_in_the_settings_text():
    assert SECRET not in repr(Settings(client_secret=SECRET))


def test_patient_links():
    assert parse_patient_links(f" {KASUN}=kasun , ") == {KASUN: "kasun"}
    assert parse_patient_links("") == {}
    for bad in ("kasun", f"{KASUN}=", "=kasun", f"{KASUN}=kasun,{KASUN}=nimal", f"{KASUN}=kasun,other=kasun"):
        with pytest.raises(ValueError, match="PATIENT_LINKS"):
            parse_patient_links(bad)
    with pytest.raises(ValueError, match="do not exist"):
        Store(patient_links={KASUN: "nobody"})
