"""Two ways a token that looks fine here can still be wrong.

1. A token's signature cannot say that its consent was ended or its agent suspended a moment ago, so every
   tool asks AgentPass right before it acts, and does nothing without a clear yes.
2. At startup the server checks that AgentPass answers and that its issuer is AUTHORIZATION_SERVER: a wrong
   port would otherwise make every token fail with a silent 401.
"""

from __future__ import annotations

import httpx
import pytest
from conftest import ISSUER, KASUN, call, result_of
from starlette.testclient import TestClient
from test_orders_and_payments import INHALER, order, payment_token

from agentpass_api import Decision, TooManyCalls
from server import create_app
from settings import Settings, authorization_server_problem

NEXT_MONDAY_9 = "2026-12-21T09:00"
BOOKING = {"doctor_id": "dr-perera", "date_time": NEXT_MONDAY_9}
TOOLS = ["search_doctors", "book_appointment", "order_medicine", "pay", "get_patient_record"]


@pytest.fixture
def use_tool(client, make_token):
    """use_tool(name): a call of that tool that is fine in every way this server can see."""
    placed = order(client, make_token, [{"name": INHALER, "quantity": 1}])
    calls = {
        "search_doctors": ("doctors:read", {}),
        "book_appointment": ("appointments:book", BOOKING),
        "order_medicine": ("medicine:order", {"items": [{"name": INHALER, "quantity": 2}]}),
        "get_patient_record": ("records:read", {"patient_id": KASUN}),
    }

    def use(tool: str) -> dict:
        if tool == "pay":
            arguments = {"order_id": placed["id"], "amount": placed["total_lkr"], "payee": placed["payee"]}
            return result_of(call(client, payment_token(make_token, placed), "pay", arguments))
        scope, arguments = calls[tool]
        return result_of(call(client, make_token(scope=scope), tool, arguments))

    return use


def assert_nothing_done(store) -> None:
    assert store.appointments == [] and store.payments == []
    # The one order the fixture placed, still unpaid.
    assert [(o["total_lkr"], o["status"]) for o in store.orders] == [(1450, "awaiting_payment")]


@pytest.mark.parametrize("tool", TOOLS)
def test_every_tool_asks_agentpass_once_and_then_acts(use_tool, api, tool):
    api.asked.clear()

    answer = use_tool(tool)

    assert "error" not in answer
    assert [asked for asked, _ in api.asked] == [tool]


@pytest.mark.parametrize("tool", TOOLS)
def test_a_dead_token_stops_every_tool_at_once(use_tool, store, api, tool):
    # The token is still signed and unexpired, but the agent was suspended a moment ago.
    api.answer = Decision("denied", "token_inactive")

    refused = use_tool(tool)

    assert "no longer valid" in refused["error"]
    assert_nothing_done(store)
    assert api.reports == []  # AgentPass wrote its own row; a second one would count it twice


@pytest.mark.parametrize("tool", TOOLS)
def test_without_an_answer_no_tool_does_anything(use_tool, store, api, tool):
    api.down = True

    refused = use_tool(tool)

    assert "Could not confirm this call with AgentPass" in refused["error"]
    assert set(refused) == {"error"}  # not even a doctor's name or a line of the record
    assert_nothing_done(store)


@pytest.mark.parametrize("tool", TOOLS)
def test_an_unexpected_error_while_asking_stops_every_tool(use_tool, store, api, tool):
    api.error = RuntimeError("a bug in the client")

    assert "error" in use_tool(tool)
    assert_nothing_done(store)


def test_an_agent_over_its_limit_is_told_when_to_try_again(use_tool, store, api):
    api.error = TooManyCalls(17)

    assert "try again in 17 seconds; nothing was booked" in use_tool("book_appointment")["error"]
    assert_nothing_done(store)


def test_a_reason_this_server_does_not_know_is_still_a_no(use_tool, store, api):
    api.answer = Decision("denied", "a_reason_from_next_year")

    assert "AgentPass refused this call; nothing was ordered" in use_tool("order_medicine")["error"]
    assert_nothing_done(store)


def test_a_needed_approval_comes_back_as_data(client, make_token, store, api):
    api.answer = Decision("approval_required", "policy")

    response = call(client, make_token(scope="appointments:book"), "book_appointment", BOOKING)

    result = response.json()["result"]
    assert result["isError"] is True
    assert result["structuredContent"]["error"] == "approval_required"
    assert "must approve this on their phone" in result["content"][0]["text"]
    # Exactly what a person must approve, from the clinic's own list: the caller sent only an id and a time.
    assert result["structuredContent"]["operation"] == {
        "type": "appointment",
        "doctor_id": "dr-perera",
        "doctor": "Dr. Anil Perera",
        "starts_at": "2026-12-21T09:00:00+05:30",
    }
    assert store.appointments == []
    assert api.reports == []


def test_an_approved_booking_must_be_for_this_doctor_and_time(client, make_token, store, api):
    approved = {
        "type": "appointment",
        "doctor_id": "dr-perera",
        "doctor": "Dr. Anil Perera",
        "starts_at": "2026-12-21T09:00:00+05:30",
    }
    token = make_token(scope="appointments:book", single_use=True, authorization_details=[approved])

    other_time = result_of(
        call(client, token, "book_appointment", BOOKING | {"date_time": "2026-12-21T09:30"})
    )
    assert "was for something else" in other_time["error"]
    assert store.appointments == []

    assert result_of(call(client, token, "book_appointment", BOOKING))["doctor_id"] == "dr-perera"
    again = result_of(call(client, token, "book_appointment", BOOKING | {"date_time": "2026-12-21T09:30"}))
    assert "error" in again
    assert len(store.appointments) == 1


@pytest.mark.parametrize(
    ("reason", "words"),
    [
        ("policy_time_window", "at this time of day"),
        ("policy_scope_restriction", "does not allow this agent"),
    ],
)
def test_a_rule_of_the_administrator_is_explained(use_tool, store, api, reason, words):
    api.answer = Decision("denied", reason)

    assert words in use_tool("book_appointment")["error"]
    assert_nothing_done(store)


def test_a_dead_token_comes_back_as_data_so_the_agent_can_get_a_new_one(client, make_token, api):
    api.answer = Decision("denied", "token_inactive")

    result = call(client, make_token(scope="doctors:read"), "search_doctors").json()["result"]

    assert result["isError"] is True
    assert result["structuredContent"]["error"] == "token_inactive"
    assert set(result["structuredContent"]) == {"error", "message"}


def test_the_connections_to_agentpass_are_closed_at_the_end(settings, patched_jwks, store, api):
    with TestClient(create_app(settings, store=store, api=api), base_url="http://localhost:8000"):
        assert not api.closed
    assert api.closed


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
