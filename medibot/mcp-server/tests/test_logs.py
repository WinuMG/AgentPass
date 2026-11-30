"""Every tool call is logged locally with the tool, the person (sub) and the agent (act); never the token."""

from __future__ import annotations

from conftest import AGENT, KASUN, NIMAL, call


def test_each_call_is_logged_with_tool_sub_and_act_but_never_the_token(client, make_token, caplog):
    caplog.set_level("INFO")
    allowed = make_token(scope="records:read")
    refused = make_token(scope="doctors:read")
    calls = [
        (allowed, "get_patient_record", {"patient_id": KASUN}),
        (allowed, "get_patient_record", {"patient_id": NIMAL}),
        (refused, "get_patient_record", {"patient_id": KASUN}),
        ("forged." + allowed, "get_patient_record", {"patient_id": KASUN}),
    ]
    for token, tool, arguments in calls:
        call(client, token, tool, arguments)

    lines = [record.getMessage() for record in caplog.records if record.name == "medibot.calls"]
    assert f"tool='get_patient_record' sub='{KASUN}' act='{AGENT}' outcome=ok" in lines[0]
    assert "outcome=denied reason=not_own_record" in lines[1]
    assert "outcome=denied reason=insufficient_scope" in lines[2]
    assert len(lines) == 3  # a forged token never reaches a tool
    for token in (allowed, refused):
        assert token not in caplog.text
        assert token.split(".")[2] not in caplog.text  # not even the signature
    # Nor the record that was read.
    assert "penicillin" not in caplog.text
