"""The MCP server from the outside: metadata, 401 without a token, 403 without a tool's scope, and the
tools."""

from __future__ import annotations

import json
from datetime import datetime, timedelta

import pytest
from conftest import AGENT, KASUN
from starlette.testclient import TestClient

from data import CLINIC_TIME, Store
from server import create_app

METADATA = "http://localhost:8000/.well-known/oauth-protected-resource"
# A fixed "now": Sunday 20 December 2026, 08:00 in Colombo. Dr. Perera works Mondays at 09:00.
NOW = datetime(2026, 12, 20, 8, 0, tzinfo=CLINIC_TIME)
NEXT_MONDAY_9 = "2026-12-21T09:00"


@pytest.fixture
def store() -> Store:
    return Store()


@pytest.fixture
def client(settings, verifier, store):
    app = create_app(settings, verifier=verifier, store=store, now=lambda: NOW)
    with TestClient(app, base_url="http://localhost:8000") as test_client:
        yield test_client


def call(
    client: TestClient, token: str | None, tool: str, arguments: dict | None = None, request_id: int = 1
):
    headers = {"Accept": "application/json, text/event-stream"}
    if token is not None:
        headers["Authorization"] = f"Bearer {token}"
    body = {
        "jsonrpc": "2.0",
        "id": request_id,
        "method": "tools/call",
        "params": {"name": tool, "arguments": arguments or {}},
    }
    return client.post("/mcp", json=body, headers=headers)


def result_of(response) -> dict:
    """The tool's answer: its JSON result, or {"error": text} for a refused call."""
    assert response.status_code == 200, response.text
    result = response.json()["result"]
    text = result["content"][0]["text"] if result.get("content") else ""
    if result.get("isError"):
        return {"error": text}
    structured = result.get("structuredContent")
    if structured is None:
        return json.loads(text)
    # A tool that returns a list comes back wrapped as {"result": [...]}.
    return structured["result"] if set(structured) == {"result"} else structured


# Day 39: where to get a token


def test_the_metadata_says_which_authorization_server_to_ask(client, settings):
    response = client.get("/.well-known/oauth-protected-resource")

    assert response.status_code == 200
    assert response.json() == {
        "resource": "https://mcp.medibot.local",
        "authorization_servers": [settings.authorization_server],
        "scopes_supported": [
            "appointments:book",
            "doctors:read",
            "medicine:order",
            "payments:write",
            "records:read",
        ],
        "bearer_methods_supported": ["header"],
        "resource_name": "MediBot tools",
    }
    assert response.headers["access-control-allow-origin"] == "*"


@pytest.mark.parametrize("authorization", [None, "Basic a2FzdW46cHc=", "Bearer", "Bearer not-a-token"])
def test_without_a_valid_token_every_request_gets_401_and_the_way_to_a_token(client, authorization):
    headers = {"Accept": "application/json, text/event-stream"}
    if authorization:
        headers["Authorization"] = authorization

    for method in ("POST", "GET", "DELETE"):
        response = client.request(
            method, "/mcp", headers=headers, json={"jsonrpc": "2.0", "id": 1, "method": "tools/list"}
        )
        assert response.status_code == 401
        challenge = response.headers["www-authenticate"]
        assert challenge.startswith("Bearer ")
        assert f'resource_metadata="{METADATA}"' in challenge
        assert ('error="invalid_token"' in challenge) == (authorization is not None)
        assert (
            response.json()["error_description"]
            == "A valid AgentPass access token for this server is required"
        )


def test_a_token_for_another_api_gets_401(client, agentpass):
    response = call(client, agentpass.token(aud="https://records.example.test"), "search_doctors")

    assert response.status_code == 401


# Day 40: a scope per tool


def test_searching_needs_doctors_read_and_finds_free_slots(client, agentpass):
    doctors = result_of(
        call(
            client,
            agentpass.token(scope="doctors:read"),
            "search_doctors",
            {"specialty": "Cardiology", "date": "2026-12-21"},
        )
    )

    assert [doctor["id"] for doctor in doctors] == ["dr-perera"]
    assert doctors[0]["free_slots"] == ["09:00", "09:30", "10:00"]


def test_booking_with_only_doctors_read_is_403_naming_the_missing_scope(client, agentpass, store):
    response = call(
        client,
        agentpass.token(scope="doctors:read"),
        "book_appointment",
        {"doctor_id": "dr-perera", "date_time": NEXT_MONDAY_9},
    )

    assert response.status_code == 403
    challenge = response.headers["www-authenticate"]
    assert 'error="insufficient_scope"' in challenge
    assert 'scope="appointments:book"' in challenge
    assert f'resource_metadata="{METADATA}"' in challenge
    assert store.appointments == []


