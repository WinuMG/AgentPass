"""The calls to AgentPass (agentpass_api.py) against a fake network, and the settings that guard them."""

from __future__ import annotations

import base64
import json

import anyio
import httpx
import pytest
from conftest import AGENT, KASUN
from mcp.server.auth.provider import AccessToken

from agentpass_api import AgentPassApi, denial_event
from data import Store
from settings import Settings, parse_patient_links

SECRET = "s3cret:with/odd&chars"
TOKEN = "eyJ.secret-token.sig"


@pytest.fixture
def settings_with_secret() -> Settings:
    return Settings(authorization_server="http://localhost:8080", client_secret=SECRET)


def access(subject: str = KASUN, actor: str | None = AGENT) -> AccessToken:
    return AccessToken(
        token=TOKEN,
        client_id=AGENT,
        scopes=["records:read"],
        subject=subject,
        claims={"act": {"sub": actor}} if actor else {},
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


# introspect


def test_introspection_sends_the_token_in_the_body_with_basic_authentication(settings_with_secret):
    api, seen = api_with(settings_with_secret, answer(200, {"active": True}))

    result = anyio.run(api.introspect, TOKEN)

    assert result == {"active": True}
    request = seen[0]
    assert str(request.url) == "http://localhost:8080/introspect"
    assert request.url.query == b""  # never in the URL, where it would end up in logs
    assert dict(httpx.QueryParams(request.content.decode())) == {
        "token": TOKEN,
        "token_type_hint": "access_token",
    }
    user, _, password = base64.b64decode(request.headers["authorization"].removeprefix("Basic ")).partition(
        b":"
    )
    assert (user, password) == (b"medibot-mcp", b"s3cret%3Awith%2Fodd%26chars")


@pytest.mark.parametrize(
    "handler",
    [
        answer(500, {"error": "server_error"}),
        answer(401, {"error": "invalid_client"}),
        answer(302, {}),
        answer(200, content=b"<html>not json</html>"),
        answer(200, ["active"]),
    ],
)
def test_anything_but_a_json_object_is_no_answer(settings_with_secret, handler):
    api, _ = api_with(settings_with_secret, handler)

    assert anyio.run(api.introspect, TOKEN) is None


def test_agentpass_unreachable_is_no_answer(settings_with_secret):
    async def down(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("refused", request=request)

    api, _ = api_with(settings_with_secret, down)

    assert anyio.run(api.introspect, TOKEN) is None


def test_without_a_secret_nothing_is_sent(settings):
    api, seen = api_with(settings, answer(200, {"active": True}))

    assert anyio.run(api.introspect, TOKEN) is None
    anyio.run(api.report_denied, access(), "pay", "token_inactive")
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
    anyio.run(api.introspect, TOKEN)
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

    assert Settings(
        authorization_server="https://agentpass.example", client_secret=SECRET
    ).introspection_url == ("https://agentpass.example/introspect")
    assert Settings(authorization_server="http://127.0.0.1:8091", client_secret=SECRET)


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
