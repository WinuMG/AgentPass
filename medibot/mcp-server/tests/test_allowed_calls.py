"""Every allowed call is in AgentPass's audit log before the tool acts, and a tool that acts for a person does
nothing when it cannot be recorded."""

from __future__ import annotations

import json

import anyio
import httpx
import pytest
from conftest import AGENT, KASUN, call, result_of
from mcp.server.auth.provider import AccessToken
from test_orders_and_payments import INHALER, order, pay, payment_token

from agentpass_api import AgentPassApi, granted_event
from settings import Settings

BOOKING = {"doctor_id": "dr-perera", "date_time": "2026-12-21T09:00"}


def test_each_allowed_call_is_recorded_with_who_and_which_tool(client, make_token, api):
    call(client, make_token(), "search_doctors", {})
    call(client, make_token(), "book_appointment", BOOKING)
    placed = order(client, make_token, [{"name": INHALER, "quantity": 1}])
    pay(client, payment_token(make_token, placed), placed["id"], placed["total_lkr"])
    call(client, make_token(scope="records:read"), "get_patient_record", {"patient_id": KASUN})

    assert [(event["tool"], event["scope"]) for event in api.allowed] == [
        ("search_doctors", "doctors:read"),
        ("book_appointment", "appointments:book"),
        ("order_medicine", "medicine:order"),
        ("pay", "payments:write"),
        ("get_patient_record", "records:read"),
    ]
    for event in api.allowed:
        assert event["type"] == "mcp.access_granted"
        assert (event["user"], event["agent"]) == (KASUN, AGENT)
        # Who, which tool and which scope: never what was asked for or answered.
        assert set(event) == {"type", "user", "agent", "client", "tool", "scope"}


def test_nothing_is_done_for_a_person_when_it_cannot_be_recorded(client, make_token, store, api):
    placed = order(client, make_token, [{"name": INHALER, "quantity": 1}])
    api.audit_down = True

    refused = [
        result_of(call(client, make_token(), "book_appointment", BOOKING)),
        order(client, make_token, [{"name": INHALER, "quantity": 1}]),
        pay(client, payment_token(make_token, placed), placed["id"], placed["total_lkr"]),
        result_of(
            call(client, make_token(scope="records:read"), "get_patient_record", {"patient_id": KASUN})
        ),
    ]

    assert all("could not be recorded" in answer["error"] for answer in refused)
    assert store.appointments == [] and store.payments == []
    assert len(store.orders) == 1 and store.orders[0]["status"] == "awaiting_payment"


def test_a_search_works_without_the_audit_log(client, make_token, api):
    api.audit_down = True
    assert len(result_of(call(client, make_token(), "search_doctors", {}))) == 4


def test_a_refused_call_is_never_recorded_as_allowed(client, make_token, api):
    call(client, make_token(scope="doctors:read"), "book_appointment", BOOKING)
    placed = order(client, make_token, [{"name": INHALER, "quantity": 1}])
    api.allowed.clear()
    pay(client, payment_token(make_token, placed), placed["id"], placed["total_lkr"] + 1)
    assert api.allowed == []


# The real client against a fake network

TOKEN = AccessToken(token="t", client_id=AGENT, scopes=[], subject=KASUN, claims={"act": {"sub": AGENT}})


def api_answering(status: int | None, secret: str = "s") -> tuple[AgentPassApi, list[httpx.Request]]:
    seen: list[httpx.Request] = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        if status is None:
            raise httpx.ReadTimeout("slow", request=request)
        return httpx.Response(status)

    settings = Settings(authorization_server="http://localhost:8080", client_secret=secret)
    return AgentPassApi(settings, transport=httpx.MockTransport(handler)), seen


def test_only_a_204_counts_as_recorded():
    api, seen = api_answering(204)
    assert anyio.run(api.record_allowed, TOKEN, "pay", "payments:write") is True
    assert json.loads(seen[0].content) == granted_event(TOKEN, "pay", "payments:write")


@pytest.mark.parametrize("status", [200, 400, 401, 403, 429, 500, None])
def test_any_other_answer_does_not(status):
    api, _ = api_answering(status)
    assert anyio.run(api.record_allowed, TOKEN, "pay", "payments:write") is False


def test_without_a_client_secret_nothing_is_recorded():
    api, seen = api_answering(204, secret="")
    assert anyio.run(api.record_allowed, TOKEN, "pay", "payments:write") is False
    assert seen == []