def test_a_batch_cannot_hide_a_tool_the_token_may_not_use(client, agentpass, store):
    token = agentpass.token(scope="doctors:read")
    body = [
        {
            "jsonrpc": "2.0",
            "id": 1,
            "method": "tools/call",
            "params": {"name": "search_doctors", "arguments": {}},
        },
        {"jsonrpc": "2.0", "id": 2, "method": "tools/call", "params": {"name": "pay", "arguments": {}}},
    ]
    response = client.post(
        "/mcp",
        json=body,
        headers={"Authorization": f"Bearer {token}", "Accept": "application/json, text/event-stream"},
    )

    assert response.status_code == 403
    assert 'scope="payments:write"' in response.headers["www-authenticate"]


def test_a_delegated_booking_is_for_the_person_and_names_the_agent(client, agentpass, store):
    booked = result_of(
        call(
            client,
            agentpass.token(scope="appointments:book"),
            "book_appointment",
            {"doctor_id": "dr-perera", "date_time": NEXT_MONDAY_9},
        )
    )

    assert booked["patient"] == KASUN
    assert booked["booked_by"] == AGENT
    assert booked["doctor_id"] == "dr-perera"
    assert booked["starts_at"] == "2026-12-21T09:00:00+05:30"
    assert store.appointments[0]["patient"] == KASUN


def test_a_persons_own_app_books_without_an_agent(client, agentpass, store):
    booked = result_of(
        call(
            client,
            agentpass.token(scope="appointments:book", act=None, client_id="clinic-app"),
            "book_appointment",
            {"doctor_id": "dr-perera", "date_time": NEXT_MONDAY_9},
        )
    )

    assert booked["patient"] == KASUN
    assert booked["booked_by"] is None


def test_a_programs_own_token_cannot_book_for_anyone(client, agentpass, store):
    answer = result_of(
        call(
            client,
            agentpass.token(scope="appointments:book", sub=AGENT, act=None),
            "book_appointment",
            {"doctor_id": "dr-perera", "date_time": NEXT_MONDAY_9},
        )
    )

    assert "A person must be behind this token" in answer["error"]
    assert store.appointments == []


@pytest.mark.parametrize(
    "arguments, reason",
    [
        ({"doctor_id": "dr-nobody", "date_time": NEXT_MONDAY_9}, "No doctor"),
        ({"doctor_id": "dr-perera", "date_time": "2026-12-21T09:15"}, "no slot at 09:15"),
        ({"doctor_id": "dr-perera", "date_time": "2026-12-14T09:00"}, "already passed"),
        ({"doctor_id": "dr-perera", "date_time": "2027-06-07T09:00"}, "at most 90 days"),
        ({"doctor_id": "dr-perera", "date_time": "next monday"}, "must look like"),
    ],
)
def test_impossible_bookings_are_refused(client, agentpass, store, arguments, reason):
    answer = result_of(
        call(client, agentpass.token(scope="appointments:book"), "book_appointment", arguments)
    )

    assert reason in answer["error"]
    assert store.appointments == []


def test_a_slot_can_be_booked_once(client, agentpass, store):
    token = agentpass.token(scope="appointments:book")
    result_of(call(client, token, "book_appointment", {"doctor_id": "dr-perera", "date_time": NEXT_MONDAY_9}))

    again = result_of(
        call(
            client,
            token,
            "book_appointment",
            {"doctor_id": "dr-perera", "date_time": "2026-12-21T09:00:00+05:30"},
            request_id=2,
        )
    )

    assert "already taken" in again["error"]
    assert len(store.appointments) == 1
    later = result_of(
        call(
            client,
            agentpass.token(scope="doctors:read"),
            "search_doctors",
            {"specialty": "cardiology", "date": "2026-12-21"},
            request_id=3,
        )
    )
    assert later[0]["free_slots"] == ["09:30", "10:00"]


def test_an_offset_time_is_the_same_slot(client, agentpass, store):
    utc = (datetime(2026, 12, 21, 9, 0, tzinfo=CLINIC_TIME) - timedelta(hours=5, minutes=30)).replace(
        tzinfo=None
    )
    booked = result_of(
        call(
            client,
            agentpass.token(scope="appointments:book"),
            "book_appointment",
            {"doctor_id": "dr-perera", "date_time": utc.isoformat() + "+00:00"},
        )
    )

    assert booked["starts_at"] == "2026-12-21T09:00:00+05:30"
