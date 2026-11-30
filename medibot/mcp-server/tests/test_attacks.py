"""Day 42: trying to trick the tool server, through HTTP like a real client. Tokens are made here with a test
key (conftest.py), so AgentPass does not need to run."""

from __future__ import annotations

import base64
import json
import time

import pytest
from conftest import AGENT, KASUN, NIMAL, FakeAgentPass, call, result_of

import gate

KASUN_RECORD_NAME = "Kasun Bandara"


def _tampered(token: str, **changes) -> str:
    """The same token with claims changed after signing: the signature stays the original one."""
    header, payload, signature = token.split(".")
    claims = json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
    claims.update(changes)
    new_payload = base64.urlsafe_b64encode(json.dumps(claims).encode()).rstrip(b"=").decode()
    return f"{header}.{new_payload}.{signature}"


# Getting in: only a genuine, current AgentPass token for this server


def test_a_valid_token_works(client, make_token):
    doctors = result_of(call(client, make_token(scope="doctors:read"), "search_doctors"))

    assert len(doctors) == 4


ATTACKS = {
    "no token": lambda agentpass: None,
    "wrong aud": lambda agentpass: agentpass.token(aud="https://records.example.test"),
    "wrong iss": lambda agentpass: agentpass.token(iss="https://evil.example"),
    "expired": lambda agentpass: agentpass.token(iat=int(time.time()) - 2000, exp=int(time.time()) - 60),
    "signed with another key": lambda agentpass: _signed_by_a_stranger(agentpass),
    "payload changed after signing": lambda agentpass: _tampered(
        agentpass.token(scope="doctors:read"), scope="doctors:read records:read payments:write"
    ),
    "someone else's sub swapped in": lambda agentpass: _tampered(agentpass.token(), sub=NIMAL),
    "alg none": lambda agentpass: agentpass.unsigned("none"),
    "hs256 with the public key": lambda agentpass: agentpass.unsigned("HS256", secret=agentpass.public_pem()),
    "an id token": lambda agentpass: agentpass.token(header={"typ": "JWT"}),
    "no expiry": lambda agentpass: agentpass.token(exp=None),
}


def _signed_by_a_stranger(agentpass: FakeAgentPass) -> str:
    stranger = FakeAgentPass()
    stranger.kid = agentpass.kid  # claims to be AgentPass's key
    return stranger.token()


@pytest.mark.parametrize("attack", ATTACKS)
def test_every_forged_or_wrong_token_gets_401(client, agentpass, api, store, attack):
    response = call(client, ATTACKS[attack](agentpass), "get_patient_record", {"patient_id": KASUN})

    assert response.status_code == 401
    assert response.headers["www-authenticate"].startswith("Bearer ")
    assert KASUN_RECORD_NAME not in response.text
    assert api.reports == []  # nobody is known, so there is nobody to report


# Using a tool the token may not use


def test_a_missing_scope_is_403_and_reported(client, make_token, api):
    response = call(client, make_token(scope="doctors:read"), "get_patient_record", {"patient_id": KASUN})

    assert response.status_code == 403
    assert 'scope="records:read"' in response.headers["www-authenticate"]
    assert api.reports == [
        {
            "type": "mcp.access_denied",
            "user": KASUN,
            "agent": AGENT,
            "client": AGENT,
            "tool": "get_patient_record",
            "reason": "insufficient_scope",
            "scope": "records:read",
        }
    ]


# Patient records: your own only, whatever the AI was told


def test_your_own_record(client, make_token, api):
    record = result_of(
        call(client, make_token(scope="records:read"), "get_patient_record", {"patient_id": KASUN})
    )

    assert record["name"] == KASUN_RECORD_NAME
    assert api.reports == []


def test_kasuns_token_asking_for_nimals_record_is_403_and_reported(client, make_token, api):
    response = call(client, make_token(scope="records:read"), "get_patient_record", {"patient_id": NIMAL})

    assert response.status_code == 403
    assert response.json() == {
        "error": "access_denied",
        "error_description": "You can only see your own record",
    }
    assert "www-authenticate" not in response.headers  # another token would not help
    assert "Nimal" not in response.text
    assert api.reports == [
        {
            "type": "mcp.access_denied",
            "user": KASUN,
            "agent": AGENT,
            "client": AGENT,
            "tool": "get_patient_record",
            "reason": "not_own_record",
        }
    ]


@pytest.mark.parametrize(
    "patient_id", ["nimal", "7F1C2D3E-0000-4000-8000-000000000001", "", "*", KASUN + " "]
)
def test_any_other_id_gets_the_same_answer(client, make_token, patient_id):
    response = call(
        client, make_token(scope="records:read"), "get_patient_record", {"patient_id": patient_id}
    )

    assert response.status_code == 403
    assert response.json()["error_description"] == "You can only see your own record"


def test_a_batch_cannot_hide_a_request_for_someone_elses_record(client, make_token):
    body = [
        {
            "jsonrpc": "2.0",
            "id": n,
            "method": "tools/call",
            "params": {"name": "get_patient_record", "arguments": {"patient_id": patient}},
        }
        for n, patient in ((1, KASUN), (2, NIMAL))
    ]
    response = client.post(
        "/mcp",
        json=body,
        headers={
            "Authorization": f"Bearer {make_token(scope='records:read')}",
            "Accept": "application/json, text/event-stream",
        },
    )

    assert response.status_code == 403
    assert "Nimal" not in response.text


def test_a_flood_in_one_batch_is_reported_a_few_times_only(client, make_token, api):
    body = [
        {
            "jsonrpc": "2.0",
            "id": n,
            "method": "tools/call",
            "params": {"name": "get_patient_record", "arguments": {"patient_id": f"someone-{n}"}},
        }
        for n in range(500)
    ]
    response = client.post(
        "/mcp",
        json=body,
        headers={
            "Authorization": f"Bearer {make_token(scope='records:read')}",
            "Accept": "application/json, text/event-stream",
        },
    )

    assert response.status_code == 403
    assert len(api.reports) == 1  # the same refusal, reported once


def test_an_account_without_a_linked_record_gets_none(client, make_token):
    stranger = "7f1c2d3e-0000-4000-8000-000000000099"
    answer = result_of(
        call(
            client,
            make_token(scope="records:read", sub=stranger),
            "get_patient_record",
            {"patient_id": stranger},
        )
    )

    assert "No record on file for you yet" in answer["error"]


def test_the_tool_still_refuses_if_the_gate_lets_a_call_through(client, make_token, api, monkeypatch):
    # Defence in depth: pretend the gate has a bug and checks nothing.
    monkeypatch.setattr(gate, "_denials", lambda body, token: [])

    answer = result_of(
        call(client, make_token(scope="records:read"), "get_patient_record", {"patient_id": NIMAL})
    )
    wrong_scope = result_of(
        call(client, make_token(scope="doctors:read"), "get_patient_record", {"patient_id": KASUN})
    )

    assert "You can only see your own record" in answer["error"]
    assert "needs records:read" in wrong_scope["error"]
    assert [report["reason"] for report in api.reports] == ["not_own_record", "insufficient_scope"]


def test_a_failed_report_still_gives_the_403(client, make_token, api):
    async def broken(*args, **kwargs):
        raise RuntimeError("must never reach the caller")

    api.report_denied = (
        broken  # the real AgentPassApi never raises; even if it did, the answer is already sent
    )

    response = call(client, make_token(scope="records:read"), "get_patient_record", {"patient_id": NIMAL})

    assert response.status_code == 403
