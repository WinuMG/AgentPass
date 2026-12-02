"""Two ways a token that looks fine here can still be wrong.

1. INTROSPECT_TOOLS: tokens are normally checked here only (signature, aud, exp), so a token whose consent was
   revoked still works until it expires. Tools listed in INTROSPECT_TOOLS ask AgentPass on every call instead.
2. At startup the server checks that AgentPass answers and that its issuer is AUTHORIZATION_SERVER: a wrong
   port would otherwise make every token fail with a silent 401.
"""

from __future__ import annotations

import httpx
import pytest
from conftest import ISSUER, KASUN, NOW, RESOURCE, call, result_of
from starlette.testclient import TestClient

from server import create_app
from settings import Settings, authorization_server_problem

NEXT_MONDAY_9 = "2026-12-21T09:00"
# Where the secret may go over plain http (the https rule allows localhost only).
LOCAL = "http://localhost:8080"
BOOKING = {"doctor_id": "dr-perera", "date_time": NEXT_MONDAY_9}


@pytest.fixture
def strict_client(patched_jwks, store, api):
    """The real app with book_appointment asking AgentPass on every call."""
    settings = Settings(
        resource=RESOURCE,
        authorization_server=ISSUER,
        public_url="http://localhost:8000",
        client_secret="medibot-mcp-secret",
        introspection_url="http://localhost:8080/introspect",
        audit_url="http://localhost:8080/audit/events",
        introspect_tools=frozenset({"book_appointment"}),
    )
    app = create_app(settings, store=store, now=lambda: NOW, api=api)
    with TestClient(app, base_url="http://localhost:8000") as test_client:
        yield test_client


def test_a_listed_tool_works_while_agentpass_says_the_token_is_good(strict_client, make_token, store, api):
    booked = result_of(
        call(strict_client, make_token(scope="appointments:book"), "book_appointment", BOOKING)
    )

    assert booked["patient"] == KASUN
    assert len(api.introspected) == 1


def test_a_revoked_consent_stops_a_listed_tool_at_once(strict_client, make_token, store, api):
    # The token is still signed and unexpired, but Kasun revoked MediBot a moment ago.
    api.answer = lambda claims: {"active": False}

    refused = result_of(
        call(strict_client, make_token(scope="appointments:book"), "book_appointment", BOOKING)
    )

    assert "no longer valid" in refused["error"]
    assert store.appointments == []
    assert [report["reason"] for report in api.reports] == ["token_inactive"]


def test_an_answer_about_another_token_is_not_believed(strict_client, make_token, store, api):
    api.answer = lambda claims: {"active": True, "sub": KASUN, "jti": "some-other-token"}

    refused = result_of(
        call(strict_client, make_token(scope="appointments:book"), "book_appointment", BOOKING)
    )

    assert "no longer valid" in refused["error"]
    assert store.appointments == []


def test_when_agentpass_cannot_answer_nothing_is_done(strict_client, make_token, store, api):
    api.down = True

    refused = result_of(
        call(strict_client, make_token(scope="appointments:book"), "book_appointment", BOOKING)
    )

    assert "nothing was done" in refused["error"]
    assert store.appointments == []


def test_unlisted_tools_never_ask_agentpass(strict_client, make_token, api):
    result_of(call(strict_client, make_token(scope="doctors:read"), "search_doctors"))

    assert api.introspected == []


def test_by_default_no_tool_asks_agentpass(client, make_token, api):
    result_of(call(client, make_token(scope="appointments:book"), "book_appointment", BOOKING))

    assert api.introspected == []


def test_an_unknown_tool_in_introspect_tools_stops_the_server():
    settings = Settings(
        authorization_server=LOCAL, client_secret="s", introspect_tools=frozenset({"no_such"})
    )

    with pytest.raises(ValueError, match="does not have"):
        create_app(settings)


@pytest.mark.parametrize(
    ("tools", "secret", "problem"),
    [
        (frozenset({"pay"}), "s", "pay always asks"),
        (frozenset({"book_appointment"}), "", "needs CLIENT_SECRET"),
    ],
)
def test_a_wrong_introspect_tools_setting_stops_the_server(tools, secret, problem):
    with pytest.raises(ValueError, match=problem):
        Settings(authorization_server=LOCAL, client_secret=secret, introspect_tools=tools)


def test_introspect_tools_is_read_from_the_environment(monkeypatch):
    monkeypatch.setenv("CLIENT_SECRET", "s")
    monkeypatch.setenv("INTROSPECT_TOOLS", " book_appointment , order_medicine ,")

    assert Settings.from_env().introspect_tools == {"book_appointment", "order_medicine"}


def test_a_matching_issuer_is_fine():
    settings = Settings(authorization_server=ISSUER)

    assert authorization_server_problem(settings, fetch=lambda url: {"issuer": ISSUER}) is None


def test_an_issuer_on_another_port_is_named_with_the_fix():
    settings = Settings(authorization_server="http://localhost:8080")

    problem = authorization_server_problem(settings, fetch=lambda url: {"issuer": "http://localhost:8091"})

    assert "Set AUTHORIZATION_SERVER=http://localhost:8091" in problem


def test_agentpass_not_answering_is_said_plainly():
    def down(url: str):
        raise httpx.ConnectError("refused")

    problem = authorization_server_problem(Settings(authorization_server="http://localhost:8080"), fetch=down)

    assert "not answering at http://localhost:8080/.well-known/oauth-authorization-server" in problem
